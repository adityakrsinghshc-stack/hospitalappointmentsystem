package com.hospital.appointments;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "departments")
class Department {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(nullable = false, unique = true, length = 100)
    String name;
    @Column(nullable = false)
    boolean active = true;
}

@Entity
@Table(name = "doctors")
class Doctor {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(nullable = false, length = 100)
    String name;
    @Column(nullable = false, length = 100)
    String specialty;
    LocalDate birthDate;
    @Column(length=40) String phone;
    @Column(length=160) String qualifications;
    @Column(length=120) String languages;
    @Column(length=80) String room;
    @Column(length=600) String introduction;
    @Column(nullable = false, unique = true, length = 254)
    String email;
    @ManyToOne(optional = false) @JoinColumn(name = "department_id")
    Department department;
    @Column(nullable = false)
    boolean obstetric;
    @Column(nullable = false)
    boolean active = true;
}

@Entity
@Table(name = "patients")
class Patient {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(nullable = false, length = 100)
    String name;
    @Column(nullable = false, length = 254)
    String email;
    @Column(nullable = false, length = 40)
    String phone;
    @Column(nullable = false)
    LocalDate birthDate;
    @Column(length = 40) String gender;
    @Column(length = 3) String bloodGroup;
    @Column(length = 300) String address;
    @Column(nullable = false)
    boolean active = true;
}

@Entity
@Table(name = "appointment_slots", uniqueConstraints = @UniqueConstraint(
        name = "uk_doctor_slot_start", columnNames = {"doctor_id", "starts_at"}))
class Slot {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @ManyToOne(optional = false) @JoinColumn(name = "doctor_id")
    Doctor doctor;
    @Column(name = "starts_at", nullable = false)
    LocalDateTime startsAt;
    @Column(nullable = false)
    LocalDateTime endsAt;
    @Column(nullable = false)
    boolean reserved;
    @Column(nullable = false)
    boolean active = true;
}

enum AppointmentStatus { BOOKED, SHOWED, NO_SHOW, CANCELLED }

@Entity
@Table(name = "appointments", indexes = {
        @Index(name = "ix_appointments_doctor_time", columnList = "doctor_id, scheduled_at"),
        @Index(name = "ix_appointments_patient_status", columnList = "patient_id, status"),
        @Index(name = "ix_appointments_status_time", columnList = "status, scheduled_at")
})
class Appointment {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @ManyToOne(optional = false) @JoinColumn(name = "patient_id")
    Patient patient;
    @ManyToOne(optional = false) @JoinColumn(name = "doctor_id")
    Doctor doctor;
    @ManyToOne @JoinColumn(name = "slot_id")
    Slot slot;
    @Column(unique = true)
    Long activeSlotId;
    @Column(name = "scheduled_at", nullable = false)
    LocalDateTime scheduledAt;
    @Column(nullable = false)
    LocalDateTime bookedAt;
    @Column(nullable = false)
    LocalDateTime updatedAt;
    @Column(nullable = false)
    boolean emergency;
    @Column(nullable = false)
    boolean overflow;
    @Column(nullable = false)
    boolean reminderSent;
    @Column(nullable = false)
    boolean confirmed;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20)
    AppointmentStatus status = AppointmentStatus.BOOKED;
    Integer riskScore;
    Integer ruleScore;
    Double predictedProbability;
    @Column(length = 4000)
    String riskDetails;
    Long featureLeadMinutes;
    Double featurePastNoShowRate;
    Boolean featureReminderSent;
    Integer featureDayOfWeek;
    Integer featureAge;
}

@Entity
@Table(name = "on_call_shifts", indexes = @Index(name = "ix_on_call_time", columnList = "starts_at, ends_at"))
class OnCallShift {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @ManyToOne(optional = false) @JoinColumn(name = "doctor_id")
    Doctor doctor;
    @Column(name = "starts_at", nullable = false)
    LocalDateTime startsAt;
    @Column(name = "ends_at", nullable = false)
    LocalDateTime endsAt;
}

enum WaitlistStatus { WAITING, OFFERED, BOOKED, DECLINED, EXPIRED }

@Entity
@Table(name = "waitlist_entries", indexes = @Index(name = "ix_waitlist_doctor_status", columnList = "doctor_id, status, created_at"))
class WaitlistEntry {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @ManyToOne(optional = false) @JoinColumn(name = "patient_id")
    Patient patient;
    @ManyToOne(optional = false) @JoinColumn(name = "doctor_id")
    Doctor doctor;
    @ManyToOne @JoinColumn(name = "slot_id")
    Slot slot;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20)
    WaitlistStatus status = WaitlistStatus.WAITING;
    @Column(name = "created_at", nullable = false)
    LocalDateTime createdAt;
    LocalDateTime offeredAt;
}

@Entity
@Table(name = "audit_log", indexes = @Index(name = "ix_audit_appointment_time", columnList = "appointment_id, created_at"))
class AuditEntry {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @ManyToOne(optional = false) @JoinColumn(name = "appointment_id")
    Appointment appointment;
    @Column(nullable = false, length = 40)
    String action;
    @Column(nullable = false, length = 254)
    String actor;
    @Column(nullable = false, length = 500)
    String details;
    @Column(name = "created_at", nullable = false)
    LocalDateTime createdAt;
}
