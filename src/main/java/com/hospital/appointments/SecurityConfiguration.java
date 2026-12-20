package com.hospital.appointments;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
class SecurityConfiguration {
    static final String ISSUER = "hospital-appointment-system";

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecretKey jwtKey(@Value("${app.jwt.secret}") String secret, Environment environment) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 && environment.acceptsProfiles(Profiles.of("demo"))) {
            bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
        }
        if (bytes.length < 32) {
            throw new IllegalStateException("Set APP_JWT_SECRET to 32 or more UTF-8 bytes.");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey key) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        return decoder;
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey key) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, StaffAccounts users) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers
                        .referrerPolicy(policy -> policy.policy(org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                        .contentSecurityPolicy(policy -> policy.policyDirectives(
                                "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; "
                                + "font-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'; object-src 'none'")))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/jobs/due", "/api/auth/login", "/api/auth/activate", "/api/auth/first-password").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/options").permitAll()
                        .requestMatchers("/reminders/respond/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/analytics/retrain", "/api/reminders/run").hasRole("ADMIN")
                        .requestMatchers("/api/analytics/**", "/api/reminders/**").hasAnyRole("ADMIN", "RECEPTIONIST")
                        .requestMatchers("/api/profile", "/api/profile/**").authenticated()
                        .requestMatchers("/api/**").hasAnyRole("ADMIN", "RECEPTIONIST", "DOCTOR")
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/webjars/**", "/**.css", "/**.js", "/assets/**", "/favicon.ico").permitAll()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, cause) -> unauthorized(response))
                        .accessDeniedHandler((request, response, cause) ->
                                writeError(response, HttpServletResponse.SC_FORBIDDEN, "Your role cannot access this action.")))
                .oauth2ResourceServer(oauth -> oauth
                        .authenticationEntryPoint((request, response, cause) -> unauthorized(response))
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(token -> {
                            StaffAccount account = users.findByEmailAndEnabledTrue(token.getSubject())
                                    .orElseThrow(() -> new BadCredentialsException("The account is unavailable."));
                            var actor = new StaffAccess.Actor(account.email, account.role, account.doctorId, account.patientId);
                            return UsernamePasswordAuthenticationToken.authenticated(actor, null,
                                    List.of(new SimpleGrantedAuthority("ROLE_" + account.role)));
                        })))
                .build();
    }

    private static void unauthorized(HttpServletResponse response) throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "Sign in with a valid session.");
    }

    private static void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"message\":\"" + message + "\"}");
    }
}
