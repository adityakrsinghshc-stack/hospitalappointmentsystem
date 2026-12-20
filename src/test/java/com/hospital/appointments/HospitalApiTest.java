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
        "springdoc.api-docs.enabled=true", "springdoc.swagger-ui.enabled=true", "app.ai.enabled=false"
})
@ActiveProfiles("demo")
@AutoConfigureMockMvc
class HospitalApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Clock clock;
    @Test
    void patientBookingAndVisitPrivacy() throws Exception {
        String base="/api/profile/care/";
        var first=login("patient1@example.test");
        var pat=bearer(first);
        var other=bearer(login("patient2@example.test"));
        var doc=login("doctor@hospital.demo");
        var doctor=bearer(doc);
        var id=doc.path("doctorId").asLong();
        var date=LocalDate.now(clock).plusDays(5).toString();
        var cards=read(mvc.perform(get(base+"doctors").header("Authorization",pat)).andExpect(status().isOk()));
        assertThat(cards.size()).isPositive();
        assertThat(cards.toString()).doesNotContain("email","patientName");
        var slots=read(mvc.perform(get(base+"openings").param("doctorId",""+id).param("date",date)
                .header("Authorization",pat)).andExpect(status().isOk()));
        var visit=read(mvc.perform(post(base+"book").header("Authorization",pat).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("slotId",slots.get(0).get("id").asLong())))).andExpect(status().isOk()));
        var move=body(Map.of("slotId",slots.get(1).get("id").asLong(),"visitId",visit.get("id").asLong()));
        mvc.perform(post(base+"book").header("Authorization",other).contentType(MediaType.APPLICATION_JSON)
                .content(move)).andExpect(status().isNotFound());
        mvc.perform(post(base+"book").header("Authorization",pat).contentType(MediaType.APPLICATION_JSON)
                .content(move)).andExpect(status().isOk());
        mvc.perform(post(base+"queue/"+id+"/join").header("Authorization",pat)).andExpect(status().isNoContent());
        var queue=read(mvc.perform(get(base+"queue").header("Authorization",pat)).andExpect(status().isOk()));
        String leave=base+"queue/"+queue.get(0).get("id").asLong()+"/leave";
        mvc.perform(post(leave).header("Authorization",other)).andExpect(status().isNotFound());
        mvc.perform(post(leave).header("Authorization",pat)).andExpect(status().isNoContent());
        var notes=body(Map.of("summary","Sample summary","prescription","Sample record"));
        mvc.perform(post(base+"records/"+visit.get("id").asLong()).header("Authorization",doctor)
                .contentType(MediaType.APPLICATION_JSON).content(notes)).andExpect(status().isConflict());
        var visits=read(mvc.perform(get("/api/profile").header("Authorization",pat)).andExpect(status().isOk())).get("appointments");
        var past=StreamSupport.stream(visits.spliterator(),false).filter(v->v.path("status").asText().equals("SHOWED"))
                .findFirst().orElseThrow();

        String author = switch (past.path("doctorName").asText()) {
            case "Dr. Mira Shah" -> "mira";
            case "Dr. Neha Iyer" -> "neha";
            case "Dr. Vikram Nair" -> "vikram";
            case "Dr. Rohan Mehta" -> "rohan";
            default -> "doctor";
        };
        var route=base+"records/"+past.get("id").asLong();
        mvc.perform(post(route).header("Authorization",pat).contentType(MediaType.APPLICATION_JSON).content(notes))
                .andExpect(status().isForbidden());
        mvc.perform(post(route).header("Authorization",bearer(login((author.equals("doctor")?"mira":"doctor")+"@hospital.demo")))
                .contentType(MediaType.APPLICATION_JSON).content(notes)).andExpect(status().isNotFound());
        mvc.perform(post(route).header("Authorization",bearer(login(author+"@hospital.demo")))
                .contentType(MediaType.APPLICATION_JSON).content(notes)).andExpect(status().isOk());
        assertThat(read(mvc.perform(get(base+"records").header("Authorization",pat)).andExpect(status().isOk())).toString()).contains("Sample record");
        assertThat(read(mvc.perform(get(base+"records").header("Authorization",other)).andExpect(status().isOk())).toString()).doesNotContain("Sample record");
    }
    @Test
    void deskCoverageAndAdminReports() throws Exception {
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        assertThat(read(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())).path("paths")
                .has("/api/emergency/status")).isTrue();
        String desk = bearer(login("reception@hospital.demo"));
        String admin = bearer(login(InitialData.DEMO_ADMIN));
        assertThat(read(mvc.perform(get("/api/emergency/status").header("Authorization",desk))
                .andExpect(status().isOk())).path("interval").asInt()).isEqualTo(4);
        String today = LocalDate.now(clock).toString();
        for (String type : java.util.List.of("xlsx","pdf")) {
            var url = "/api/analytics/report/"+type+"?from="+today+"&to="+today;
            mvc.perform(get(url).header("Authorization",desk)).andExpect(status().isForbidden());
            byte[] data = mvc.perform(get(url).header("Authorization",admin)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray();
            if (type.equals("pdf")) {
                try (var pdf = org.apache.pdfbox.Loader.loadPDF(data)) {
                    assertThat(pdf.getNumberOfPages()).isPositive();
                }
            } else {
                try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(data))) {
                    assertThat(book.getSheetAt(0).getSheetName()).isEqualTo("Attendance");
                }
            }
        }
        assertThat(SmsReminder.eligible("+919999999999","")).isFalse();
        assertThat(SmsReminder.eligible("+919999999999","+919999999999")).isTrue();
    }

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
                "specialty", "General Practice", "departmentId", departmentId, "password", "DoctorTemporary123!"));
        JsonNode doctor = read(mvc.perform(post("/api/doctors").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(doctorInput)).andExpect(status().isCreated()));
        assertThat(doctor.path("departmentId").asLong()).isEqualTo(departmentId);
        mvc.perform(get("/api/doctors").header("Authorization", token)).andExpect(status().isOk());
        mvc.perform(put("/api/doctors/{id}", doctor.path("id").asLong()).header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(doctorInput)).andExpect(status().isForbidden());
        mvc.perform(post("/api/departments").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("name", "New department")))).andExpect(status().isCreated());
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

    @Test
    void patientProfileShowsOnlyTheSignedInPatientsVisits() throws Exception {
        String desk = bearer(login("reception@hospital.demo"));
        JsonNode first = login("patient1@example.test");
        JsonNode second = login("patient2@example.test");
        long doctorId = login("doctor@hospital.demo").path("doctorId").asLong();
        String date = LocalDate.now(clock).plusDays(4).toString();
        var slots = freeSlots(desk, doctorId, date);
        JsonNode ownVisit = read(book(desk, first.path("patientId").asLong(), slots.get(0))
                .andExpect(status().isCreated()));
        JsonNode otherVisit = read(book(desk, second.path("patientId").asLong(), slots.get(1))
                .andExpect(status().isCreated()));

        String patient = bearer(first);
        mvc.perform(post("/api/profile/personal").header("Authorization", patient)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("gender","Test","bloodGroup","O+","address","Test Road"))))
                .andExpect(status().isNoContent());
        assertThat(read(mvc.perform(get("/api/profile").header("Authorization",patient))
                .andExpect(status().isOk())).path("details").path("address").asText()).isEqualTo("Test Road");
        assertThat(read(mvc.perform(get("/api/profile").header("Authorization",bearer(second)))
                .andExpect(status().isOk())).path("details").path("address").asText()).isNotEqualTo("Test Road");
        mvc.perform(post("/api/profile/personal").header("Authorization",desk)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("gender","","bloodGroup","","address","")))).andExpect(status().isForbidden());
        mvc.perform(post("/api/profile/visits/{id}/cancel", otherVisit.path("id").asLong())
                .header("Authorization",patient)).andExpect(status().isNotFound());
        for (String choice : java.util.List.of("confirm","cancel")) {
            mvc.perform(post("/api/profile/visits/{id}/{choice}",ownVisit.path("id").asLong(),choice)
                    .header("Authorization",patient)).andExpect(status().isNoContent());
        }
        mvc.perform(get("/api/emergency/status").header("Authorization",patient)).andExpect(status().isForbidden());
        JsonNode profile = read(mvc.perform(get("/api/profile").header("Authorization", patient)
                .param("patientId", second.path("patientId").asText())).andExpect(status().isOk()));
        assertThat(profile.path("role").asText()).isEqualTo("PATIENT");
        assertThat(profile.path("email").asText()).isEqualTo("patient1@example.test");
        assertThat(profile.path("details").path("phone").asText()).isNotBlank();
        assertThat(profile.path("appointments").findValuesAsText("id"))
                .contains(ownVisit.path("id").asText()).doesNotContain(otherVisit.path("id").asText());
        mvc.perform(get("/api/patients").header("Authorization", patient)).andExpect(status().isForbidden());
        mvc.perform(get("/api/appointments/{id}/explanation", otherVisit.path("id").asLong())
                .header("Authorization", patient)).andExpect(status().isForbidden());
        mvc.perform(get("/api/profile/schedule").header("Authorization", patient)).andExpect(status().isForbidden());
        mvc.perform(get("/api/profile/staff").header("Authorization", patient)).andExpect(status().isForbidden());
    }

    @Test
    void doctorScheduleUsesTheSignedInDoctorAndShowsPatientAndTime() throws Exception {
        String desk = bearer(login("reception@hospital.demo"));
        JsonNode firstDoctor = login("doctor@hospital.demo");
        JsonNode secondDoctor = login("rohan@hospital.demo");
        long firstDoctorId = firstDoctor.path("doctorId").asLong();
        long secondDoctorId = secondDoctor.path("doctorId").asLong();
        long firstPatient = login("patient1@example.test").path("patientId").asLong();
        long secondPatient = login("patient2@example.test").path("patientId").asLong();
        String date = LocalDate.now(clock).plusDays(6).toString();
        JsonNode ownVisit = read(book(desk, firstPatient, freeSlots(desk, firstDoctorId, date).get(0))
                .andExpect(status().isCreated()));
        JsonNode otherVisit = read(book(desk, secondPatient, freeSlots(desk, secondDoctorId, date).get(0))
                .andExpect(status().isCreated()));

        String doctor = bearer(firstDoctor);
        JsonNode schedule = read(mvc.perform(get("/api/profile/schedule").header("Authorization", doctor)
                .param("date", date).param("doctorId", String.valueOf(secondDoctorId))).andExpect(status().isOk()));
        assertThat(schedule.path("date").asText()).isEqualTo(date);
        JsonNode visits = schedule.path("appointments");
        assertThat(visits.findValuesAsText("id")).containsExactly(ownVisit.path("id").asText());
        assertThat(visits.findValuesAsText("id")).doesNotContain(otherVisit.path("id").asText());
        assertThat(visits.get(0).path("patientName").asText()).isEqualTo(ownVisit.path("patientName").asText());
        assertThat(visits.get(0).path("scheduledAt").asText()).isEqualTo(ownVisit.path("scheduledAt").asText());
        assertThat(schedule.path("availability")).isNotEmpty();
        JsonNode profile = read(mvc.perform(get("/api/profile").header("Authorization", doctor))
                .andExpect(status().isOk()));
        assertThat(profile.path("details").path("specialty").asText()).isEqualTo("Internal Medicine");
    }

    @Test
    void staffProfilesShowTheirOwnShifts() throws Exception {
        String admin = bearer(login(InitialData.DEMO_ADMIN));
        String reception = bearer(login("aditya@hospital.demo"));
        JsonNode accounts = read(mvc.perform(get("/api/profile/staff").header("Authorization", admin))
                .andExpect(status().isOk()));
        JsonNode recipient = StreamSupport.stream(accounts.spliterator(), false)
                .filter(account -> "Aditya".equals(account.path("name").asText())).findFirst().orElseThrow();
        assertThat(accounts.findValuesAsText("role")).doesNotContain("PATIENT");
        String day = LocalDate.now(clock).plusDays(2).toString();
        String shiftInput = body(Map.of("staffId", recipient.path("id").asLong(),
                "startsAt", day + "T20:00:00", "endsAt", day + "T21:00:00"));
        mvc.perform(post("/api/profile/shifts").header("Authorization", reception)
                .contentType(MediaType.APPLICATION_JSON).content(shiftInput)).andExpect(status().isForbidden());
        JsonNode shift = read(mvc.perform(post("/api/profile/shifts").header("Authorization", admin)
                .contentType(MediaType.APPLICATION_JSON).content(shiftInput)).andExpect(status().isCreated()));
        mvc.perform(post("/api/profile/shifts").header("Authorization", admin)
                .contentType(MediaType.APPLICATION_JSON).content(shiftInput)).andExpect(status().isConflict());
        JsonNode receptionProfile = read(mvc.perform(get("/api/profile").header("Authorization", reception))
                .andExpect(status().isOk()));
        assertThat(receptionProfile.path("name").asText()).isEqualTo("Aditya");
        assertThat(receptionProfile.path("shifts").findValuesAsText("id")).contains(shift.path("id").asText());
        JsonNode adminProfile = read(mvc.perform(get("/api/profile").header("Authorization", admin))
                .andExpect(status().isOk()));
        assertThat(adminProfile.path("role").asText()).isEqualTo("ADMIN");
        assertThat(adminProfile.path("shifts").findValuesAsText("id")).doesNotContain(shift.path("id").asText());
    }

    @Test
    void receptionistCanEnableAPatientProfileAccount() throws Exception {
        String receptionist = bearer(login("reception@hospital.demo"));
        String email = "profile-test@example.test";
        String password = "ProfileTest123!";
        JsonNode patient = read(mvc.perform(post("/api/patients").header("Authorization", receptionist)
                .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("name", "Profile Test Patient",
                        "email", email, "phone", "+91 00000 11000", "birthDate", "1988-06-06",
                        "password", password))))
                .andExpect(status().isCreated()));
        assertThat(patient.path("id").asLong()).isPositive();
        JsonNode first = login(email, password);
        assertThat(first.path("passwordChangeRequired").asBoolean()).isTrue();
        mvc.perform(post("/api/auth/first-password").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("email", email, "currentPassword", password, "newPassword", "PersonalProfile123!"))))
                .andExpect(status().isNoContent());
        JsonNode signIn = login(email, "PersonalProfile123!");
        assertThat(signIn.path("role").asText()).isEqualTo("PATIENT");
        JsonNode profile = read(mvc.perform(get("/api/profile").header("Authorization", bearer(signIn)))
                .andExpect(status().isOk()));
        assertThat(profile.path("name").asText()).isEqualTo("Profile Test Patient");
        assertThat(profile.path("details").path("birthDate").asText()).isEqualTo("1988-06-06");
        assertThat(profile.path("appointments")).isEmpty();
    }

    private java.util.List<Long> freeSlots(String token, long doctorId, String date) throws Exception {
        JsonNode slots = read(mvc.perform(get("/api/slots").param("date", date)
                .param("doctorId", String.valueOf(doctorId)).header("Authorization", token)).andExpect(status().isOk()));
        return StreamSupport.stream(slots.spliterator(), false)
                .filter(slot -> slot.path("available").asBoolean() && !slot.path("reserved").asBoolean())
                .map(slot -> slot.path("id").asLong()).toList();
    }

    private ResultActions book(String token, long patientId, long slotId) throws Exception {
        return mvc.perform(post("/api/appointments").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(body(Map.of("patientId", patientId, "slotId", slotId))));
    }

    private JsonNode login(String email) throws Exception {
        return login(email, InitialData.DEMO_PASSWORD);
    }

    private JsonNode login(String email, String password) throws Exception {
        return read(mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("email", email, "password", password))))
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
