package com.hospital.appointments;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class SchedulingController {
    private static final String ADMIN = "hasRole('ADMIN')";
    private static final String DESK = "hasAnyRole('ADMIN','RECEPTIONIST')";
    private static final String STAFF = "hasAnyRole('ADMIN','RECEPTIONIST','DOCTOR')";

    private final SchedulingService scheduling;
    private final TemporaryPasswordService temporaryPasswords;

    SchedulingController(SchedulingService scheduling, TemporaryPasswordService temporaryPasswords) {
        this.scheduling = scheduling;
        this.temporaryPasswords = temporaryPasswords;
    }

    @GetMapping("/departments")
    @PreAuthorize(STAFF)
    List<DepartmentView> departments() {
        return scheduling.departments();
    }

    @GetMapping("/departments/{id}")
    @PreAuthorize(STAFF)
    DepartmentView department(@PathVariable long id) {
        return scheduling.department(id);
    }

    @PostMapping("/departments")
    @PreAuthorize(DESK)
    @ResponseStatus(HttpStatus.CREATED)
    DepartmentView addDepartment(@Valid @RequestBody DepartmentInput input) {
        return scheduling.saveDepartment(null, input);
    }

    @PutMapping("/departments/{id}")
    @PreAuthorize(ADMIN)
    DepartmentView editDepartment(@PathVariable long id, @Valid @RequestBody DepartmentInput input) {
        return scheduling.saveDepartment(id, input);
    }

    @DeleteMapping("/departments/{id}")
    @PreAuthorize(ADMIN)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void archiveDepartment(@PathVariable long id) {
        scheduling.archiveDepartment(id);
    }

    @GetMapping("/doctors")
    @PreAuthorize(STAFF)
    List<DoctorView> doctors() {
        return scheduling.doctors();
    }

    @GetMapping("/doctors/{id}")
    @PreAuthorize(STAFF)
    DoctorView doctor(@PathVariable long id) {
        return scheduling.doctor(id);
    }

    @PostMapping("/doctors")
    @PreAuthorize(DESK)
    @ResponseStatus(HttpStatus.CREATED)
    DoctorView addDoctor(@Valid @RequestBody NewDoctorInput input) {
        return temporaryPasswords.createDoctor(new DoctorInput(input.name(), input.specialty(), input.email(),
                input.departmentId(), input.obstetric(), input.birthDate(), input.phone()), input.password());
    }

    @PutMapping("/doctors/{id}")
    @PreAuthorize(ADMIN)
    DoctorView editDoctor(@PathVariable long id, @Valid @RequestBody DoctorInput input) {
        return scheduling.saveDoctor(id, input);
    }

    @DeleteMapping("/doctors/{id}")
    @PreAuthorize(ADMIN)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void archiveDoctor(@PathVariable long id) {
        scheduling.archiveDoctor(id);
    }

    @GetMapping("/patients")
    @PreAuthorize(DESK)
    List<PatientView> patients(@RequestParam(required = false) String q) {
        return scheduling.patients(q);
    }

    @GetMapping("/patients/{id}")
    @PreAuthorize(DESK)
    PatientView patient(@PathVariable long id) {
        return scheduling.patient(id);
    }

    @PostMapping("/patients")
    @PreAuthorize(DESK)
    @ResponseStatus(HttpStatus.CREATED)
    PatientView addPatient(@Valid @RequestBody NewPatientInput input) {
        return temporaryPasswords.create(input.name(), input.email(), input.phone(), input.birthDate(), input.password());
    }

    @PutMapping("/patients/{id}")
    @PreAuthorize(DESK)
    PatientView editPatient(@PathVariable long id, @Valid @RequestBody PatientInput input) {
        return scheduling.savePatient(id, input);
    }

    @DeleteMapping("/patients/{id}")
    @PreAuthorize(DESK)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void archivePatient(@PathVariable long id) {
        scheduling.archivePatient(id);
    }

    @GetMapping("/slots")
    @PreAuthorize(STAFF)
    List<SlotView> slots(@RequestParam(required = false) Long doctorId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return scheduling.slots(doctorId, date);
    }

    @PostMapping("/slots")
    @PreAuthorize(ADMIN)
    @ResponseStatus(HttpStatus.CREATED)
    SlotView addSlot(@Valid @RequestBody TimeInput input) {
        return scheduling.addSlot(input);
    }

    @DeleteMapping("/slots/{id}")
    @PreAuthorize(ADMIN)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void archiveSlot(@PathVariable long id) {
        scheduling.archiveSlot(id);
    }

    @GetMapping("/appointments")
    @PreAuthorize(STAFF)
    PageView<AppointmentView> appointments(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Long doctorId,
            @RequestParam(required = false) AppointmentStatus status,
            @RequestParam(required = false) String risk,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return scheduling.appointments(date, doctorId, status, risk, q, page, size);
    }

    @GetMapping("/appointments/{id}")
    @PreAuthorize(STAFF)
    AppointmentView appointment(@PathVariable long id) {
        return scheduling.appointment(id);
    }

    @PostMapping("/appointments")
    @PreAuthorize(DESK)
    @ResponseStatus(HttpStatus.CREATED)
    AppointmentView book(@Valid @RequestBody BookingInput input) {
        return scheduling.book(input.patientId(), input.slotId());
    }

    @PatchMapping("/appointments/{id}/reschedule")
    @PreAuthorize(DESK)
    AppointmentView reschedule(@PathVariable long id, @Valid @RequestBody RescheduleInput input) {
        return scheduling.reschedule(id, input.slotId());
    }

    @PatchMapping("/appointments/{id}/status")
    @PreAuthorize(DESK)
    AppointmentView updateStatus(@PathVariable long id, @Valid @RequestBody StatusInput input) {
        return scheduling.updateStatus(id, input.status());
    }

    @GetMapping("/appointments/{id}/audit")
    @PreAuthorize(STAFF)
    List<AuditView> audit(@PathVariable long id) {
        return scheduling.audit(id);
    }

    @GetMapping("/waitlist")
    @PreAuthorize(DESK)
    List<WaitlistView> waitlist() {
        return scheduling.waitlist();
    }

    @PostMapping("/waitlist")
    @PreAuthorize(DESK)
    @ResponseStatus(HttpStatus.CREATED)
    WaitlistView joinWaitlist(@Valid @RequestBody WaitlistInput input) {
        return scheduling.joinWaitlist(input.patientId(), input.doctorId());
    }

    @PatchMapping("/waitlist/{id}/accept")
    @PreAuthorize(DESK)
    AppointmentView acceptOffer(@PathVariable long id) {
        return scheduling.acceptOffer(id);
    }

    @PatchMapping("/waitlist/{id}/decline")
    @PreAuthorize(DESK)
    WaitlistView declineOffer(@PathVariable long id) {
        return scheduling.declineOffer(id);
    }

    @GetMapping("/on-call")
    @PreAuthorize(DESK)
    List<ShiftView> shifts(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return scheduling.shifts(date);
    }

    @PostMapping("/on-call")
    @PreAuthorize(ADMIN)
    @ResponseStatus(HttpStatus.CREATED)
    ShiftView addShift(@Valid @RequestBody TimeInput input) {
        return scheduling.addShift(input);
    }

    @DeleteMapping("/on-call/{id}")
    @PreAuthorize(ADMIN)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeShift(@PathVariable long id) {
        scheduling.removeShift(id);
    }

    @GetMapping("/on-call/gaps")
    @PreAuthorize(DESK)
    List<SchedulingService.CoverageGap> coverageGaps(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        LocalDate day = date == null ? scheduling.now().toLocalDate() : date;
        return scheduling.coverageGaps(day.atStartOfDay(), day.plusDays(1).atStartOfDay());
    }

    record EmergencyStatus(java.time.LocalDateTime now, int interval) {}

    @GetMapping("/emergency/status")
    @PreAuthorize(DESK)
    EmergencyStatus emergencyStatus() {
        return new EmergencyStatus(scheduling.now(), scheduling.reservationInterval());
    }

    @PostMapping("/emergency")
    @PreAuthorize(DESK)
    @ResponseStatus(HttpStatus.CREATED)
    AppointmentView bookEmergency(@Valid @RequestBody EmergencyInput input) {
        return scheduling.bookEmergency(input.patientId());
    }

    record DepartmentInput(@NotBlank @Size(max = 100) String name) {}
    record DoctorInput(@NotBlank @Size(max = 100) String name, @NotBlank @Size(max = 100) String specialty,
            @NotBlank @Email @Size(max = 254) String email, @Positive long departmentId, boolean obstetric,
            @jakarta.validation.constraints.Past LocalDate birthDate, @Size(max=40) String phone) {
        DoctorInput(String name,String specialty,String email,long departmentId,boolean obstetric) {
            this(name,specialty,email,departmentId,obstetric,null,null);
        }
    }
    record PatientInput(@NotBlank @Size(max = 100) String name, @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(max = 40) String phone, @NotNull LocalDate birthDate) {}
    record NewDoctorInput(@NotBlank @Size(max = 100) String name, @NotBlank @Size(max = 100) String specialty,
            @NotBlank @Email @Size(max = 254) String email, @Positive long departmentId, boolean obstetric,
            @jakarta.validation.constraints.Past LocalDate birthDate, @Size(max=40) String phone,
            @NotBlank @Size(min = 12, max = 72) String password) {}
    record NewPatientInput(@NotBlank @Size(max = 100) String name, @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(max = 40) String phone, @NotNull LocalDate birthDate,
            @NotBlank @Size(min = 12, max = 72) String password) {}
    record TimeInput(@Positive long doctorId, @NotNull LocalDateTime startsAt, @NotNull LocalDateTime endsAt) {}
    record BookingInput(@Positive long patientId, @Positive long slotId) {}
    record RescheduleInput(@Positive long slotId) {}
    record StatusInput(@NotNull AppointmentStatus status) {}
    record WaitlistInput(@Positive long patientId, @Positive long doctorId) {}
    record EmergencyInput(@Positive long patientId) {}

    record DepartmentView(Long id, String name, boolean active) {}
    record DoctorView(Long id, String name, String specialty, String email, Long departmentId,
            String departmentName, boolean obstetric, boolean active, LocalDate birthDate, String phone) {}
    record PatientView(Long id, String name, String email, String phone, LocalDate birthDate, boolean active,
            long visitCount, long noShowCount) {}
    record SlotView(Long id, Long doctorId, String doctorName, LocalDateTime startsAt, LocalDateTime endsAt,
            boolean reserved, boolean available, boolean active) {}
    record AppointmentView(Long id, Long patientId, String patientName, Long doctorId, String doctorName,
            String departmentName, Long slotId, LocalDateTime scheduledAt, LocalDateTime bookedAt,
            AppointmentStatus status, boolean emergency, boolean overflow, boolean reminderSent, boolean confirmed,
            Integer riskScore, Integer ruleScore, Double predictedProbability, String riskDetails) {}
    record AuditView(Long id, String action, String actor, String details, LocalDateTime createdAt) {}
    record WaitlistView(Long id, Long patientId, String patientName, Long doctorId, String doctorName, Long slotId,
            WaitlistStatus status, LocalDateTime createdAt, LocalDateTime offeredAt) {}
    record ShiftView(Long id, Long doctorId, String doctorName, LocalDateTime startsAt, LocalDateTime endsAt) {}
    record PageView<T>(List<T> content, long totalElements, long totalPages, int number, int size) {}
}
