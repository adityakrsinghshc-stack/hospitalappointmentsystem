package com.hospital.appointments;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

@Entity
@Table(name = "staff_users")
class StaffAccount {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;

    @Column(nullable = false, unique = true, length = 254)
    String email;

    @Column(nullable = false, length = 120)
    String name;

    @Column(nullable = false, length = 150)
    String passwordHash;

    @Column(nullable = false, length = 24)
    String role;

    Long doctorId;

    @Column(unique = true)
    Long patientId;

    boolean enabled = true;
}

interface StaffAccounts extends JpaRepository<StaffAccount, Long> {
    @Query("""
            select account from StaffAccount account
            where account.email = :email and account.enabled = true
            and (account.role <> 'PATIENT' or exists (
                select patient.id from Patient patient where patient.id = account.patientId and patient.active = true))
            and (account.role <> 'DOCTOR' or exists (
                select doctor.id from Doctor doctor where doctor.id = account.doctorId and doctor.active = true))
            """)
    Optional<StaffAccount> findByEmailAndEnabledTrue(@Param("email") String email);

    boolean existsByEmail(String email);
    boolean existsByDoctorId(Long doctorId);
    boolean existsByPatientId(Long patientId);
}
