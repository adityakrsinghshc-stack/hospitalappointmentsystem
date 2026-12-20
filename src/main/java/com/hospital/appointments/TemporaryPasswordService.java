package com.hospital.appointments;

import java.time.LocalDate;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TemporaryPasswordService {
    static final String TEMPORARY = "!temporary!";
    private final StaffAccounts users;
    private final PasswordEncoder passwords;
    private final SchedulingService scheduling;

    TemporaryPasswordService(StaffAccounts users, PasswordEncoder passwords, SchedulingService scheduling) {
        this.users = users;
        this.passwords = passwords;
        this.scheduling = scheduling;
    }

    @Transactional
    SchedulingController.DoctorView createDoctor(SchedulingController.DoctorInput input, String password) {
        InitialData.validatePersonalPassword(password);
        String normalized = input.email().trim().toLowerCase(Locale.ROOT);
        if (users.existsByEmail(normalized)) {
            throw ApiProblem.conflict("An account already uses this email.");
        }
        var doctor = scheduling.saveDoctor(null, input);
        StaffAccount account = new StaffAccount();
        account.email = normalized;
        account.name = doctor.name();
        account.role = "DOCTOR";
        account.doctorId = doctor.id();
        account.passwordHash = TEMPORARY + passwords.encode(password);
        users.saveAndFlush(account);
        return doctor;
    }

    @Transactional
    SchedulingController.PatientView create(String name, String email, String phone, LocalDate birthDate, String password) {
        InitialData.validatePersonalPassword(password);
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        if (users.existsByEmail(normalized)) {
            throw ApiProblem.conflict("An account already uses this email.");
        }
        var patient = scheduling.savePatient(null, new SchedulingController.PatientInput(name, normalized, phone, birthDate));
        StaffAccount account = new StaffAccount();
        account.email = normalized;
        account.name = patient.name();
        account.role = "PATIENT";
        account.patientId = patient.id();
        account.passwordHash = TEMPORARY + passwords.encode(password);
        users.saveAndFlush(account);
        return patient;
    }

    @Transactional
    void changeFirstPassword(String email, String current, String replacement) {
        InitialData.validatePersonalPassword(replacement);
        StaffAccount account = users.findByEmail(email.trim().toLowerCase(Locale.ROOT))
                .orElseThrow(() -> new BadCredentialsException("Invalid sign-in details."));
        boolean linkedMember = ("PATIENT".equals(account.role) && account.patientId != null)
                || ("DOCTOR".equals(account.role) && account.doctorId != null);
        if (current.getBytes(StandardCharsets.UTF_8).length > 72
                || !linkedMember || !account.enabled
                || !account.passwordHash.startsWith(TEMPORARY)
                || !passwords.matches(current, account.passwordHash.substring(TEMPORARY.length()))
                || !users.findByEmailAndEnabledTrue(account.email).isPresent()) {
            throw new BadCredentialsException("Invalid sign-in details.");
        }
        if (passwords.matches(replacement, account.passwordHash.substring(TEMPORARY.length()))) {
            throw ApiProblem.bad("Choose a different personal password.");
        }
        account.passwordHash = passwords.encode(replacement);
    }
}
