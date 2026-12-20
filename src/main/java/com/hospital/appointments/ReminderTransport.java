package com.hospital.appointments;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import jakarta.mail.MessagingException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class ReminderTransport {
    private static final int MAX_DEMO_MESSAGES = 100;
    private final ObjectProvider<JavaMailSender> senders;
    private final Clock clock;
    private final boolean demo;
    private final GoogleRelay relay;
    private final String from;
    private final Deque<DemoMessage> inbox = new ArrayDeque<>();

    ReminderTransport(GoogleRelay relay, ObjectProvider<JavaMailSender> senders, Clock clock,
                      @Value("${app.mail.mode:demo}") String mode,
                      @Value("${app.mail.from:appointments@hospital.local}") String from) {
        if (!List.of("demo", "smtp", "google").contains(mode)) {
            throw new IllegalArgumentException("Set app.mail.mode to demo or smtp.");
        }
        this.relay = relay;
        this.senders = senders;
        this.clock = clock;
        this.demo = "demo".equals(mode);
        this.from = from;
    }

    void send(String recipient, String subject, String plainText, String html, String confirmUrl, String cancelUrl) {
        if (demo) {
            DemoMessage preview = new DemoMessage(recipient, subject, plainText, confirmUrl, cancelUrl,
                    LocalDateTime.now(clock));
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        store(preview);
                    }
                });
            } else {
                store(preview);
            }
            return;
        }

        if (relay.enabled()) { relay.send(recipient, subject, plainText, html); return; }
        sendSmtp(recipient,subject,plainText,html);
    }

    void previewDoctor(String recipient,String subject,String body) {
        store(new DemoMessage(recipient,subject,body,null,null,LocalDateTime.now(clock)));
    }

    void sendSmtp(String recipient,String subject,String plainText,String html) {
        JavaMailSender sender = senders.getIfAvailable();
        if (sender == null) {
            throw new MailPreparationException("SMTP mode requires spring.mail.host.");
        }
        try {
            var message = sender.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo(recipient);
            helper.setSubject(subject);
            if (html == null) {
                helper.setText(plainText);
            } else {
                helper.setText(plainText, html);
            }
            sender.send(message);
        } catch (MessagingException error) {
            throw new MailPreparationException("Unable to prepare the reminder email.", error);
        }
    }

    synchronized List<DemoMessage> demoMessages() {
        return List.copyOf(inbox);
    }

    private synchronized void store(DemoMessage message) {
        inbox.addFirst(message);
        if (inbox.size() > MAX_DEMO_MESSAGES) {
            inbox.removeLast();
        }
    }

    public record DemoMessage(String recipient, String subject, String text, String confirmUrl, String cancelUrl,
                              LocalDateTime sentAt) {}
}
