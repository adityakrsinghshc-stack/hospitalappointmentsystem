package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class AnalyticsController {
    private final EntityManager entities;
    private final Clock clock;
    private final RiskService risk;
    private final SchedulingService scheduling;
    private final AiLanguageService language;

    AnalyticsController(EntityManager entities, Clock clock, RiskService risk, SchedulingService scheduling,
                        AiLanguageService language) {
        this.entities = entities;
        this.clock = clock;
        this.risk = risk;
        this.scheduling = scheduling;
        this.language = language;
    }

    @GetMapping("/analytics")
    public Dashboard dashboard(@RequestParam(required = false) LocalDate from,
                               @RequestParam(required = false) LocalDate to) {
        String role = StaffAccess.current().role();
        if (!List.of("ADMIN", "RECEPTIONIST").contains(role)) {
            throw ApiProblem.forbidden("This role cannot view hospital-wide analytics.");
        }
        LocalDate today = LocalDate.now(clock);
        LocalDate defaultEnd = to == null ? today : to;
        LocalDate start = from == null ? defaultEnd.minusDays(29) : from;
        LocalDate end = to == null ? today.plusDays(30) : to;
        if (from == null && to == null) start = today.minusDays(29);
        if (start.isAfter(end)) {
            throw ApiProblem.bad("The start date must be on or before the end date.");
        }

        List<Outcome> outcomes = entities.createQuery("""
                select a.scheduledAt, a.status, a.predictedProbability, d.name, dep.name
                from Appointment a join a.doctor d join d.department dep
                where a.emergency = false and a.scheduledAt >= :start and a.scheduledAt < :end
                    and a.status in :outcomes
                """, Object[].class)
                .setParameter("start", start.atStartOfDay())
                .setParameter("end", end.plusDays(1).atStartOfDay())
                .setParameter("outcomes", List.of(AppointmentStatus.SHOWED, AppointmentStatus.NO_SHOW))
                .getResultList().stream()
                .map(row -> new Outcome(((LocalDateTime) row[0]).toLocalDate(), row[1] == AppointmentStatus.NO_SHOW,
                        (Double) row[2], (String) row[3], (String) row[4]))
                .toList();
        Today todayStats = todayStats(today);
        List<Series> byDoctor = aggregate(outcomes, Outcome::doctor);
        List<Series> byDepartment = aggregate(outcomes, Outcome::department);
        Map<DayOfWeek, Counts> weekday = new TreeMap<>();
        for (DayOfWeek day : DayOfWeek.values()) {
            weekday.put(day, new Counts());
        }
        Map<LocalDate, Counts> trend = new TreeMap<>();
        for (Outcome outcome : outcomes) {
            weekday.get(outcome.date().getDayOfWeek()).accept(outcome);
            trend.computeIfAbsent(outcome.date(), ignored -> new Counts()).accept(outcome);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        return new Dashboard(start, end, todayStats, byDoctor, byDepartment,
                weekday.entrySet().stream().map(entry -> entry.getValue()
                        .series(entry.getKey().getDisplayName(TextStyle.SHORT, Locale.ENGLISH))).toList(),
                trend.entrySet().stream().map(entry -> entry.getValue().series(entry.getKey().toString())).toList(),
                risk.metrics(), scheduling.coverageGaps(now, now.plusHours(24)), activity(start, end));
    }

    private Activity activity(LocalDate start, LocalDate end) {
        List<Object[]> rows = entities.createQuery("""
                select a.scheduledAt, a.status, a.emergency, d.name, dep.name, count(a)
                from Appointment a join a.doctor d join d.department dep
                where a.scheduledAt >= :start and a.scheduledAt < :end
                group by a.scheduledAt, a.status, a.emergency, d.name, dep.name
                """, Object[].class)
                .setParameter("start", start.atStartOfDay())
                .setParameter("end", end.plusDays(1).atStartOfDay()).getResultList();
        ActivityCounts totals = new ActivityCounts();
        Map<String, ActivityCounts> days = new TreeMap<>();
        Map<String, ActivityCounts> doctors = new TreeMap<>();
        Map<String, ActivityCounts> departments = new TreeMap<>();
        for (Object[] row : rows) {
            String day = ((LocalDateTime) row[0]).toLocalDate().toString();
            AppointmentStatus status = (AppointmentStatus) row[1];
            boolean emergency = Boolean.TRUE.equals(row[2]);
            long count = ((Number) row[5]).longValue();
            totals.accept(status, emergency, count);
            days.computeIfAbsent(day, ignored -> new ActivityCounts()).accept(status, emergency, count);
            doctors.computeIfAbsent((String) row[3], ignored -> new ActivityCounts()).accept(status, emergency, count);
            departments.computeIfAbsent((String) row[4], ignored -> new ActivityCounts()).accept(status, emergency, count);
        }
        long waitlistRequests = entities.createQuery("""
                select count(w) from WaitlistEntry w where w.createdAt >= :start and w.createdAt < :end
                """, Long.class).setParameter("start", start.atStartOfDay())
                .setParameter("end", end.plusDays(1).atStartOfDay()).getSingleResult();
        return new Activity(totals.point("Total"), waitlistRequests, activityPoints(days),
                activityPoints(doctors), activityPoints(departments));
    }

    private static List<ActivityPoint> activityPoints(Map<String, ActivityCounts> groups) {
        return groups.entrySet().stream().map(entry -> entry.getValue().point(entry.getKey())).toList();
    }

    private static final class ActivityCounts {
        long booked, showed, noShows, cancelled, emergencies;
        void accept(AppointmentStatus status, boolean emergency, long count) {
            switch (status) {
                case BOOKED -> booked += count;
                case SHOWED -> showed += count;
                case NO_SHOW -> noShows += count;
                case CANCELLED -> cancelled += count;
            }
            if (emergency) emergencies += count;
        }
        ActivityPoint point(String label) {
            return new ActivityPoint(label, booked + showed + noShows + cancelled, booked, showed,
                    noShows, cancelled, emergencies);
        }
    }

    public record ActivityPoint(String label, long total, long booked, long showed, long noShows,
                                long cancelled, long emergencies) {}
    public record Activity(ActivityPoint totals, long waitlistRequests, List<ActivityPoint> byDay,
                           List<ActivityPoint> byDoctor, List<ActivityPoint> byDepartment) {}

    @PostMapping("/analytics/retrain")
    public RiskService.ModelMetrics retrain() {
        if (!"ADMIN".equals(StaffAccess.current().role())) {
            throw ApiProblem.forbidden("Only an administrator can retrain the model.");
        }
        return risk.train();
    }

    @GetMapping("/appointments/{id}/explanation")
    public AiLanguageService.Explanation explanation(@PathVariable long id) {
        StaffAccess.Actor actor = StaffAccess.current();
        Object[] appointment = entities.createQuery("""
                select a.doctor.id, a.riskScore, a.riskDetails from Appointment a where a.id = :id
                """, Object[].class).setParameter("id", id).getResultList().stream().findFirst()
                .orElseThrow(() -> ApiProblem.missing("Appointment not found."));
        if ("DOCTOR".equals(actor.role()) && !appointment[0].equals(actor.doctorId())) {
            throw ApiProblem.forbidden("Doctors can view their own appointments.");
        }
        if (appointment[1] == null || appointment[2] == null) {
            return new AiLanguageService.Explanation("This appointment has no no-show risk score.", "TEMPLATE");
        }
        return language.explain((Integer) appointment[1], (String) appointment[2]);
    }

    private Today todayStats(LocalDate today) {
        List<Object[]> values = entities.createQuery("""
                select a.emergency, a.riskScore from Appointment a
                where a.scheduledAt >= :start and a.scheduledAt < :end and a.status <> :cancelled
                """, Object[].class)
                .setParameter("start", today.atStartOfDay())
                .setParameter("end", today.plusDays(1).atStartOfDay())
                .setParameter("cancelled", AppointmentStatus.CANCELLED)
                .getResultList();
        int highRisk = 0;
        int emergencies = 0;
        for (Object[] row : values) {
            if (Boolean.TRUE.equals(row[0])) {
                emergencies++;
            } else if (row[1] != null && (Integer) row[1] >= 61) {
                highRisk++;
            }
        }
        return new Today(values.size(), highRisk, emergencies);
    }

    private static List<Series> aggregate(List<Outcome> outcomes, Function<Outcome, String> label) {
        Map<String, Counts> groups = new TreeMap<>();
        for (Outcome outcome : outcomes) {
            groups.computeIfAbsent(label.apply(outcome), ignored -> new Counts()).accept(outcome);
        }
        List<Series> result = new ArrayList<>();
        groups.forEach((name, counts) -> result.add(counts.series(name)));
        return result;
    }

    private record Outcome(LocalDate date, boolean noShow, Double prediction, String doctor, String department) {}

    private static final class Counts {
        private int showed;
        private int noShows;
        private int predictionCount;
        private int noShowsWithPrediction;
        private double predictedSum;

        void accept(Outcome outcome) {
            if (outcome.noShow()) {
                noShows++;
            } else {
                showed++;
            }
            if (outcome.prediction() != null) {
                predictionCount++;
                predictedSum += outcome.prediction();
                if (outcome.noShow()) {
                    noShowsWithPrediction++;
                }
            }
        }

        Series series(String label) {
            int total = showed + noShows;
            return new Series(label, showed, noShows, total == 0 ? null : 100.0 * noShows / total,
                    predictionCount == 0 ? null : 100.0 * predictedSum / predictionCount, predictionCount,
                    predictionCount == 0 ? null : 100.0 * noShowsWithPrediction / predictionCount);
        }
    }

    public record Dashboard(LocalDate from, LocalDate to, Today today, List<Series> byDoctor,
                            List<Series> byDepartment, List<Series> byWeekday, List<Series> trend,
                            RiskService.ModelMetrics model, List<SchedulingService.CoverageGap> coverageGaps,
                            Activity activity) {}

    public record Series(String label, int showed, int noShows, Double noShowRate, Double predictedNoShowRate,
                         int predictionCount, Double observedNoShowRateAmongPredictions) {}

    public record Today(int appointments, int highRisk, int emergencies) {}
}
