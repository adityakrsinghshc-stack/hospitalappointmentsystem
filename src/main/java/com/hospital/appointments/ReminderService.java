package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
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
        return runRange(tomorrow.atStartOfDay(),tomorrow.plusDays(1).atStartOfDay());
    }

    RunResult runDue() {
        LocalDateTime now = LocalDateTime.now(clock);
        return runRange(now,now.plusHours(24).plusNanos(1));
    }

    private RunResult runRange(LocalDateTime start, LocalDateTime end) {
        List<Object[]> candidates = entities.createQuery("""
                select a.id, a.scheduledAt from Appointment a
                where a.emergency = false and a.status = :status and a.reminderSent = false
                  and a.confirmed = false and a.scheduledAt >= :start and a.scheduledAt < :end
                order by a.scheduledAt, a.id
                """, Object[].class)
                .setParameter("status", AppointmentStatus.BOOKED)
                .setParameter("start", start)
                .setParameter("end", end)
                .getResultList();
        String copy = candidates.isEmpty() ? "" : language.reminderCopy();
        int sent = 0;
        int skipped = 0;
        int failed = 0;
        for (Object[] row : candidates) {
            long id = (Long) row[0];
            try {
                if (delivery.send(id, ((LocalDateTime) row[1]).toLocalDate(), copy)) {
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
