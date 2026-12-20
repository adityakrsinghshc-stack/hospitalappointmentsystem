package com.hospital.appointments;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
class VisitMail {
    record Notice(String email, String change, String doctor, LocalDateTime time, String zone) {}
    private final ReminderTransport mail;
    private final boolean enabled;

    VisitMail(ReminderTransport mail, @Value("${app.mail.mode}") String mode,
              @Value("${app.seed.demo}") boolean demo) {
        this.mail = mail;
        enabled = !demo && ("smtp".equals(mode) || "google".equals(mode));
    }

    @TransactionalEventListener
    public void send(Notice notice) {
        if (!enabled || notice.email() == null || notice.email().isBlank()) return;
        var format = DateTimeFormatter.ofPattern("EEE, d MMM uuuu 'at' h:mm a", Locale.ENGLISH);
        String subject = "Appointment " + notice.change();
        String text = "Your appointment has been " + notice.change() + ".\n\nDoctor: " + notice.doctor()
            + "\nTime: " + notice.time().format(format) + " (" + notice.zone() + ")"
            + "\n\nIf this was unexpected, please contact reception.";
        try {
            mail.send(notice.email(), subject, text, null, null, null);
        } catch (RuntimeException ex) {
            org.slf4j.LoggerFactory.getLogger(VisitMail.class).warn("Appointment notification failed. Check delivery settings.");
        }
    }
}
