package com.hospital.appointments;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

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

    boolean enabled = true;
}

interface StaffAccounts extends JpaRepository<StaffAccount, Long> {
    Optional<StaffAccount> findByEmailAndEnabledTrue(String email);
    boolean existsByEmail(String email);
}
