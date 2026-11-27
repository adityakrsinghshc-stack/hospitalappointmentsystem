package com.hospital.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hospital.appointments.SchedulingController.AppointmentView;
import com.hospital.appointments.SchedulingController.DepartmentInput;
import com.hospital.appointments.SchedulingController.DoctorInput;
import com.hospital.appointments.SchedulingController.PatientInput;
import com.hospital.appointments.SchedulingController.TimeInput;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:scheduling-workflow;MODE=MySQL;DB_CLOSE_DELAY=-1",
            "app.seed.demo=false",
            "app.bootstrap.email=admin@scheduling.test",
            "app.bootstrap.password=TestAccount123!"
        },
        classes = { HospitalApplication.class, SchedulingWorkflowTest.FixedTime.class })
@ActiveProfiles("demo")
class SchedulingWorkflowTest {
    private static final String ADMIN_EMAIL = "admin@scheduling.test";

    @Autowired
    SchedulingService scheduling;

    @BeforeEach
    void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new StaffAccess.Actor(ADMIN_EMAIL, "ADMIN", null), null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void concurrentBookingsLeaveOneWinnerAndCancellationOffersSlotInOrder() throws Exception {
        long doctor = doctor("Family Medicine", false);
        long first = patient("First");
        long second = patient("Second");
        long third = patient("Third");
        long fourth = patient("Fourth");
        LocalDateTime startsAt = scheduling.now().plusHours(2);
        long slot = scheduling.addSlot(new TimeInput(doctor, startsAt, startsAt.plusMinutes(30))).id();
        assertThatThrownBy(() -> scheduling.addSlot(new TimeInput(doctor, startsAt.plusMinutes(10), startsAt.plusMinutes(35))))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("overlapping slot");

        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        AppointmentView booked;
        try {
            var firstResult = workers.submit(tryBooking(first, slot, start));
            var secondResult = workers.submit(tryBooking(second, slot, start));
            AppointmentView left = firstResult.get(15, TimeUnit.SECONDS);
            AppointmentView right = secondResult.get(15, TimeUnit.SECONDS);
            assertThat(left == null).isNotEqualTo(right == null);
            booked = left == null ? right : left;
        } finally {
            workers.shutdownNow();
        }

        long firstWaiting = scheduling.joinWaitlist(third, doctor).id();
        long secondWaiting = scheduling.joinWaitlist(fourth, doctor).id();
        scheduling.updateStatus(booked.id(), AppointmentStatus.CANCELLED);
        assertThat(scheduling.waitlist()).filteredOn(entry -> entry.id().equals(firstWaiting))
                .singleElement().satisfies(entry -> {
                    assertThat(entry.status()).isEqualTo(WaitlistStatus.OFFERED);
                    assertThat(entry.slotId()).isEqualTo(slot);
                });
        assertThatThrownBy(() -> scheduling.book(first, slot))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("held for a waitlist offer");

        scheduling.declineOffer(firstWaiting);
        AppointmentView replacement = scheduling.acceptOffer(secondWaiting);
        assertThat(replacement.patientId()).isEqualTo(fourth);
        assertThat(replacement.slotId()).isEqualTo(slot);
        assertThat(scheduling.audit(booked.id())).extracting(SchedulingController.AuditView::action)
                .containsExactly("BOOKED", "CANCELLED");
    }

    @Test
    void emergencyReservesEachFourthSlotAndOverflowsWithoutRiskOrAutoNoShow() {
        long doctor = doctor("Obstetrics", true);
        long patient = patient("Urgent");
        long secondPatient = patient("Overflow");
        long routinePatient = patient("Routine");
        LocalDateTime now = scheduling.now();
        scheduling.addShift(new TimeInput(doctor, now.minusHours(1), now.plusHours(2)));
        var slotOne = scheduling.addSlot(new TimeInput(doctor, now.plusMinutes(1), now.plusMinutes(2)));
        var slotTwo = scheduling.addSlot(new TimeInput(doctor, now.plusMinutes(3), now.plusMinutes(4)));
        var slotThree = scheduling.addSlot(new TimeInput(doctor, now.plusMinutes(5), now.plusMinutes(6)));
        var reserved = scheduling.addSlot(new TimeInput(doctor, now.plusMinutes(7), now.plusMinutes(8)));
        assertThat(List.of(slotOne.reserved(), slotTwo.reserved(), slotThree.reserved(), reserved.reserved()))
                .containsExactly(false, false, false, true);
        assertThatThrownBy(() -> scheduling.book(patient, reserved.id()))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("reserved for obstetric emergencies");

        AppointmentView routine = scheduling.book(routinePatient, slotOne.id());
        AppointmentView emergency = scheduling.bookEmergency(patient);
        AppointmentView overflow = scheduling.bookEmergency(secondPatient);
        assertThat(emergency.emergency()).isTrue();
        assertThat(emergency.overflow()).isFalse();
        assertThat(emergency.slotId()).isEqualTo(reserved.id());
        assertThat(emergency.riskScore()).isNull();
        assertThat(overflow.overflow()).isTrue();
        assertThat(overflow.slotId()).isNull();
        assertThat(overflow.scheduledAt()).isEqualTo(now);
        assertThat(overflow.doctorId()).isEqualTo(doctor);
        assertThat(scheduling.coverageGaps(now.minusHours(2), now.plusHours(3))).containsExactly(
                new SchedulingService.CoverageGap(now.minusHours(2), now.minusHours(1)),
                new SchedulingService.CoverageGap(now.plusHours(2), now.plusHours(3)));

        assertThat(scheduling.autoMarkNoShows(now.plusMinutes(30))).isEqualTo(1);
        assertThat(scheduling.appointment(routine.id()).status()).isEqualTo(AppointmentStatus.NO_SHOW);
        assertThat(scheduling.appointment(emergency.id()).status()).isEqualTo(AppointmentStatus.BOOKED);
        assertThat(scheduling.appointment(overflow.id()).status()).isEqualTo(AppointmentStatus.BOOKED);
    }

