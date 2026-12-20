package com.hospital.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:private_accounts;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "app.seed.demo=false",
        "app.mail.mode=smtp",
        "app.base-url=https://appointments.example.test",
        "app.jwt.secret=local-test-signing-key-for-private-profiles",
        "app.bootstrap.email=owner@example.test",
        "app.bootstrap.password=PrivateOwnerTest123!"
})
@ActiveProfiles("private")
@AutoConfigureMockMvc
@Import(PrivateAccountsTest.MailConfiguration.class)
class PrivateAccountsTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired CapturedMail transport;

    @Test
    void invitedMembersChooseSeparatePasswordsAndOpenTheirOwnProfiles() throws Exception {
        Map<String, String> setupLinks = transport.setupLinks;

        JsonNode options = read(mvc.perform(get("/api/auth/options")).andExpect(status().isOk()));
        assertThat(options.path("demo").asBoolean()).isFalse();
        assertThat(options.path("receptionists")).isEmpty();
        signIn(InitialData.DEMO_ADMIN, InitialData.DEMO_PASSWORD).andExpect(status().isUnauthorized());
        String admin = bearer(signIn("owner@example.test", "PrivateOwnerTest123!"));

        String deskEmail = "private-desk@example.test";
        var deskRegistration = Map.of("email", deskEmail, "name", "Private Receptionist");
        read(send("/api/staff/invitation", admin, deskRegistration).andExpect(status().isCreated()));
        String firstSetupLink = setupLinks.get(deskEmail);
        signIn(deskEmail, InitialData.DEMO_PASSWORD).andExpect(status().isUnauthorized());
        String inviteResponse = send("/api/staff/invitation", admin, deskRegistration).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String secondSetupLink = setupLinks.get(deskEmail);
        assertThat(secondSetupLink).isNotEqualTo(firstSetupLink);
        assertThat(inviteResponse).contains(deskEmail).doesNotContain(token(secondSetupLink));
        activate(firstSetupLink, "FirstDeskTest123!").andExpect(status().is4xxClientError());
        activate(secondSetupLink, InitialData.DEMO_PASSWORD).andExpect(status().isBadRequest());
        activate(secondSetupLink, "PrivateDeskTest123!").andExpect(status().isNoContent());
        activate(secondSetupLink, "OtherDeskTest123!").andExpect(status().is4xxClientError());
        send("/api/staff/invitation", admin, deskRegistration).andExpect(status().isConflict());
        String desk = bearer(signIn(deskEmail, "PrivateDeskTest123!"));

        JsonNode department = read(send("/api/departments", admin, Map.of("name", "Private General Medicine"))
                .andExpect(status().isCreated()));
        String doctorEmail = "private-doctor@example.test";
        JsonNode doctor = read(send("/api/doctors", admin, Map.of("name", "Dr. Private Test", "email", doctorEmail,
                "departmentId", department.path("id").asLong(), "specialty", "General Practice",
                "password", "TemporaryDoctor123!"))
                .andExpect(status().isCreated()));
        String doctorInvite = "/api/doctors/" + doctor.path("id").asLong() + "/invitation";
        send(doctorInvite, desk, null).andExpect(status().isForbidden());
        send(doctorInvite, admin, null).andExpect(status().isConflict());
        assertThat(read(signIn(doctorEmail, "TemporaryDoctor123!").andExpect(status().isOk()))
                .path("passwordChangeRequired").asBoolean()).isTrue();
        send("/api/auth/first-password", null, Map.of("email", doctorEmail, "currentPassword", "TemporaryDoctor123!",
                "newPassword", "PrivateDoctorTest123!")).andExpect(status().isNoContent());
        signIn(doctorEmail, "PrivateDeskTest123!").andExpect(status().isUnauthorized());
        String doctorToken = bearer(signIn(doctorEmail, "PrivateDoctorTest123!"));

        String patientEmail = "private-patient@example.test";
        JsonNode patient = read(send("/api/patients", desk, Map.of("name", "Private Patient", "email", patientEmail,
                "phone", "+91 00000 11001", "birthDate", "1990-05-06", "password", "TemporaryPatient123!"))
                .andExpect(status().isCreated()));
        String patientRecord = "/api/patients/" + patient.path("id").asLong();
        send(patientRecord + "/account", desk, Map.of("password", "StaffChosenTest123!"))
                .andExpect(status().isForbidden());
        send(patientRecord + "/invitation", desk, null).andExpect(status().isConflict());
        send("/api/auth/first-password", null, Map.of("email", patientEmail, "currentPassword", "TemporaryPatient123!",
                "newPassword", "PrivatePatientTest123!")).andExpect(status().isNoContent());
        signIn(patientEmail, "PrivateDoctorTest123!").andExpect(status().isUnauthorized());
        String patientToken = bearer(signIn(patientEmail, "PrivatePatientTest123!"));

        assertThat(profile(desk).path("name").asText()).isEqualTo("Private Receptionist");
        assertThat(profile(doctorToken).path("details").path("specialty").asText()).isEqualTo("General Practice");
        assertThat(profile(patientToken).path("details").path("birthDate").asText()).isEqualTo("1990-05-06");
        mvc.perform(get("/api/profile/schedule").header("Authorization", patientToken)).andExpect(status().isForbidden());
        mvc.perform(get("/api/profile/schedule").header("Authorization", doctorToken)).andExpect(status().isOk());
    }

    private ResultActions activate(String link, String password) throws Exception {
        return send("/api/auth/activate", null, Map.of("token", token(link), "password", password));
    }

    private String token(String link) {
        URI uri = URI.create(link);
        assertThat(uri.getHost()).isEqualTo("appointments.example.test");
        assertThat(uri.getRawQuery()).isNull();
        assertThat(uri.getRawFragment()).startsWith("setup=");
        return uri.getRawFragment().substring("setup=".length());
    }

    private ResultActions signIn(String email, String password) throws Exception {
        return send("/api/auth/login", null, Map.of("email", email, "password", password));
    }

    private String bearer(ResultActions result) throws Exception {
        return "Bearer " + read(result.andExpect(status().isOk())).path("token").asText();
    }

    private JsonNode profile(String bearer) throws Exception {
        return read(mvc.perform(get("/api/profile").header("Authorization", bearer)).andExpect(status().isOk()));
    }

    private ResultActions send(String path, String bearer, Object body) throws Exception {
        var request = post(path);
        if (bearer != null) request.header("Authorization", bearer);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        return mvc.perform(request);
    }

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class MailConfiguration {
        @Bean
        @Primary
        CapturedMail capture(ObjectProvider<JavaMailSender> senders, Clock clock) {
            return new CapturedMail(senders, clock);
        }
    }

    static class CapturedMail extends ReminderTransport {
        final Map<String, String> setupLinks = new HashMap<>();

        CapturedMail(ObjectProvider<JavaMailSender> senders, Clock clock) {
            super(new GoogleRelay(new ObjectMapper(),"smtp","","",false),senders, clock, "smtp", "appointments@example.test");
        }

        @Override
        void send(String recipient, String subject, String plainText, String html, String confirmUrl, String cancelUrl) {
            setupLinks.put(recipient, confirmUrl);
        }
    }
}
