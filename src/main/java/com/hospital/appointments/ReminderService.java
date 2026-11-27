package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ReminderService {
    private static final Logger log = LoggerFactory.getLogger(ReminderService.class);

    private final EntityManager entities;
    private final Clock clock;
    private final ReminderDelivery delivery;
    private final AiLanguageService language;

    ReminderService(EntityManager entities, Clock clock, ReminderDelivery delivery, AiLanguageService language) {
        this.entities = entities;
        this.clock = clock;
        this.delivery = delivery;
        this.language = language;
    }

    public RunResult runTomorrow() {
        LocalDate tomorrow = LocalDate.now(clock).plusDays(1);
        List<Long> candidates = entities.createQuery("""
                select a.id from Appointment a
                where a.emergency = false and a.status = :status and a.reminderSent = false
                  and a.confirmed = false and a.scheduledAt >= :start and a.scheduledAt < :end
                order by a.scheduledAt, a.id
                """, Long.class)
                .setParameter("status", AppointmentStatus.BOOKED)
                .setParameter("start", tomorrow.atStartOfDay())
                .setParameter("end", tomorrow.plusDays(1).atStartOfDay())
                .getResultList();
        String copy = candidates.isEmpty() ? "" : language.reminderCopy();
        int sent = 0;
        int skipped = 0;
        int failed = 0;
        for (long id : candidates) {
            try {
                if (delivery.send(id, tomorrow, copy)) {
                    sent++;
                } else {
                    skipped++;
                }
            } catch (RuntimeException error) {
                failed++;
                log.warn("Reminder failed for appointment {}. Reason: {}", id, error.getClass().getSimpleName());
            }
        }
        return new RunResult(sent, failed, skipped);
    }

    public record RunResult(int sent, int failed, int skipped) {}
}