    @Test
    void concurrentCrossDoctorReschedulesReleaseBothOriginalSlots() throws Exception {
        long firstDoctor = doctor("First Department", false);
        long secondDoctor = doctor("Second Department", false);
        LocalDateTime firstStart = scheduling.now().plusHours(4);
        LocalDateTime nextStart = firstStart.plusHours(1);
        long firstOriginal = scheduling.addSlot(new TimeInput(firstDoctor, firstStart, firstStart.plusMinutes(30))).id();
        long secondOriginal = scheduling.addSlot(new TimeInput(secondDoctor, firstStart, firstStart.plusMinutes(30))).id();
        long firstDestination = scheduling.addSlot(new TimeInput(firstDoctor, nextStart, nextStart.plusMinutes(30))).id();
        long secondDestination = scheduling.addSlot(new TimeInput(secondDoctor, nextStart, nextStart.plusMinutes(30))).id();
        long firstAppointment = scheduling.book(patient("CrossOne"), firstOriginal).id();
        long secondAppointment = scheduling.book(patient("CrossTwo"), secondOriginal).id();

        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> rescheduleWhenReady(firstAppointment, secondDestination, start));
            var second = workers.submit(() -> rescheduleWhenReady(secondAppointment, firstDestination, start));
            assertThat(first.get(15, TimeUnit.SECONDS).doctorId()).isEqualTo(secondDoctor);
            assertThat(second.get(15, TimeUnit.SECONDS).doctorId()).isEqualTo(firstDoctor);
        } finally {
            workers.shutdownNow();
        }
        assertThat(scheduling.slots(firstDoctor, firstStart.toLocalDate())).filteredOn(slot -> slot.id().equals(firstOriginal))
                .singleElement().satisfies(slot -> assertThat(slot.available()).isTrue());
        assertThat(scheduling.slots(secondDoctor, firstStart.toLocalDate())).filteredOn(slot -> slot.id().equals(secondOriginal))
                .singleElement().satisfies(slot -> assertThat(slot.available()).isTrue());
    }

    private Callable<AppointmentView> tryBooking(long patient, long slot, CyclicBarrier start) {
        return () -> {
            authenticate();
            try {
                start.await(5, TimeUnit.SECONDS);
                return scheduling.book(patient, slot);
            } catch (ResponseStatusException failure) {
                assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(failure.getReason()).contains("already booked");
                return null;
            } finally {
                clearAuthentication();
            }
        };
    }

    private AppointmentView rescheduleWhenReady(long appointment, long destination, CyclicBarrier start) throws Exception {
        authenticate();
        try {
            start.await(5, TimeUnit.SECONDS);
            return scheduling.reschedule(appointment, destination);
        } finally {
            clearAuthentication();
        }
    }

    private long doctor(String specialty, boolean obstetric) {
        long department = scheduling.saveDepartment(null, new DepartmentInput(specialty)).id();
        return scheduling.saveDoctor(null, new DoctorInput("Dr. " + specialty, specialty,
                specialty.toLowerCase(Locale.ROOT).replace(' ', '.') + "@scheduling.test", department, obstetric)).id();
    }

    private long patient(String name) {
        return scheduling.savePatient(null, new PatientInput(name, name + "@scheduling.test",
                "+91 00000 00000", LocalDate.of(1990, 1, 1))).id();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedTime {
        @Bean
        @Primary
        Clock schedulingTestClock() {
            return Clock.fixed(Instant.parse("2035-05-01T06:30:00Z"), ZoneId.of("Asia/Kolkata"));
        }
    }
}
