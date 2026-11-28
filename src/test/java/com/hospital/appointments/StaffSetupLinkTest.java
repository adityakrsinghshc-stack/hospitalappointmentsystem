package com.hospital.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:staff_setup_link;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "app.seed.demo=false",
        "app.mail.mode=demo",
        "app.accounts.delivery=staff-link",
        "app.base-url=https://hospital.example.test",
        "app.jwt.secret=local-test-signing-key-for-staff-setup-links",
        "app.bootstrap.email=admin-staff-link@example.test",
        "app.bootstrap.password=InitialAdminTest123!"
})
@ActiveProfiles("private")
@AutoConfigureMockMvc
class StaffSetupLinkTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ReminderTransport transport;
    @Autowired Clock clock;

    @Test
    void authorizedStaffCanIssueAnExpiringSingleUseLinkWithoutMail() throws Exception {
        String email = "staff-link-test@example.test";
        String privatePassword = "StaffLinkOwnerTest123!";
        var member = Map.of("name", "Setup Link Test", "email", email);
        JsonNode options = body(mvc.perform(get("/api/auth/options")).andExpect(status().isOk()));
        assertThat(options.path("setupDelivery").asText()).isEqualTo("staff-link");
        assertThat(options.toString()).doesNotContain("#setup=");
        submit("/api/staff/invitation", null, member).andExpect(status().isUnauthorized());

        var owner = Map.of("email", "admin-staff-link@example.test", "password", "InitialAdminTest123!");
        String admin = bearer(submit("/api/auth/login", null, owner));
        JsonNode first = body(submit("/api/staff/invitation", admin, member).andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store"))));
        assertThat(first.path("email").asText()).isEqualTo(email);
        assertThat(Duration.between(clock.instant(), Instant.parse(first.path("expiresAt").asText())))
                .isBetween(Duration.ofMinutes(29), Duration.ofMinutes(30));
        String previousToken = setupToken(first);

        JsonNode second = body(submit("/api/staff/invitation", admin, member).andExpect(status().isCreated()));
        String currentToken = setupToken(second);
        assertThat(currentToken).isNotEqualTo(previousToken);
        var memberCredentials = Map.of("email", email, "password", privatePassword);
        submit("/api/auth/login", null, memberCredentials).andExpect(status().isUnauthorized());
        createPassword(previousToken, privatePassword).andExpect(status().isBadRequest());
        createPassword(currentToken, privatePassword).andExpect(status().isNoContent());
        createPassword(currentToken, "ReplayAttemptTest123!").andExpect(status().isBadRequest());

        String receptionist = bearer(submit("/api/auth/login", null, memberCredentials));
        JsonNode profile = body(mvc.perform(get("/api/profile").header("Authorization", receptionist))
                .andExpect(status().isOk()));
        assertThat(profile.path("name").asText()).isEqualTo("Setup Link Test");
        assertThat(profile.path("role").asText()).isEqualTo("RECEPTIONIST");
        submit("/api/staff/invitation", receptionist, Map.of("name", "Other", "email", "other@example.test"))
                .andExpect(status().isForbidden());
        assertThat(transport.demoMessages()).isEmpty();
    }

    private String setupToken(JsonNode response) {
        URI link = URI.create(response.path("setupUrl").asText());
        assertThat(link.getScheme()).isEqualTo("https");
        assertThat(link.getHost()).isEqualTo("hospital.example.test");
        assertThat(link.getRawQuery()).isNull();
        assertThat(link.getRawFragment()).matches("setup=[A-Za-z0-9_-]{43}");
        return link.getRawFragment().substring("setup=".length());
    }

    private ResultActions createPassword(String token, String password) throws Exception {
        return submit("/api/auth/activate", null, Map.of("token", token, "password", password));
    }

    private ResultActions submit(String path, String bearer, Object body) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        if (bearer != null) request.header("Authorization", bearer);
        return mvc.perform(request);
    }

    private JsonNode body(ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsString());
    }

    private String bearer(ResultActions response) throws Exception {
        return "Bearer " + body(response.andExpect(status().isOk())).path("token").asText();
    }
}
