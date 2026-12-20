package com.hospital.appointments;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.validation.Validator;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class AccountInvitationService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String INVALID_LINK = "This setup link is invalid or has expired. Request a new invitation.";

    private final StaffAccounts users;
    private final EntityManager db;
    private final Validator validator;
    private final PasswordEncoder passwords;
    private final ReminderTransport transport;
    private final Clock clock;
    private final boolean demo;
    private final String mailMode;
    private final String baseUrl;
    private final boolean staffLink;
    private final Duration lifetime;

    AccountInvitationService(StaffAccounts users, EntityManager db, Validator validator, PasswordEncoder passwords,
                             ReminderTransport transport, Clock clock,
                             @Value("${app.seed.demo}") boolean demo,
                             @Value("${app.mail.mode}") String mailMode,
                             @Value("${app.base-url}") String baseUrl,
                             @Value("${app.accounts.delivery:email}") String delivery,
                             @Value("${app.accounts.invitation-lifetime:PT24H}") Duration emailLifetime,
                             @Value("${app.accounts.staff-link-lifetime:PT30M}") Duration staffLinkLifetime) {
        this.staffLink = switch (delivery) {
            case "email" -> false;
            case "staff-link" -> !demo;
            default -> throw new IllegalArgumentException("Set app.accounts.delivery to email or staff-link.");
        };
        Duration lifetime = staffLink ? staffLinkLifetime : emailLifetime;
        if (lifetime.isNegative() || lifetime.isZero()) {
            throw new IllegalArgumentException("Account invitations require a positive lifetime.");
        }
        this.users = users;
        this.db = db;
        this.validator = validator;
        this.passwords = passwords;
        this.transport = transport;
        this.clock = clock;
        this.demo = demo;
        this.mailMode = mailMode;
        this.baseUrl = baseUrl;
        this.lifetime = lifetime;
    }

    record Invitation(String email, Instant expiresAt,
                      @JsonInclude(JsonInclude.Include.NON_NULL) String setupUrl) {}

    String setupDelivery() {
        return staffLink ? "staff-link" : "email";
    }

    @Transactional
    Invitation invitePatient(long id) {
        Patient patient = db.find(Patient.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (patient == null || !patient.active) {
            throw ApiProblem.missing("Select an active patient record.");
        }
        StaffAccount account = users.findByPatientId(id).orElse(null);
        return issue(account, patient.email, patient.name, "PATIENT", null, id);
    }

    @Transactional
    Invitation inviteDoctor(long id) {
        Doctor doctor = db.find(Doctor.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (doctor == null || !doctor.active) {
            throw ApiProblem.missing("Select an active doctor record.");
        }
        StaffAccount account = users.findByDoctorId(id).orElse(null);
        return issue(account, doctor.email, doctor.name, "DOCTOR", id, null);
    }

    @Transactional
    Invitation inviteReceptionist(String address, String name) {
        String email = canonicalEmail(address);
        StaffAccount account = users.findByEmail(email).orElse(null);
        return issue(account, email, name, "RECEPTIONIST", null, null);
    }

    @Transactional
    void activate(String token, String password) {
        String setupDigest = digest(token);
        StaffAccounts.SetupOwner owner = users.findSetupOwner(setupDigest)
                .orElseThrow(() -> ApiProblem.bad(INVALID_LINK));
        // Lock the member record before the account, in the same order as invitation issuance.
        Patient patient = owner.getPatientId() == null ? null
                : db.find(Patient.class, owner.getPatientId(), LockModeType.PESSIMISTIC_WRITE);
        Doctor doctor = owner.getDoctorId() == null ? null
                : db.find(Doctor.class, owner.getDoctorId(), LockModeType.PESSIMISTIC_WRITE);
        StaffAccount account = users.findBySetupDigest(setupDigest).orElseThrow(() -> ApiProblem.bad(INVALID_LINK));
        if (!owner.getId().equals(account.id) || account.enabled || account.setupExpiresAt == null
                || !account.setupExpiresAt.isAfter(clock.instant())) {
            throw ApiProblem.bad(INVALID_LINK);
        }
        validateOwner(account, patient, doctor);
        InitialData.validatePersonalPassword(password);
        account.passwordHash = passwords.encode(password);
        account.setupDigest = null;
        account.setupExpiresAt = null;
        account.enabled = true;
    }

    private Invitation issue(StaffAccount pending, String address, String name, String role, Long doctorId, Long patientId) {
        if (!staffLink && !demo && !"smtp".equals(mailMode) && !"google".equals(mailMode)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Account invitation email is not configured.");
        }
        String email = canonicalEmail(address);
        if (!validator.validateValue(AccountInvitationController.ReceptionistInput.class, "email", email).isEmpty()) {
            throw ApiProblem.bad("Enter a valid email for this member before sending an invitation.");
        }
        if (pending != null && (pending.enabled || pending.setupDigest == null || !role.equals(pending.role)
                || !Objects.equals(doctorId, pending.doctorId) || !Objects.equals(patientId, pending.patientId))) {
            throw ApiProblem.conflict("This member or email already has an account.");
        }
        if ((pending == null || !email.equals(pending.email)) && users.existsByEmail(email)) {
            throw ApiProblem.conflict("An account already uses this email.");
        }

        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String setupUrl = setupUrl(token);
        StaffAccount account = pending == null ? new StaffAccount() : pending;
        account.email = email;
        account.name = name.trim();
        account.role = role;
        account.doctorId = doctorId;
        account.patientId = patientId;
        account.enabled = false;
        account.passwordHash = "!pending";
        account.setupDigest = digest(token);
        account.setupExpiresAt = clock.instant().plus(lifetime);
        users.saveAndFlush(account);
        if (!staffLink) {
            sendInvitation(account, setupUrl);
        }
        return new Invitation(email, account.setupExpiresAt, staffLink ? setupUrl : null);
    }

    private void validateOwner(StaffAccount account, Patient patient, Doctor doctor) {
        switch (account.role) {
            case "PATIENT" -> {
                if (patient == null || !patient.id.equals(account.patientId) || !patient.active
                        || !account.email.equals(canonicalEmail(patient.email))) {
                    throw ApiProblem.bad(INVALID_LINK);
                }
                account.name = patient.name;
            }
            case "DOCTOR" -> {
                if (doctor == null || !doctor.id.equals(account.doctorId) || !doctor.active
                        || !account.email.equals(canonicalEmail(doctor.email))) {
                    throw ApiProblem.bad(INVALID_LINK);
                }
                account.name = doctor.name;
            }
            case "RECEPTIONIST" -> {
                if (account.doctorId != null || account.patientId != null) {
                    throw ApiProblem.bad(INVALID_LINK);
                }
            }
            default -> throw ApiProblem.bad(INVALID_LINK);
        }
    }

    private void sendInvitation(StaffAccount account, String setupUrl) {
        String message = "You have been invited to Aarogya Sadan Hospital's appointment portal. "
                + "Open this link to choose your account password. The link expires on "
                + account.setupExpiresAt + " and works once.\n\n" + setupUrl;
        try {
            transport.send(account.email, "Set up your Aarogya Sadan Hospital account", message,
                    null, setupUrl, null);
        } catch (MailException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The invitation email could not be sent.");
        }
    }

    private String setupUrl(String token) {
        try {
            URI uri = URI.create(baseUrl);
            String host = uri.getHost();
            boolean localHttp = "http".equalsIgnoreCase(uri.getScheme())
                    && ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host));
            if (host != null && ("https".equalsIgnoreCase(uri.getScheme()) || localHttp)
                    && uri.getUserInfo() == null && uri.getFragment() == null && uri.getQuery() == null) {
                return baseUrl.replaceFirst("/+$", "") + "/#setup=" + token;
            }
        } catch (IllegalArgumentException ignored) {
            // An invalid configured URL makes the invitation unavailable.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The account setup URL is not configured.");
    }

    private static String canonicalEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
