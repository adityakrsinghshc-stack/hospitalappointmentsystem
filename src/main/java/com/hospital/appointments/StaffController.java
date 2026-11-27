package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/staff")
class StaffController {
    private final StaffAccounts users;
    private final PasswordEncoder passwords;
    private final EntityManager db;

    StaffController(StaffAccounts users, PasswordEncoder passwords, EntityManager db) {
        this.users = users;
        this.passwords = passwords;
        this.db = db;
    }

    record NewStaff(@NotBlank @Email @Size(max = 254) String email,
                    @NotBlank @Size(max = 120) String name,
                    @NotBlank @Size(min = 12, max = 72) String password,
                    @NotBlank @Pattern(regexp = "ADMIN|RECEPTIONIST|DOCTOR") String role, Long doctorId) {}

    record StaffView(Long id, String email, String name, String role, Long doctorId) {}

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    StaffView provision(@Valid @RequestBody NewStaff request) {
        InitialData.validatePassword(request.password());
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        if (users.existsByEmail(email)) {
            throw ApiProblem.conflict("A staff account already uses this email.");
        }
        if (request.role().equals("DOCTOR")) {
            Doctor doctor = request.doctorId() == null ? null : db.find(Doctor.class, request.doctorId());
            if (doctor == null || !doctor.active) {
                throw ApiProblem.bad("Select an active doctor for this account.");
            }
        } else if (request.doctorId() != null) {
            throw ApiProblem.bad("Only doctor accounts can be linked to a doctor record.");
        }
        StaffAccount staff = InitialData.saveAccount(users, passwords, email, request.name(),
                request.password(), request.role(), request.doctorId());
        return new StaffView(staff.id, staff.email, staff.name, staff.role, staff.doctorId);
    }
}
