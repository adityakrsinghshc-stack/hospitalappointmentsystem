package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import org.hibernate.Hibernate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Service
public class ReminderDelivery {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEE, d MMM uuuu 'at' h:mm a",
            Locale.ENGLISH);

    private final EntityManager entities;
    private final SchedulingService scheduling;
    private final RiskService risk;
    private final Clock clock;
    private final TemplateEngine templates;
    private final ReminderTransport mail;
    private final String baseUrl;
    private final org.springframework.context.ApplicationEventPublisher events;

    ReminderDelivery(EntityManager entities, SchedulingService scheduling, RiskService risk, Clock clock,
                     TemplateEngine templates, ReminderTransport mail, org.springframework.context.ApplicationEventPublisher events,
                     @Value("${app.base-url:http://localhost:8080}") String baseUrl) {
        this.events = events;
        this.entities = entities;
        this.scheduling = scheduling;
        this.risk = risk;
        this.clock = clock;
        this.templates = templates;
        this.mail = mail;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean send(long appointmentId, LocalDate date, String copy) {
        Appointment appointment = scheduling.lockAppointment(appointmentId);
        if (appointment.status != AppointmentStatus.BOOKED || appointment.emergency
                || appointment.reminderSent || appointment.confirmed
                || !appointment.scheduledAt.toLocalDate().equals(date)) {
            return false;
        }
        Patient patient = (Patient) Hibernate.unproxy(appointment.patient);
        if (patient.email == null || patient.email.isBlank()) {
            return false;
        }
        String confirmToken = newToken();
        String cancelToken = newToken();
        String confirmUrl = respondUrl(confirmToken);
        String cancelUrl = respondUrl(cancelToken);

        ReminderLink link = new ReminderLink();
        link.appointmentId = appointment.id;
        link.confirmHash = digest(confirmToken);
        link.cancelHash = digest(cancelToken);
        link.bookedAt = appointment.bookedAt;
        link.scheduledAt = appointment.scheduledAt;
        link.expiresAt = appointment.scheduledAt;
        entities.persist(link);

        String when = appointment.scheduledAt.format(WHEN) + " (" + clock.getZone() + ")";
        Context context = new Context(Locale.ENGLISH);
        context.setVariable("copy", copy);
        context.setVariable("when", when);
        context.setVariable("confirmUrl", confirmUrl);
        context.setVariable("cancelUrl", cancelUrl);
        String html = templates.process("appointment-reminder-email", context);
        String plainText = copy + "\n\nAppointment time: " + when
                + "\n\nConfirm: " + confirmUrl + "\nCancel: " + cancelUrl;

        appointment.reminderSent = true;
        risk.rescore(appointment);
        scheduling.recordReminderSent(appointment);
        entities.flush();
        mail.send(patient.email, "Appointment reminder", plainText, html, confirmUrl, cancelUrl);
        events.publishEvent(new SmsReminder.Notice(patient.phone, when));
        return true;
    }

    @Transactional(readOnly = true)
    public ReplyAction preview(String token) {
        ReminderLink link = findLink(token);
        if (link == null || !usable(link, entities.find(Appointment.class, link.appointmentId))) {
            return null;
        }
        return action(link, token);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReplyAction respond(String token) {
        ReminderLink link = findLink(token);
        if (link == null) {
            return null;
        }
        Appointment appointment = scheduling.lockAppointment(link.appointmentId);
        entities.refresh(link, LockModeType.PESSIMISTIC_WRITE);
        if (!usable(link, appointment)) {
            return null;
        }
        ReplyAction action = action(link, token);
        if (action == ReplyAction.CONFIRM) {
            scheduling.confirmFromReminder(appointment.id);
        } else {
            scheduling.cancelFromReminder(appointment.id);
        }
        link.usedAt = LocalDateTime.now(clock);
        return action;
    }

    private ReminderLink findLink(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
            return null;
        }
        return entities.createQuery("""
                select r from ReminderLink r where r.confirmHash = :digest or r.cancelHash = :digest
                """, ReminderLink.class)
                .setParameter("digest", digest(token)).setMaxResults(1).getResultList().stream()
                .findFirst().orElse(null);
    }

    private boolean usable(ReminderLink link, Appointment appointment) {
        return appointment != null && !appointment.emergency && !appointment.confirmed
                && appointment.status == AppointmentStatus.BOOKED && link.usedAt == null
                && LocalDateTime.now(clock).isBefore(link.expiresAt)
                && link.bookedAt.equals(appointment.bookedAt) && link.scheduledAt.equals(appointment.scheduledAt);
    }

    private static ReplyAction action(ReminderLink link, String token) {
        return link.confirmHash.equals(digest(token)) ? ReplyAction.CONFIRM : ReplyAction.CANCEL;
    }

    private String respondUrl(String token) {
        return baseUrl + "/reminders/respond/" + token;
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String digest(String token) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 support is required.", error);
        }
    }

    enum ReplyAction { CONFIRM, CANCEL }
}
