package com.hospital.appointments;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

@Entity
@Table(name = "staff_shifts", indexes = @Index(
        name = "ix_staff_shift_time", columnList = "staff_user_id, starts_at, ends_at"))
class StaffShift {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "staff_user_id", nullable = false)
    StaffAccount account;

    @Column(name = "starts_at", nullable = false)
    LocalDateTime startsAt;

    @Column(name = "ends_at", nullable = false)
    LocalDateTime endsAt;

    protected StaffShift() {}

    StaffShift(StaffAccount account, LocalDateTime startsAt, LocalDateTime endsAt) {
        this.account = account;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
    }
}
