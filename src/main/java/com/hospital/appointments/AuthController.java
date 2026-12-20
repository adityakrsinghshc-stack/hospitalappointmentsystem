package com.hospital.appointments;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
class AuthController {
    private final StaffAccounts users;
    private final PasswordEncoder passwords;
    private final JwtEncoder tokens;
    private final Clock clock;
    private final Duration lifetime;
    private final boolean demo;
    private final boolean doctorMailLive;
    private final boolean demoMail;
    private final String setupDelivery;
    private final String dummyHash;
    private final TemporaryPasswordService temporaryPasswords;

    AuthController(DoctorMail doctorMail, StaffAccounts users, PasswordEncoder passwords, JwtEncoder tokens, Clock clock,
                   AccountInvitationService invitations, TemporaryPasswordService temporaryPasswords,
                   @Value("${app.jwt.lifetime}") Duration lifetime,
                   @Value("${app.seed.demo}") boolean demo,
                   @Value("${app.mail.mode}") String mailMode) {
        this.doctorMailLive = doctorMail.live();
        this.users = users;
        this.passwords = passwords;
        this.tokens = tokens;
        this.clock = clock;
        this.lifetime = lifetime;
        this.demo = demo;
        this.demoMail = "demo".equals(mailMode);
        this.setupDelivery = invitations.setupDelivery();
        this.dummyHash = passwords.encode("placeholder-for-unknown-account");
        this.temporaryPasswords = temporaryPasswords;
    }

    record Credentials(@NotBlank @Email @Size(max = 254) String email, @NotBlank @Size(max = 72) String password) {}
    record SignIn(String token, String email, String name, String role, Long doctorId, Long patientId,
                  boolean passwordChangeRequired) {}
    record FirstPassword(@NotBlank @Email @Size(max = 254) String email,
                         @NotBlank @Size(max = 72) String currentPassword,
                         @NotBlank @Size(min = 12, max = 72) String newPassword) {}
    record Options(boolean demo, boolean demoMail, boolean doctorMailLive, String timeZone,
                   List<InitialData.DemoReceptionist> receptionists, String demoPatientEmail, String setupDelivery) {}

    @GetMapping("/options")
    Options options() {
        return new Options(demo, demoMail, doctorMailLive, clock.getZone().getId(),
                demo ? InitialData.DEMO_RECEPTIONISTS : List.of(),
                demo ? InitialData.DEMO_PATIENT_EMAIL : null, setupDelivery);
    }

    @PostMapping("/login")
    SignIn login(@Valid @RequestBody Credentials request) {
        StaffAccount user = users.findByEmailAndEnabledTrue(request.email().trim().toLowerCase(Locale.ROOT)).orElse(null);
        boolean temporary = user != null && user.passwordHash.startsWith(TemporaryPasswordService.TEMPORARY);
        String hash = user == null ? dummyHash : temporary
                ? user.passwordHash.substring(TemporaryPasswordService.TEMPORARY.length()) : user.passwordHash;
        boolean matching = request.password().getBytes(StandardCharsets.UTF_8).length <= 72
                && passwords.matches(request.password(), hash);
        if (user == null || !matching || (!demo && InitialData.DEMO_PASSWORD.equals(request.password()))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Email or password is incorrect.");
        }
        if (temporary) {
            return new SignIn(null, user.email, user.name, user.role, user.doctorId, user.patientId, true);
        }

        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(SecurityConfiguration.ISSUER)
                .subject(user.email)
                .issuedAt(now)
                .expiresAt(now.plus(lifetime))
                .build();
        String token = tokens.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
        return new SignIn(token, user.email, user.name, user.role, user.doctorId, user.patientId, false);
    }

    @PostMapping("/first-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void firstPassword(@Valid @RequestBody FirstPassword input) {
        try {
            temporaryPasswords.changeFirstPassword(input.email(), input.currentPassword(), input.newPassword());
        } catch (BadCredentialsException ex) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Email or temporary password is incorrect.");
        }
    }
}
