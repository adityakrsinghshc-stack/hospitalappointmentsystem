package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class HospitalJobs {
    private static final Logger log = LoggerFactory.getLogger(HospitalJobs.class);
    private final RiskService risk;
    private final ReminderService reminders;
    private final ReminderTransport mail;
    private final SchedulingService scheduling;
    private final EntityManager entities;
    private final Clock clock;
    private final long noShowGraceMinutes;
    private final String coverageRecipient;
    private List<SchedulingService.CoverageGap> notifiedGaps = List.of();

    HospitalJobs(RiskService risk, ReminderService reminders, ReminderTransport mail, SchedulingService scheduling,
                 EntityManager entities,
                 Clock clock, @Value("${app.jobs.no-show-grace-minutes:120}") long noShowGraceMinutes,
                 @Value("${app.mail.coverage-recipient:}") String coverageRecipient) {
        this.risk = risk;
        this.reminders = reminders;
        this.mail = mail;
        this.scheduling = scheduling;
        this.entities = entities;
        this.clock = clock;
        this.noShowGraceMinutes = noShowGraceMinutes;
        this.coverageRecipient = coverageRecipient;
    }

    @Scheduled(cron = "${app.jobs.retrain-cron:0 0 2 * * *}", zone = "${app.time-zone:Asia/Kolkata}")
    public void trainModel() {
        RiskService.ModelMetrics result = risk.train();
        log.info("No-show model trained: {}. Labelled samples: {}.", result.trained(), result.sampleCount());
    }

    @org.springframework.beans.factory.annotation.Value("${app.jobs.rolling:false}")
    private boolean rolling;

    @Scheduled(cron = "${app.jobs.reminder-cron:0 0 9 * * *}", zone = "${app.time-zone:Asia/Kolkata}")
    public void sendReminders() {
        ReminderService.RunResult result = rolling ? reminders.runDue() : reminders.runTomorrow();
        log.info("Appointment reminders sent: {}. Failed: {}. Skipped: {}.",
                result.sent(), result.failed(), result.skipped());
    }

    @Scheduled(cron = "${app.jobs.no-show-cron:0 */15 * * * *}", zone = "${app.time-zone:Asia/Kolkata}")
    public void markNoShows() {
        int marked = scheduling.autoMarkNoShows(LocalDateTime.now(clock).minusMinutes(noShowGraceMinutes));
        if (marked > 0) {
            log.info("Auto-marked {} unattended appointments as no-show.", marked);
        }
    }

    @Scheduled(cron = "${app.jobs.coverage-cron:0 0 * * * *}", zone = "${app.time-zone:Asia/Kolkata}")
    public void checkCoverage() {
        LocalDateTime now = LocalDateTime.now(clock);
        List<SchedulingService.CoverageGap> gaps = scheduling.coverageGaps(now, now.plusHours(24));
        if (gaps.isEmpty()) {
            notifiedGaps = List.of();
            return;
        }
        log.warn("Obstetric on-call roster has {} coverage gap(s) over the next 24 hours.", gaps.size());
        List<SchedulingService.CoverageGap> newGaps = gaps.stream()
                .filter(gap -> notifiedGaps.stream().noneMatch(previous ->
                        !gap.startsAt().isBefore(previous.startsAt()) && !gap.endsAt().isAfter(previous.endsAt())))
                .toList();
        if (newGaps.isEmpty()) {
            return;
        }
        List<String> recipients = coverageRecipient.isBlank() ? entities.createQuery("""
                select u.email from StaffAccount u where u.role = 'ADMIN' and u.enabled = true
                """, String.class).getResultList() : List.of(coverageRecipient);
        if (recipients.isEmpty()) {
            return;
        }
        String details = newGaps.stream().map(gap -> gap.startsAt() + " to " + gap.endsAt())
                .collect(Collectors.joining("\n"));
        try {
            for (String recipient : recipients) {
                mail.send(recipient, "Obstetric on-call coverage alert",
                        "The on-call roster has coverage gaps (" + clock.getZone() + ").\n\n" + details,
                        null, "", "");
            }
            notifiedGaps = gaps;
        } catch (RuntimeException error) {
            log.warn("Unable to send the roster coverage alert. Reason: {}", error.getClass().getSimpleName());
        }
    }
}
