package com.hospital.appointments;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

@Entity
@Table(name = "reminder_links", indexes = @Index(name = "idx_reminder_appointment", columnList = "appointment_id"))
class ReminderLink {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;

    @Column(name = "appointment_id", nullable = false)
    Long appointmentId;

    @Column(nullable = false, unique = true, length = 64)
    String confirmHash;

    @Column(nullable = false, unique = true, length = 64)
    String cancelHash;

    @Column(nullable = false)
    LocalDateTime bookedAt;

    @Column(nullable = false)
    LocalDateTime scheduledAt;

    @Column(nullable = false)
    LocalDateTime expiresAt;

    LocalDateTime usedAt;

    protected ReminderLink() {}
}
