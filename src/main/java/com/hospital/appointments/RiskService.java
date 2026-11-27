package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.hibernate.Hibernate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RiskService {
    private static final int MINIMUM_SAMPLES = 200;
    private static final int LEAD_WINDOW_MINUTES = 14 * 24 * 60;
    private static final List<String> FACTORS = List.of(
            "Past no-show rate", "Booking lead time", "No reminder sent", "Day of week", "Age group");

    private final EntityManager entities;
    private final Clock clock;
    private final int[] maximums;
    private final double confirmationFactor;
    private volatile ModelState modelState = new ModelState(null, ModelMetrics.untrained(0));

    RiskService(EntityManager entities, Clock clock,
                @Value("${app.risk.weights.past-no-show:40}") int historyWeight,
                @Value("${app.risk.weights.lead-time:25}") int leadWeight,
                @Value("${app.risk.weights.no-reminder:15}") int reminderWeight,
                @Value("${app.risk.weights.weekday:10}") int weekdayWeight,
                @Value("${app.risk.weights.age:10}") int ageWeight,
                @Value("${app.risk.confirmation-factor:0.65}") double confirmationFactor) {
        this.entities = entities;
        this.clock = clock;
        this.maximums = new int[]{historyWeight, leadWeight, reminderWeight, weekdayWeight, ageWeight};
        for (int maximum : maximums) {
            if (maximum < 0 || maximum > 100) {
                throw new IllegalArgumentException("Each rule weight must be between 0 and 100.");
            }
        }
        if (!Double.isFinite(confirmationFactor) || confirmationFactor < 0 || confirmationFactor > 1) {
            throw new IllegalArgumentException("The confirmation factor must be between 0 and 1.");
        }
        this.confirmationFactor = confirmationFactor;
    }

    public void score(Appointment appointment) {
        if (appointment.emergency) {
            return;
        }
        LocalDateTime bookedAt = appointment.bookedAt;
        Patient patient = (Patient) Hibernate.unproxy(appointment.patient);
        List<Object[]> history = entities.createQuery("""
                select a.status, count(a) from Appointment a
                where a.patient.id = :patient and a.emergency = false and a.scheduledAt < :bookedAt
                    and a.updatedAt <= :bookedAt
                    and a.status in :outcomes
                group by a.status
                """, Object[].class)
                .setParameter("patient", patient.id)
                .setParameter("bookedAt", bookedAt)
                .setParameter("outcomes", List.of(AppointmentStatus.SHOWED, AppointmentStatus.NO_SHOW))
                .getResultList();

        long attended = 0;
        long missed = 0;
        for (Object[] row : history) {
            long count = (Long) row[1];
            if (row[0] == AppointmentStatus.NO_SHOW) {
                missed += count;
            } else {
                attended += count;
            }
        }
        appointment.featureLeadMinutes = Math.max(0, Duration.between(bookedAt, appointment.scheduledAt).toMinutes());
        appointment.featurePastNoShowRate = attended + missed == 0 ? 0.0 : (double) missed / (attended + missed);
        appointment.featureReminderSent = appointment.reminderSent;
        appointment.featureDayOfWeek = appointment.scheduledAt.getDayOfWeek().getValue();
        appointment.featureAge = Period.between(patient.birthDate, bookedAt.toLocalDate()).getYears();
        rescore(appointment);
    }

    public void rescore(Appointment appointment) {
        if (appointment.emergency || appointment.featureLeadMinutes == null) {
            return;
        }
        double[] factors = featureVector(appointment.featurePastNoShowRate, appointment.featureLeadMinutes,
                appointment.reminderSent, appointment.featureDayOfWeek, appointment.featureAge);
        int rulePoints = 0;
        List<String> breakdown = new ArrayList<>();
        for (int i = 0; i < factors.length; i++) {
            int points = (int) Math.round(maximums[i] * factors[i]);
            rulePoints += points;
            breakdown.add(FACTORS.get(i) + " " + points + "/" + maximums[i]);
        }
        appointment.ruleScore = Math.min(100, rulePoints);
        LogisticRegression model = modelState.model();
        appointment.predictedProbability = model == null ? null : model.predict(factors);
        int baseline = model == null ? appointment.ruleScore : (int) Math.round(appointment.predictedProbability * 100);
        appointment.riskScore = appointment.confirmed ? (int) Math.round(baseline * confirmationFactor) : baseline;
        String scoreSource = model == null ? "Rule score" : "Model score";
        List<String> contributions = new ArrayList<>();
        if (model != null) {
            for (int i = 0; i < factors.length; i++) {
                if (factors[i] > 0) {
                    contributions.add(FACTORS.get(i) + " "
                            + String.format(Locale.ROOT, "%+.2f", model.weight(i) * factors[i]));
                }
            }
        }
        String modelDetails = contributions.isEmpty() ? ""
                : " Model contributions to log-odds: " + String.join(", ", contributions) + ".";
        String confirmation = appointment.confirmed
                ? " Confirmed visits use a " + Math.round(confirmationFactor * 100) + "% adjustment factor." : "";
        appointment.riskDetails = scoreSource + " " + baseline + "/100. Rule points: "
                + String.join(", ", breakdown) + "." + modelDetails + confirmation;
    }

    @Transactional(readOnly = true)
    public synchronized ModelMetrics train() {
        List<LogisticRegression.Example> samples = entities.createQuery("""
                select a.featurePastNoShowRate, a.featureLeadMinutes, a.featureReminderSent,
                       a.featureDayOfWeek, a.featureAge, a.status
                from Appointment a
                where a.emergency = false and a.scheduledAt < :now and a.status in :outcomes
                    and a.featurePastNoShowRate is not null and a.featureLeadMinutes is not null
                    and a.featureReminderSent is not null and a.featureDayOfWeek is not null
                    and a.featureAge is not null
                order by a.scheduledAt, a.id
                """, Object[].class)
                .setParameter("now", LocalDateTime.now(clock))
                .setParameter("outcomes", List.of(AppointmentStatus.SHOWED, AppointmentStatus.NO_SHOW))
                .getResultList().stream()
                .map(row -> new LogisticRegression.Example(featureVector((Double) row[0], (Long) row[1],
                        (Boolean) row[2], (Integer) row[3], (Integer) row[4]), row[5] == AppointmentStatus.NO_SHOW))
                .toList();
        int size = samples.size();
        int split = (int) Math.floor(size * 0.8);
        List<LogisticRegression.Example> training = samples.subList(0, split);
        long positiveTraining = training.stream().filter(LogisticRegression.Example::noShow).count();
        if (size < MINIMUM_SAMPLES || positiveTraining == 0 || positiveTraining == split) {
            modelState = new ModelState(null, ModelMetrics.untrained(size));
            return modelState.metrics();
        }

        LogisticRegression model = LogisticRegression.train(training);
        LogisticRegression.Metrics evaluation = model.evaluate(samples.subList(split, size));
        Map<String, Double> weights = new LinkedHashMap<>();
        for (int i = 0; i < FACTORS.size(); i++) {
            weights.put(FACTORS.get(i), model.weight(i));
        }
        ModelMetrics metrics = new ModelMetrics(true, LocalDateTime.now(clock), size, split, size - split,
                evaluation.precision(), evaluation.recall(), evaluation.accuracy(), weights, model.intercept());
        modelState = new ModelState(model, metrics);
        return metrics;
    }

    public ModelMetrics metrics() {
        return modelState.metrics();
    }

    static String riskBand(int score) {
        if (score <= 30) {
            return "low";
        }
        return score <= 60 ? "medium" : "high";
    }

    static String anonymousSummary(Integer score, String details) {
        return "Operational appointment risk category: " + riskBand(score).toUpperCase(Locale.ROOT)
                + ". Aggregated rule contributions: " + details;
    }

    private static double[] featureVector(double history, long lead, boolean reminded, int day, int age) {
        double weekday = switch (day) {
            case 1, 5 -> 1.0;
            case 6, 7 -> 0.5;
            default -> 0.0;
        };
        double ageGroup = age < 25 || age >= 65 ? 1.0 : age < 40 ? 0.5 : 0.0;
        return new double[]{clamp(history), clamp(lead / (double) LEAD_WINDOW_MINUTES),
                reminded ? 0.0 : 1.0, weekday, ageGroup};
    }

    private static double clamp(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private record ModelState(LogisticRegression model, ModelMetrics metrics) {}

    public record ModelMetrics(boolean trained, LocalDateTime trainedAt, int sampleCount, int trainCount,
                               int testCount, Double precision, Double recall, Double accuracy,
                               Map<String, Double> weights, Double intercept) {
        static ModelMetrics untrained(int sampleCount) {
            return new ModelMetrics(false, null, sampleCount, 0, 0, null, null, null, Map.of(), null);
        }
    }
}
