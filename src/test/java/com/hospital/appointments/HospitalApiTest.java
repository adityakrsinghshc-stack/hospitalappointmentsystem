package com.hospital.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:api_test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "app.seed.demo=true",
        "app.mail.mode=demo",
        "app.ai.enabled=false"
})
@ActiveProfiles("demo")
@AutoConfigureMockMvc
class HospitalApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Clock clock;

    @Test
    void loginEnforcesRolesAndDoctorOwnership() throws Exception {
        mvc.perform(get("/api/appointments")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("email", InitialData.DEMO_ADMIN, "password", "incorrect"))))
                .andExpect(status().isUnauthorized());

        JsonNode doctor = login("doctor@hospital.demo");
        String token = bearer(doctor);
        long doctorId = doctor.path("doctorId").asLong();
        JsonNode appointments = read(mvc.perform(get("/api/appointments").param("size", "10")
                .header("Authorization", token)).andExpect(status().isOk())).path("content");
        assertThat(appointments).isNotEmpty();
        for (JsonNode appointment : appointments) {
            assertThat(appointment.path("doctorId").asLong()).isEqualTo(doctorId);
        }
        mvc.perform(post("/api/appointments").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("patientId", 1, "slotId", 1))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/analytics").header("Authorization", token)).andExpect(status().isForbidden());
    }

    @Test
    void demoReceptionistsCanAddDoctorsButCannotEditThem() throws Exception {
        JsonNode receptionists = read(mvc.perform(get("/api/auth/options")).andExpect(status().isOk()))
                .path("receptionists");
        assertThat(receptionists.findValuesAsText("account")).containsExactly("reception", "aditya");
        assertThat(receptionists.findValuesAsText("name")).containsExactly("Riya Das", "Aditya");

        JsonNode aditya = login("aditya@hospital.demo");
        assertThat(aditya.path("name").asText()).isEqualTo("Aditya");
        assertThat(aditya.path("role").asText()).isEqualTo("RECEPTIONIST");
        String token = bearer(aditya);
        JsonNode departments = read(mvc.perform(get("/api/departments").header("Authorization", token))
                .andExpect(status().isOk()));
        long departmentId = departments.get(0).path("id").asLong();
        String doctorInput = body(Map.of("name", "Dr. Samira Jain", "email", "samira@hospital.demo",
                "specialty", "General Practice", "departmentId", departmentId));
        JsonNode doctor = read(mvc.perform(post("/api/doctors").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(doctorInput)).andExpect(status().isCreated()));
        assertThat(doctor.path("departmentId").asLong()).isEqualTo(departmentId);
        mvc.perform(get("/api/doctors").header("Authorization", token)).andExpect(status().isOk());
        mvc.perform(put("/api/doctors/{id}", doctor.path("id").asLong()).header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(doctorInput)).andExpect(status().isForbidden());
        mvc.perform(post("/api/departments").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("name", "New department")))).andExpect(status().isForbidden());
    }

    @Test
    void bookingScoresRiskRejectsDuplicateAndReleasesSlotOnCancellation() throws Exception {
        String admin = bearer(login(InitialData.DEMO_ADMIN));
        String frontDesk = bearer(login("reception@hospital.demo"));
        JsonNode patients = read(mvc.perform(get("/api/patients").header("Authorization", frontDesk))
                .andExpect(status().isOk()));
        long patientId = patients.get(0).path("id").asLong();
        long anotherPatient = patients.get(1).path("id").asLong();
        String date = LocalDate.now(clock).plusDays(3).toString();
        JsonNode slots = read(mvc.perform(get("/api/slots").param("date", date).header("Authorization", frontDesk))
                .andExpect(status().isOk()));
        long slotId = StreamSupport.stream(slots.spliterator(), false)
                .filter(slot -> slot.path("available").asBoolean() && !slot.path("reserved").asBoolean())
                .findFirst().orElseThrow().path("id").asLong();
        JsonNode appointment = read(book(frontDesk, patientId, slotId).andExpect(status().isCreated()));
        long id = appointment.path("id").asLong();
        assertThat(appointment.path("riskScore").isIntegralNumber()).isTrue();
        assertThat(appointment.path("riskScore").asInt()).isBetween(0, 100);
        mvc.perform(get("/api/appointments/{id}/explanation", id).header("Authorization", frontDesk))
                .andExpect(status().isOk());
        book(frontDesk, anotherPatient, slotId).andExpect(status().isConflict());
        mvc.perform(patch("/api/appointments/{id}/status", id).header("Authorization", frontDesk)
                .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("status", "CANCELLED"))))
                .andExpect(status().isOk());
        book(frontDesk, anotherPatient, slotId).andExpect(status().isCreated());
        JsonNode audit = read(mvc.perform(get("/api/appointments/{id}/audit", id)
                .header("Authorization", frontDesk)).andExpect(status().isOk()));
        assertThat(audit.size()).isGreaterThanOrEqualTo(2);
        JsonNode model = read(mvc.perform(get("/api/analytics").header("Authorization", admin))
                .andExpect(status().isOk())).path("model");
        assertThat(model.path("trained").asBoolean()).isTrue();
        assertThat(model.path("sampleCount").asInt()).isGreaterThanOrEqualTo(320);
    }

    @Test
    void reminderPreviewPreservesLinkAndPostingConsumesBothChoices() throws Exception {
        String admin = bearer(login(InitialData.DEMO_ADMIN));
        JsonNode result = read(mvc.perform(post("/api/reminders/run").header("Authorization", admin))
                .andExpect(status().isOk()));
        assertThat(result.path("sent").asInt()).isPositive();
        assertThat(result.path("failed").asInt()).isZero();
        JsonNode messages = read(mvc.perform(get("/api/reminders/demo").header("Authorization", admin))
                .andExpect(status().isOk()));
        JsonNode message = StreamSupport.stream(messages.spliterator(), false)
                .filter(item -> item.path("confirmUrl").isTextual()).findFirst().orElseThrow();
        String confirm = URI.create(message.path("confirmUrl").asText()).getPath();
        String cancel = URI.create(message.path("cancelUrl").asText()).getPath();
        mvc.perform(get(confirm)).andExpect(status().isOk());
        mvc.perform(get(confirm)).andExpect(status().isOk());
        mvc.perform(post(confirm)).andExpect(status().isOk());
        mvc.perform(post(confirm)).andExpect(status().isGone());
        mvc.perform(post(cancel)).andExpect(status().isGone());
    }

    private ResultActions book(String token, long patientId, long slotId) throws Exception {
        return mvc.perform(post("/api/appointments").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("patientId", patientId, "slotId", slotId))));
    }

    private JsonNode login(String email) throws Exception {
        return read(mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("email", email, "password", InitialData.DEMO_PASSWORD))))
                .andExpect(status().isOk()));
    }

    private static String bearer(JsonNode signIn) {
        return "Bearer " + signIn.path("token").asText();
    }

    private JsonNode read(ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsByteArray());
    }

    private String body(Object value) throws Exception {
        return json.writeValueAsString(value);
    }
}
