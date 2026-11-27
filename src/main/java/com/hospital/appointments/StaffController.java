package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class StaffController {
    private final StaffAccounts users;
    private final PasswordEncoder passwords;
    private final EntityManager db;
    private final Validator validator;
    private final boolean demo;

    StaffController(StaffAccounts users, PasswordEncoder passwords, EntityManager db, Validator validator,
                    @Value("${app.seed.demo}") boolean demo) {
        this.users = users;
        this.passwords = passwords;
        this.db = db;
        this.validator = validator;
        this.demo = demo;
    }

    record NewStaff(@NotBlank @Email @Size(max = 254) String email,
                    @NotBlank @Size(max = 120) String name,
                    @NotBlank @Size(min = 12, max = 72) String password,
                    @NotBlank @Pattern(regexp = "ADMIN|RECEPTIONIST|DOCTOR") String role, Long doctorId) {}

    record AccountPassword(@NotBlank @Size(min = 12, max = 72) String password) {}
    record StaffView(Long id, String email, String name, String role, Long doctorId, Long patientId) {}

    @PostMapping("/staff")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    StaffView provision(@Valid @RequestBody NewStaff request) {
        requireDemoPasswordSetup();
        if (request.role().equals("DOCTOR")) {
            Doctor doctor = request.doctorId() == null ? null
                    : db.find(Doctor.class, request.doctorId(), LockModeType.PESSIMISTIC_WRITE);
            if (doctor == null || !doctor.active) {
                throw ApiProblem.bad("Select an active doctor for this account.");
            }
            verifyDoctorAccountAvailable(doctor.id);
        } else if (request.doctorId() != null) {
            throw ApiProblem.bad("Only doctor accounts can be linked to a doctor record.");
        }
        return create(request.email(), request.name(), request.password(), request.role(), request.doctorId(), null);
    }

    @PostMapping("/patients/{id}/account")
    @PreAuthorize("hasAnyRole('ADMIN','RECEPTIONIST')")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    StaffView provisionPatient(@PathVariable long id, @Valid @RequestBody AccountPassword request) {
        requireDemoPasswordSetup();
        Patient patient = db.find(Patient.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (patient == null) {
            throw ApiProblem.missing("Select an existing patient.");
        }
        if (!patient.active) {
            throw ApiProblem.bad("Choose an active patient record.");
        }
        if (users.existsByPatientId(id)) {
            throw ApiProblem.conflict("This patient already has an account.");
        }
        return create(patient.email, patient.name, request.password(), "PATIENT", null, id);
    }

    @PostMapping("/doctors/{id}/account")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    StaffView provisionDoctor(@PathVariable long id, @Valid @RequestBody AccountPassword request) {
        requireDemoPasswordSetup();
        Doctor doctor = db.find(Doctor.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (doctor == null) {
            throw ApiProblem.missing("Select an existing doctor.");
        }
        if (!doctor.active) {
            throw ApiProblem.bad("Choose an active doctor record.");
        }
        verifyDoctorAccountAvailable(id);
        return create(doctor.email, doctor.name, request.password(), "DOCTOR", id, null);
    }

    private void verifyDoctorAccountAvailable(long doctorId) {
        if (users.existsByDoctorId(doctorId)) {
            throw ApiProblem.conflict("This doctor already has an account.");
        }
    }

    private void requireDemoPasswordSetup() {
        if (!demo) {
            throw ApiProblem.forbidden("Send an invitation so the account owner can choose their password.");
        }
    }

    private StaffView create(String accountEmail, String name, String password, String role, Long doctorId, Long patientId) {
        InitialData.validatePassword(password);
        String email = accountEmail == null ? "" : accountEmail.trim().toLowerCase(Locale.ROOT);
        if (!validator.validateValue(NewStaff.class, "email", email).isEmpty()) {
            throw ApiProblem.bad("Enter a valid email on the record before enabling its account.");
        }
        if (users.existsByEmail(email)) {
            throw ApiProblem.conflict("An account already uses this email.");
        }
        StaffAccount account = InitialData.saveAccount(users, passwords, email, name, password, role, doctorId, patientId);
        return new StaffView(account.id, account.email, account.name, account.role, account.doctorId, account.patientId);
    }
}
