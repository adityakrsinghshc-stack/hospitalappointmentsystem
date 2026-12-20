package com.hospital.appointments;

import com.hospital.appointments.SchedulingController.AppointmentView;
import com.hospital.appointments.SchedulingController.AuditView;
import com.hospital.appointments.SchedulingController.DepartmentInput;
import com.hospital.appointments.SchedulingController.DepartmentView;
import com.hospital.appointments.SchedulingController.DoctorInput;
import com.hospital.appointments.SchedulingController.DoctorView;
import com.hospital.appointments.SchedulingController.PageView;
import com.hospital.appointments.SchedulingController.PatientInput;
import com.hospital.appointments.SchedulingController.PatientView;
import com.hospital.appointments.SchedulingController.ShiftView;
import com.hospital.appointments.SchedulingController.SlotView;
import com.hospital.appointments.SchedulingController.TimeInput;
import com.hospital.appointments.SchedulingController.WaitlistView;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class SchedulingService {
    private static final String SYSTEM = "system";
    private static final String PATIENT_LINK = "patient-link";
    private static final String DOCTOR = "DOCTOR";
    private final EntityManager em;
    private final RiskService riskService;
    private final Clock clock;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final DoctorMail doctorMail;
    private final int reserveEvery;
    private final int reservedWindowMinutes;

    SchedulingService(DoctorMail doctorMail, EntityManager em, RiskService riskService, Clock clock, org.springframework.context.ApplicationEventPublisher events,
            @Value("${app.scheduling.emergency-reserve-every:4}") int reserveEvery,
            @Value("${app.scheduling.emergency-reserved-window-minutes:15}") int reservedWindowMinutes) {
        if (reserveEvery < 1 || reservedWindowMinutes < 0) {
            throw new IllegalArgumentException("Emergency slot settings require a positive interval and a non-negative window.");
        }
        this.doctorMail = doctorMail;
        this.em = em;
        this.events = events;
        this.riskService = riskService;
        this.clock = clock;
        this.reserveEvery = reserveEvery;
        this.reservedWindowMinutes = reservedWindowMinutes;
    }

    int reservationInterval() { return reserveEvery; }

    public LocalDateTime now() {
        return LocalDateTime.now(clock).withNano(0);
    }

    @Transactional(readOnly = true)
    List<DepartmentView> departments() {
        return em.createQuery("from Department d order by d.name", Department.class).getResultList()
                .stream().map(SchedulingService::departmentView).toList();
    }

    @Transactional(readOnly = true)
    DepartmentView department(long id) {
        return departmentView(require(Department.class, id, "Department"));
    }

    DepartmentView saveDepartment(Long id, DepartmentInput input) {
        Department department = id == null ? new Department() : lock(Department.class, id, "Department");
        String name = input.name().trim();
        boolean duplicate = em.createQuery("select d.id from Department d where lower(d.name) = :name", Long.class)
                .setParameter("name", name.toLowerCase(Locale.ROOT)).getResultList().stream()
                .anyMatch(other -> !other.equals(id));
        if (duplicate) {
            throw ApiProblem.conflict("A department with this name already exists.");
        }
        department.name = name;
        if (id == null) {
            em.persist(department);
        }
        return departmentView(department);
    }

    void archiveDepartment(long id) {
        Department department = lock(Department.class, id, "Department");
        long doctors = em.createQuery("select count(d) from Doctor d where d.department.id = :id and d.active", Long.class)
                .setParameter("id", id).getSingleResult();
        if (doctors > 0) {
            throw ApiProblem.conflict("Move or archive the department's active doctors first.");
        }
        department.active = false;
    }

    @Transactional(readOnly = true)
    List<DoctorView> doctors() {
        StaffAccess.Actor actor = StaffAccess.current();
        List<Doctor> records = DOCTOR.equals(actor.role())
                ? em.createQuery("from Doctor d where d.id = :id", Doctor.class).setParameter("id", actor.doctorId()).getResultList()
                : em.createQuery("from Doctor d order by d.name", Doctor.class).getResultList();
        return records.stream().map(SchedulingService::doctorView).toList();
    }

    @Transactional(readOnly = true)
    DoctorView doctor(long id) {
        requireDoctorAccess(id);
        return doctorView(require(Doctor.class, id, "Doctor"));
    }

    DoctorView saveDoctor(Long id, DoctorInput input) {
        Doctor doctor = id == null ? new Doctor() : lock(Doctor.class, id, "Doctor");
        Department department = lock(Department.class, input.departmentId(), "Department");
        if (!department.active) {
            throw ApiProblem.conflict("Choose an active department.");
        }
        String email = input.email().trim().toLowerCase(Locale.ROOT);
        boolean duplicate = em.createQuery("select d.id from Doctor d where lower(d.email) = :email", Long.class)
                .setParameter("email", email).getResultList().stream().anyMatch(other -> !other.equals(id));
        if (duplicate) {
            throw ApiProblem.conflict("A doctor with this email already exists.");
        }
        if (id != null && doctor.obstetric && !input.obstetric()) {
            boolean hasReservedSlots = exists("select s.id from Slot s where s.doctor.id = :id and s.active "
                    + "and s.reserved and s.endsAt > :now", Map.of("id", id, "now", now()));
            if (hasReservedSlots || hasUpcomingShift(id)) {
                throw ApiProblem.conflict("Remove future obstetric shifts and reserved slots before changing this doctor's role.");
            }
        }
        doctor.name = input.name().trim();
        doctor.email = email;
        doctor.specialty = input.specialty().trim();
        if ("ADMIN".equals(StaffAccess.current().role())) {
            if (input.birthDate()!=null) doctor.birthDate=input.birthDate();
            if (input.phone()!=null) doctor.phone=input.phone().trim();
        }
        doctor.department = department;
        doctor.obstetric = input.obstetric();
        if (id == null) {
            em.persist(doctor);
        }
        return doctorView(doctor);
    }

    void archiveDoctor(long id) {
        Doctor doctor = lock(Doctor.class, id, "Doctor");
        if (exists("select a.id from Appointment a where a.doctor.id = :id and a.status = :status",
                Map.of("id", id, "status", AppointmentStatus.BOOKED)) || hasUpcomingShift(id)) {
            throw ApiProblem.conflict("Resolve this doctor's bookings and upcoming on-call shifts first.");
        }
        if (exists("select w.id from WaitlistEntry w left join w.slot s where w.doctor.id = :id "
                        + "and (w.status = :waiting or (w.status = :offered and s.startsAt > :now))",
                Map.of("id", id, "waiting", WaitlistStatus.WAITING, "offered", WaitlistStatus.OFFERED, "now", now()))) {
            throw ApiProblem.conflict("Resolve this doctor's waitlist entries first.");
        }
        doctor.active = false;
    }

    @Transactional(readOnly = true)
    List<PatientView> patients(String search) {
        String term = normalizeSearch(search);
        List<Patient> records = em.createQuery("from Patient p where :q = '' or locate(:q, lower(p.name)) > 0 "
                + "or locate(:q, lower(p.email)) > 0 or locate(:q, p.phone) > 0 order by p.name, p.id", Patient.class)
                .setParameter("q", term).getResultList();
        if (records.isEmpty()) {
            return List.of();
        }
        Map<Long, long[]> counts = new HashMap<>();
        List<Object[]> aggregates = em.createQuery("select a.patient.id, a.status, count(a) from Appointment a "
                + "where a.status in :statuses group by a.patient.id, a.status", Object[].class)
                .setParameter("statuses", List.of(AppointmentStatus.SHOWED, AppointmentStatus.NO_SHOW)).getResultList();
        for (Object[] row : aggregates) {
            long[] outcomes = counts.computeIfAbsent((Long) row[0], ignored -> new long[2]);
            outcomes[row[1] == AppointmentStatus.SHOWED ? 0 : 1] = (long) row[2];
        }
        return records.stream().map(patient -> patientView(patient, counts.getOrDefault(patient.id, new long[2]))).toList();
    }

    PatientView savePatient(Long id, PatientInput input) {
        Patient patient = id == null ? new Patient() : lock(Patient.class, id, "Patient");
        if (input.birthDate().isAfter(now().toLocalDate())) {
            throw ApiProblem.bad("Date of birth cannot be in the future.");
        }
        patient.name = input.name().trim();
        patient.email = input.email().trim().toLowerCase(Locale.ROOT);
        patient.phone = input.phone().trim();
        patient.birthDate = input.birthDate();
        if (id == null) {
            em.persist(patient);
        }
        long showed = patientOutcomes(patient.id, AppointmentStatus.SHOWED);
        long noShow = patientOutcomes(patient.id, AppointmentStatus.NO_SHOW);
        return patientView(patient, new long[] {showed, noShow});
    }

    @Transactional(readOnly = true)
    PatientView patient(long id) {
        Patient patient = require(Patient.class, id, "Patient");
        return patientView(patient, new long[] {
                patientOutcomes(id, AppointmentStatus.SHOWED), patientOutcomes(id, AppointmentStatus.NO_SHOW)
        });
    }

    void archivePatient(long id) {
        Patient patient = lock(Patient.class, id, "Patient");
        if (exists("select a.id from Appointment a where a.patient.id = :id and a.status = :status",
                Map.of("id", id, "status", AppointmentStatus.BOOKED))) {
            throw ApiProblem.conflict("Resolve the patient's bookings before archiving the record.");
        }
        if (exists("select w.id from WaitlistEntry w left join w.slot s where w.patient.id = :id "
                        + "and (w.status = :waiting or (w.status = :offered and s.startsAt > :now))",
                Map.of("id", id, "waiting", WaitlistStatus.WAITING, "offered", WaitlistStatus.OFFERED, "now", now()))) {
            throw ApiProblem.conflict("Remove the patient from the waitlist before archiving the record.");
        }
        patient.active = false;
    }

    @Transactional(readOnly = true)
    List<SlotView> slots(Long doctorId, LocalDate date) {
        Long doctor = scopedDoctor(doctorId);
        LocalDateTime time = now();
        LocalDate day = date == null ? time.toLocalDate() : date;
        LocalDateTime start = day.atStartOfDay();
        LocalDateTime end = start.plusDays(1);
        TypedQuery<Slot> query = em.createQuery("from Slot s join fetch s.doctor d where s.active and d.active "
                + "and s.startsAt >= :start and s.startsAt < :end"
                + (doctor == null ? "" : " and d.id = :doctor") + " order by s.startsAt, d.name", Slot.class)
                .setParameter("start", start).setParameter("end", end);
        if (doctor != null) {
            query.setParameter("doctor", doctor);
        }
        List<Slot> records = query.getResultList();
        if (records.isEmpty()) {
            return List.of();
        }
        List<Long> ids = records.stream().map(s -> s.id).toList();
        Set<Long> occupied = em.createQuery("select a.activeSlotId from Appointment a where a.activeSlotId in :ids", Long.class)
                .setParameter("ids", ids).getResultList().stream().collect(Collectors.toSet());
        Set<Long> held = em.createQuery("select w.slot.id from WaitlistEntry w where w.slot.id in :ids and w.status = :status", Long.class)
                .setParameter("ids", ids).setParameter("status", WaitlistStatus.OFFERED).getResultList().stream().collect(Collectors.toSet());
        return records.stream().map(slot -> slotView(slot, slot.startsAt.isAfter(time)
                && !occupied.contains(slot.id) && !held.contains(slot.id))).toList();
    }

    SlotView addSlot(TimeInput input) {
        verifyRange(input.startsAt(), input.endsAt());
        if (!input.startsAt().isAfter(now())) {
            throw ApiProblem.bad("The slot must start in the future.");
        }
        Doctor doctor = lock(Doctor.class, input.doctorId(), "Doctor");
        requireActive(doctor);
        if (exists("select s.id from Slot s where s.doctor.id = :id and s.active and s.startsAt < :end and s.endsAt > :start",
                Map.of("id", doctor.id, "start", input.startsAt(), "end", input.endsAt()))) {
            throw ApiProblem.conflict("The doctor already has an overlapping slot.");
        }
        Slot slot = em.createQuery("from Slot s where s.doctor.id = :id and s.startsAt = :start", Slot.class)
                .setParameter("id", doctor.id).setParameter("start", input.startsAt()).getResultList().stream().findFirst().orElse(null);
        if (slot == null) {
            long count = em.createQuery("select count(s) from Slot s where s.doctor.id = :id", Long.class)
                    .setParameter("id", doctor.id).getSingleResult();
            slot = new Slot();
            slot.doctor = doctor;
            slot.startsAt = input.startsAt();
            slot.endsAt = input.endsAt();
            slot.reserved = doctor.obstetric && (count + 1) % reserveEvery == 0;
            em.persist(slot);
        } else {
            slot.active = true;
            slot.endsAt = input.endsAt();
            slot.reserved &= doctor.obstetric;
        }
        return slotView(slot, true);
    }

    void archiveSlot(long id) {
        Slot slot = lockedSlot(id);
        if (exists("select a.id from Appointment a where a.activeSlotId = :slot and a.status = :status",
                Map.of("slot", slot.id, "status", AppointmentStatus.BOOKED))
                || (slot.startsAt.isAfter(now()) && held(slot.id))) {
            throw ApiProblem.conflict("Release the slot's appointment or waitlist offer first.");
        }
        slot.active = false;
    }

    @Transactional(readOnly = true)
    PageView<AppointmentView> appointments(LocalDate date, Long doctorId, AppointmentStatus status,
            String bucket, String term, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw ApiProblem.bad("Page must be non-negative and size must be between 1 and 100.");
        }
        StringBuilder where = new StringBuilder(" from Appointment a where 1 = 1");
        Map<String, Object> parameters = new LinkedHashMap<>();
        Long doctor = scopedDoctor(doctorId);
        if (doctor != null) {
            where.append(" and a.doctor.id = :doctor");
            parameters.put("doctor", doctor);
        }
        if (date != null) {
            where.append(" and a.scheduledAt >= :start and a.scheduledAt < :end");
            parameters.put("start", date.atStartOfDay());
            parameters.put("end", date.plusDays(1).atStartOfDay());
        }
        if (status != null) {
            where.append(" and a.status = :status");
            parameters.put("status", status);
        }
        String search = normalizeSearch(term);
        if (!search.isEmpty()) {
            where.append(" and (locate(:q, lower(a.patient.name)) > 0 or locate(:q, lower(a.doctor.name)) > 0"
                    + " or locate(:q, lower(a.doctor.department.name)) > 0)");
            parameters.put("q", search);
        }
        switch (normalizeSearch(bucket)) {
            case "" -> { }
            case "low" -> where.append(" and a.riskScore <= 30");
            case "medium" -> where.append(" and a.riskScore between 31 and 60");
            case "high" -> where.append(" and a.riskScore >= 61");
            case "emergency" -> where.append(" and a.emergency");
            default -> throw ApiProblem.bad("Choose LOW, MEDIUM, HIGH or EMERGENCY risk.");
        }
        long total = bind(em.createQuery("select count(a)" + where, Long.class), parameters).getSingleResult();
        List<AppointmentView> content = bind(em.createQuery("select a" + where
                + " order by a.scheduledAt desc, a.id desc", Appointment.class), parameters)
                .setFirstResult(page * size).setMaxResults(size).getResultList().stream()
                .map(SchedulingService::appointmentView).toList();
        return new PageView<>(content, total, (total + size - 1) / size, page, size);
    }

    @Transactional(readOnly = true)
    AppointmentView appointment(long id) {
        Appointment appointment = require(Appointment.class, id, "Appointment");
        requireDoctorAccess(appointment.doctor.id);
        return appointmentView(appointment);
    }

    @Transactional(readOnly = true)
    List<AuditView> audit(long id) {
        Appointment appointment = require(Appointment.class, id, "Appointment");
        requireDoctorAccess(appointment.doctor.id);
        return em.createQuery("from AuditEntry e where e.appointment.id = :id order by e.createdAt, e.id", AuditEntry.class)
                .setParameter("id", id).getResultList().stream()
                .map(e -> new AuditView(e.id, e.action, e.actor, e.details, e.createdAt)).toList();
    }

    AppointmentView book(long patientId, long slotId) {
        Slot slot = lockedSlot(slotId);
        requireRegularSlot(slot, false);
        Patient patient = lock(Patient.class, patientId, "Patient");
        requireActive(patient);
        requirePatientAvailability(patient.id, slot, null);
        return appointmentView(createBooking(patient, slot.doctor, slot, false, false, StaffAccess.current().username()));
    }

    AppointmentView reschedule(long appointmentId, long slotId) {
        Appointment appointment = lockAppointment(appointmentId);
        requireBooked(appointment);
        if (appointment.emergency) {
            throw ApiProblem.conflict("Emergency visits have a separate scheduling workflow.");
        }
        if (!appointment.scheduledAt.isAfter(now())) {
            throw ApiProblem.conflict("Reschedule the appointment before its start time.");
        }
        if (appointment.slot != null && appointment.slot.id.equals(slotId)) {
            return appointmentView(appointment);
        }
        Slot destination = require(Slot.class, slotId, "Slot");
        long formerDoctor = appointment.doctor.id;
        long nextDoctor = destination.doctor.id;
        lock(Doctor.class, Math.min(formerDoctor, nextDoctor), "Doctor");
        if (formerDoctor != nextDoctor) {
            lock(Doctor.class, Math.max(formerDoctor, nextDoctor), "Doctor");
        }
        em.refresh(destination);
        requireRegularSlot(destination, false);
        Patient patient = lock(Patient.class, appointment.patient.id, "Patient");
        requirePatientAvailability(patient.id, destination, appointment.id);
        Slot previousSlot = appointment.slot;
        if (formerDoctor != nextDoctor) doctorMail.enqueue(appointment,"cancelled");
        appointment.slot = destination;
        appointment.doctor = destination.doctor;
        appointment.activeSlotId = destination.id;
        appointment.scheduledAt = destination.startsAt;
        appointment.bookedAt = now();
        appointment.updatedAt = appointment.bookedAt;
        appointment.reminderSent = false;
        appointment.confirmed = false;
        riskService.score(appointment);
        audit(appointment, "RESCHEDULED", StaffAccess.current().username(), "Moved to " + destination.startsAt + ".");
        offerNext(previousSlot);
        notifyPatient(appointment, "rescheduled");
        doctorMail.enqueue(appointment,formerDoctor==nextDoctor?"rescheduled":"booked");
        return appointmentView(appointment);
    }

    AppointmentView updateStatus(long appointmentId, AppointmentStatus status) {
        if (status == AppointmentStatus.BOOKED) {
            throw ApiProblem.bad("Choose SHOWED, NO_SHOW or CANCELLED.");
        }
        Appointment appointment = lockAppointment(appointmentId);
        if (appointment.status != status) {
            changeStatus(appointment, status, StaffAccess.current().username());
        }
        return appointmentView(appointment);
    }

    public Appointment lockAppointment(long id) {
        return lock(Appointment.class, id, "Appointment");
    }

    public void cancelFromReminder(long appointmentId) {
        Appointment appointment = lockAppointment(appointmentId);
        if (appointment.emergency) {
            throw ApiProblem.conflict("This reminder is no longer available.");
        }
        changeStatus(appointment, AppointmentStatus.CANCELLED, PATIENT_LINK);
    }

    public void confirmFromReminder(long appointmentId) {
        Appointment appointment = lockAppointment(appointmentId);
        requireBooked(appointment);
        if (appointment.emergency || !appointment.scheduledAt.isAfter(now())) {
            throw ApiProblem.conflict("This reminder is no longer available.");
        }
        if (!appointment.confirmed) {
            appointment.confirmed = true;
            appointment.updatedAt = now();
            riskService.rescore(appointment);
            audit(appointment, "CONFIRMED", PATIENT_LINK, "The patient confirmed the appointment.");
        }
    }

    public void recordReminderSent(Appointment appointment) {
        appointment.updatedAt = now();
        audit(appointment, "REMINDER_SENT", SYSTEM, "The reminder was sent by email.");
    }

    public int autoMarkNoShows(LocalDateTime cutoff) {
        List<Long> ids = em.createQuery("select a.id from Appointment a join a.slot s where a.status = :status "
                + "and not a.emergency and s.endsAt <= :cutoff order by a.id", Long.class)
                .setParameter("status", AppointmentStatus.BOOKED).setParameter("cutoff", cutoff).getResultList();
        int marked = 0;
        for (long id : ids) {
            Appointment appointment = lockAppointment(id);
            if (appointment.status == AppointmentStatus.BOOKED && !appointment.emergency
                    && appointment.slot != null && !appointment.slot.endsAt.isAfter(cutoff)) {
                appointment.status = AppointmentStatus.NO_SHOW;
                appointment.updatedAt = now();
                audit(appointment, "NO_SHOW", SYSTEM, "No attendance was recorded before the cutoff.");
                marked++;
            }
        }
        return marked;
    }

    private Appointment createBooking(Patient patient, Doctor doctor, Slot slot, boolean emergency, boolean overflow,
            String actor) {
        return createBooking(patient, doctor, slot, emergency, overflow, actor, false);
    }

    private Appointment createBooking(Patient patient, Doctor doctor, Slot slot, boolean emergency, boolean overflow,
            String actor, boolean approved) {
        Appointment appointment = new Appointment();
        appointment.confirmed = approved;
        appointment.patient = patient;
        appointment.doctor = doctor;
        appointment.slot = slot;
        appointment.activeSlotId = slot == null ? null : slot.id;
        appointment.scheduledAt = slot == null ? now() : slot.startsAt;
        appointment.bookedAt = now();
        appointment.updatedAt = appointment.bookedAt;
        appointment.emergency = emergency;
        appointment.overflow = overflow;
        if (!emergency) {
            riskService.score(appointment);
        }
        em.persist(appointment);
        if (approved) {
            doctorMail.confirmation(appointment);
        } else if (!emergency) {
            notifyPatient(appointment, "booked");
            doctorMail.enqueue(appointment,"booked");
        }
        String details = emergency ? (overflow ? "Emergency overflow assigned to the on-call doctor."
                : "Emergency reserved slot assigned.") : "Appointment booked.";
        audit(appointment, overflow ? "EMERGENCY_OVERFLOW" : "BOOKED", actor, details);
        return appointment;
    }

    private void notifyPatient(Appointment visit, String change) {
        Patient patient = (Patient) org.hibernate.Hibernate.unproxy(visit.patient);
        Doctor doctor = (Doctor) org.hibernate.Hibernate.unproxy(visit.doctor);
        events.publishEvent(new VisitMail.Notice(patient.email, change, doctor.name,
                visit.scheduledAt, clock.getZone().getId()));
    }

    private void changeStatus(Appointment appointment, AppointmentStatus status, String actor) {
        requireBooked(appointment);
        LocalDateTime time = now();
        if (status == AppointmentStatus.CANCELLED) {
            if (!appointment.emergency && !appointment.scheduledAt.isAfter(time)) {
                throw ApiProblem.conflict("Cancel before the appointment starts or record attendance.");
            }
            lock(Doctor.class, appointment.doctor.id, "Doctor");
            appointment.activeSlotId = null;
        } else if (status == AppointmentStatus.NO_SHOW && appointment.scheduledAt.isAfter(time)) {
            throw ApiProblem.conflict("Record a no-show after the appointment starts.");
        } else if (status == AppointmentStatus.SHOWED && appointment.scheduledAt.toLocalDate().isAfter(time.toLocalDate())) {
            throw ApiProblem.conflict("Record attendance on or after the appointment date.");
        }
        appointment.status = status;
        appointment.updatedAt = time;
        audit(appointment, status.name(), actor, switch (status) {
            case CANCELLED -> "Appointment cancelled.";
            case NO_SHOW -> "Patient did not attend.";
            case SHOWED -> "Patient attended.";
            default -> throw ApiProblem.bad("Unknown attendance action.");
        });
        if (status == AppointmentStatus.CANCELLED && !appointment.emergency) {
            offerNext(appointment.slot);
            notifyPatient(appointment, "cancelled");
            doctorMail.enqueue(appointment,"cancelled");
        }
    }

    private static void requireBooked(Appointment appointment) {
        if (appointment.status != AppointmentStatus.BOOKED) {
            throw ApiProblem.conflict("Only an active booking can be changed.");
        }
    }

    private void audit(Appointment appointment, String action, String actor, String details) {
        AuditEntry event = new AuditEntry();
        event.appointment = appointment;
        event.action = action;
        event.actor = actor;
        event.details = details;
        event.createdAt = now();
        em.persist(event);
    }

    private static AppointmentView appointmentView(Appointment a) {
        return new AppointmentView(a.id, a.patient.id, a.patient.name, a.doctor.id, a.doctor.name,
                a.doctor.department.name, a.slot == null ? null : a.slot.id, a.scheduledAt, a.bookedAt,
                a.status, a.emergency, a.overflow, a.reminderSent, a.confirmed, a.riskScore, a.ruleScore,
                a.predictedProbability, a.riskDetails);
    }

    @Transactional(readOnly = true)
    List<WaitlistView> waitlist() {
        LocalDateTime time = now();
        return em.createQuery("from WaitlistEntry w order by w.createdAt, w.id", WaitlistEntry.class)
                .getResultList().stream().map(entry -> waitlistView(entry, time)).toList();
    }

    WaitlistView joinWaitlist(long patientId, long doctorId) {
        Doctor doctor = lock(Doctor.class, doctorId, "Doctor");
        Patient patient = lock(Patient.class, patientId, "Patient");
        requireActive(doctor);
        requireActive(patient);
        LocalDateTime time = now();
        boolean alreadyQueued = exists("select w.id from WaitlistEntry w left join w.slot s "
                + "where w.patient.id = :patient and w.doctor.id = :doctor and (w.status = :waiting "
                + "or (w.status = :offered and s.startsAt > :now))",
                Map.of("patient", patient.id, "doctor", doctor.id, "waiting", WaitlistStatus.WAITING,
                        "offered", WaitlistStatus.OFFERED, "now", time));
        if (alreadyQueued) {
            throw ApiProblem.conflict("The patient already has a waitlist entry for this doctor.");
        }
        WaitlistEntry entry = new WaitlistEntry();
        entry.patient = patient;
        entry.doctor = doctor;
        entry.createdAt = time;
        em.persist(entry);
        doctorMail.request(entry);
        return waitlistView(entry, time);
    }

    long approveRequest(long id, Long slotId, LocalDateTime start, LocalDateTime end) {
        Long doctorId = StaffAccess.current().doctorId();
        if (doctorId == null) throw ApiProblem.forbidden("Doctor required.");
        Doctor doctor = lock(Doctor.class, doctorId, "Doctor");
        requireActive(doctor);
        WaitlistEntry entry = em.createQuery("from WaitlistEntry w where w.id=:id and w.doctor.id=:doctor", WaitlistEntry.class)
                .setParameter("id", id).setParameter("doctor", doctorId).getResultStream().findFirst()
                .orElseThrow(() -> ApiProblem.missing("Request not found."));
        boolean held = entry.status == WaitlistStatus.OFFERED;
        if (!held && entry.status != WaitlistStatus.WAITING) throw ApiProblem.conflict("Request already closed.");
        if (held && !entry.slot.id.equals(slotId)) throw ApiProblem.conflict("Use the held time.");
        if (slotId == null) {
            if (start == null || end == null) throw ApiProblem.bad("Choose a time.");
            slotId = addSlot(new TimeInput(doctorId, start, end)).id();
        }
        Slot slot = require(Slot.class, slotId, "Slot");
        if (!slot.doctor.id.equals(doctorId)) throw ApiProblem.missing("Slot not found.");
        slot = lockedSlot(slotId);
        requireRegularSlot(slot, held);
        Patient patient = lock(Patient.class, entry.patient.id, "Patient");
        requireActive(patient);
        requirePatientAvailability(patient.id, slot, null);
        entry.status = WaitlistStatus.BOOKED;
        entry.slot = slot;
        Appointment visit = createBooking(patient, doctor, slot, false, false, StaffAccess.current().username(), true);
        audit(visit, "CONFIRMED", StaffAccess.current().username(), "Doctor approved waitlist request #" + id);
        return visit.id;
    }

    AppointmentView acceptOffer(long id) {
        WaitlistEntry entry = lockedWaitlistEntry(id);
        if (entry.status != WaitlistStatus.OFFERED) {
            throw ApiProblem.conflict("This entry has no active offer.");
        }
        requireRegularSlot(entry.slot, true);
        Patient patient = lock(Patient.class, entry.patient.id, "Patient");
        requireActive(patient);
        requirePatientAvailability(patient.id, entry.slot, null);
        Appointment appointment = createBooking(patient, entry.doctor, entry.slot, false, false, StaffAccess.current().username());
        entry.status = WaitlistStatus.BOOKED;
        return appointmentView(appointment);
    }

    WaitlistView declineOffer(long id) {
        WaitlistEntry entry = lockedWaitlistEntry(id);
        if (entry.status != WaitlistStatus.WAITING && entry.status != WaitlistStatus.OFFERED) {
            throw ApiProblem.conflict("This entry is no longer waiting for a slot.");
        }
        entry.status = WaitlistStatus.DECLINED;
        offerNext(entry.slot);
        return waitlistView(entry, now());
    }

    private WaitlistEntry lockedWaitlistEntry(long id) {
        WaitlistEntry entry = require(WaitlistEntry.class, id, "Waitlist entry");
        lock(Doctor.class, entry.doctor.id, "Doctor");
        em.refresh(entry);
        return entry;
    }

    private void offerNext(Slot slot) {
        if (slot == null || !slot.active || slot.reserved || !slot.doctor.active || !slot.startsAt.isAfter(now())
                || occupied(slot.id) || held(slot.id)) {
            return;
        }
        em.createQuery("from WaitlistEntry w where w.doctor.id = :doctor and w.patient.active and w.status = :status "
                        + "and not exists (select a.id from Appointment a join a.slot s where a.patient.id = w.patient.id "
                        + "and a.status = :booked and s.startsAt < :end and s.endsAt > :start) "
                        + "order by w.createdAt, w.id", WaitlistEntry.class)
                .setParameter("doctor", slot.doctor.id).setParameter("status", WaitlistStatus.WAITING)
                .setParameter("booked", AppointmentStatus.BOOKED)
                .setParameter("start", slot.startsAt).setParameter("end", slot.endsAt)
                .setMaxResults(1).getResultList().stream().findFirst().ifPresent(entry -> {
                    entry.status = WaitlistStatus.OFFERED;
                    entry.slot = slot;
                    entry.offeredAt = now();
                });
    }

    private static WaitlistView waitlistView(WaitlistEntry entry, LocalDateTime now) {
        WaitlistStatus status = entry.status;
        if (status == WaitlistStatus.OFFERED && !entry.slot.startsAt.isAfter(now)) {
            status = WaitlistStatus.EXPIRED;
        }
        return new WaitlistView(entry.id, entry.patient.id, entry.patient.name, entry.doctor.id, entry.doctor.name,
                entry.slot == null ? null : entry.slot.id, status, entry.createdAt, entry.offeredAt);
    }

    @Transactional(readOnly = true)
    List<ShiftView> shifts(LocalDate date) {
        LocalDate day = date == null ? now().toLocalDate() : date;
        return overlappingShifts(day.atStartOfDay(), day.plusDays(1).atStartOfDay()).stream()
                .map(SchedulingService::shiftView).toList();
    }

    ShiftView addShift(TimeInput input) {
        verifyRange(input.startsAt(), input.endsAt());
        if (!input.endsAt().isAfter(now())) {
            throw ApiProblem.bad("Use a shift that is in progress or starts in the future.");
        }
        Doctor doctor = lock(Doctor.class, input.doctorId(), "Doctor");
        requireActive(doctor);
        if (!doctor.obstetric) {
            throw ApiProblem.bad("Choose an obstetric doctor for the on-call roster.");
        }
        if (exists("select s.id from OnCallShift s where s.doctor.id = :id and s.startsAt < :end and s.endsAt > :start",
                Map.of("id", doctor.id, "start", input.startsAt(), "end", input.endsAt()))) {
            throw ApiProblem.conflict("The doctor already has an overlapping on-call shift.");
        }
        OnCallShift shift = new OnCallShift();
        shift.doctor = doctor;
        shift.startsAt = input.startsAt();
        shift.endsAt = input.endsAt();
        em.persist(shift);
        return shiftView(shift);
    }

    void removeShift(long id) {
        OnCallShift seen = require(OnCallShift.class, id, "On-call shift");
        lock(Doctor.class, seen.doctor.id, "Doctor");
        OnCallShift shift = lock(OnCallShift.class, id, "On-call shift");
        em.remove(shift);
    }

    @Transactional(readOnly = true)
    public List<CoverageGap> coverageGaps(LocalDateTime from, LocalDateTime until) {
        if (!until.isAfter(from)) {
            return List.of();
        }
        List<CoverageGap> gaps = new ArrayList<>();
        LocalDateTime coveredUntil = from;
        for (OnCallShift shift : overlappingShifts(from, until)) {
            if (shift.startsAt.isAfter(coveredUntil)) {
                gaps.add(new CoverageGap(coveredUntil, shift.startsAt));
            }
            if (shift.endsAt.isAfter(coveredUntil)) {
                coveredUntil = shift.endsAt;
            }
            if (!coveredUntil.isBefore(until)) {
                return List.copyOf(gaps);
            }
        }
        if (coveredUntil.isBefore(until)) {
            gaps.add(new CoverageGap(coveredUntil, until));
        }
        return List.copyOf(gaps);
    }

    AppointmentView bookEmergency(long patientId) {
        LocalDateTime time = now();
        List<Long> doctorIds = onCallNow(time).stream().map(shift -> shift.doctor.id).distinct().sorted().toList();
        for (long doctorId : doctorIds) {
            lock(Doctor.class, doctorId, "Doctor");
        }
        List<OnCallShift> shifts = onCallNow(time).stream().filter(shift -> doctorIds.contains(shift.doctor.id)).toList();
        if (shifts.isEmpty()) {
            throw ApiProblem.conflict("No obstetric doctor is on call. Contact the hospital emergency department.");
        }
        Patient patient = lock(Patient.class, patientId, "Patient");
        requireActive(patient);
        List<Slot> candidates = em.createQuery("from Slot s where s.doctor.id in :doctors and s.active and s.reserved "
                + "and s.endsAt > :now and s.startsAt <= :latest "
                + "and not exists (select a.id from Appointment a where a.activeSlotId = s.id) "
                + "order by s.startsAt, s.id", Slot.class)
                .setParameter("doctors", doctorIds).setParameter("now", time)
                .setParameter("latest", time.plusMinutes(reservedWindowMinutes)).getResultList();
        Slot available = candidates.stream().filter(slot -> shifts.stream().anyMatch(shift ->
                shift.doctor.id.equals(slot.doctor.id) && !slot.startsAt.isBefore(shift.startsAt)
                        && !slot.endsAt.isAfter(shift.endsAt))).findFirst().orElse(null);
        Doctor doctor = available == null ? shifts.get(0).doctor : available.doctor;
        return appointmentView(createBooking(patient, doctor, available, true, available == null, StaffAccess.current().username()));
    }

    private List<OnCallShift> overlappingShifts(LocalDateTime start, LocalDateTime end) {
        return em.createQuery("from OnCallShift s join fetch s.doctor d where d.active and d.obstetric "
                + "and s.startsAt < :end and s.endsAt > :start order by s.startsAt, s.id", OnCallShift.class)
                .setParameter("start", start).setParameter("end", end).getResultList();
    }

    private List<OnCallShift> onCallNow(LocalDateTime time) {
        return em.createQuery("from OnCallShift s join fetch s.doctor d where d.active and d.obstetric "
                + "and s.startsAt <= :now and s.endsAt > :now order by s.startsAt, s.id", OnCallShift.class)
                .setParameter("now", time).getResultList();
    }

    private boolean hasUpcomingShift(long doctorId) {
        return exists("select s.id from OnCallShift s where s.doctor.id = :id and s.endsAt > :now",
                Map.of("id", doctorId, "now", now()));
    }

    private static ShiftView shiftView(OnCallShift shift) {
        return new ShiftView(shift.id, shift.doctor.id, shift.doctor.name, shift.startsAt, shift.endsAt);
    }

    private Slot lockedSlot(long id) {
        Slot slot = require(Slot.class, id, "Slot");
        lock(Doctor.class, slot.doctor.id, "Doctor");
        em.refresh(slot);
        return slot;
    }

    private void requireRegularSlot(Slot slot, boolean acceptHold) {
        if (!slot.active || !slot.doctor.active) {
            throw ApiProblem.conflict("The slot is no longer available.");
        }
        if (slot.reserved) {
            throw ApiProblem.conflict("This slot is reserved for obstetric emergencies.");
        }
        if (!slot.startsAt.isAfter(now())) {
            throw ApiProblem.conflict("The slot has already started.");
        }
        if (occupied(slot.id)) {
            throw ApiProblem.conflict("The slot is already booked.");
        }
        if (!acceptHold && held(slot.id)) {
            throw ApiProblem.conflict("The slot is held for a waitlist offer.");
        }
    }

    private boolean occupied(long slotId) {
        return exists("select a.id from Appointment a where a.activeSlotId = :slot", Map.of("slot", slotId));
    }

    private boolean held(long slotId) {
        return exists("select w.id from WaitlistEntry w where w.slot.id = :slot and w.status = :status",
                Map.of("slot", slotId, "status", WaitlistStatus.OFFERED));
    }

    private void requirePatientAvailability(long patientId, Slot slot, Long exceptAppointment) {
        String jpql = "select a.id from Appointment a join a.slot s where a.patient.id = :patient "
                + "and a.status = :status and s.startsAt < :end and s.endsAt > :start";
        Map<String, Object> parameters = new HashMap<>(Map.of("patient", patientId, "status", AppointmentStatus.BOOKED,
                "start", slot.startsAt, "end", slot.endsAt));
        if (exceptAppointment != null) {
            jpql += " and a.id <> :except";
            parameters.put("except", exceptAppointment);
        }
        if (exists(jpql, parameters)) {
            throw ApiProblem.conflict("The patient already has an appointment during that slot.");
        }
    }

    private static void requireActive(Doctor doctor) {
        if (!doctor.active) {
            throw ApiProblem.conflict("Choose an active doctor.");
        }
    }

    private static void requireActive(Patient patient) {
        if (!patient.active) {
            throw ApiProblem.conflict("Choose an active patient.");
        }
    }

    private Long scopedDoctor(Long doctorId) {
        StaffAccess.Actor actor = StaffAccess.current();
        if (!DOCTOR.equals(actor.role())) {
            return doctorId;
        }
        if (actor.doctorId() == null || (doctorId != null && !Objects.equals(actor.doctorId(), doctorId))) {
            throw ApiProblem.forbidden("Doctors can view only their own schedules.");
        }
        return actor.doctorId();
    }

    private void requireDoctorAccess(long doctorId) {
        scopedDoctor(doctorId);
    }

    private <T> T require(Class<T> type, long id, String label) {
        T value = em.find(type, id);
        if (value == null) {
            throw ApiProblem.missing(label + " not found.");
        }
        return value;
    }

    private <T> T lock(Class<T> type, long id, String label) {
        // Lock the root row explicitly so Hibernate's eager associations cannot change the lock order.
        List<T> matches = em.createQuery("select e from " + type.getSimpleName() + " e where e.id = :id", type)
                .setParameter("id", id).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        if (matches.isEmpty()) {
            throw ApiProblem.missing(label + " not found.");
        }
        T value = matches.get(0);
        if (type == Doctor.class) {
            em.refresh(value);
        }
        return value;
    }

    private boolean exists(String jpql, Map<String, ?> parameters) {
        return !bind(em.createQuery(jpql, Long.class), parameters).setMaxResults(1).getResultList().isEmpty();
    }

    private static <T> TypedQuery<T> bind(TypedQuery<T> query, Map<String, ?> parameters) {
        parameters.forEach(query::setParameter);
        return query;
    }

    public record CoverageGap(LocalDateTime startsAt, LocalDateTime endsAt) {}

    private long patientOutcomes(long id, AppointmentStatus status) {
        return em.createQuery("select count(a) from Appointment a where a.patient.id = :id and a.status = :status", Long.class)
                .setParameter("id", id).setParameter("status", status).getSingleResult();
    }

    private static DepartmentView departmentView(Department d) {
        return new DepartmentView(d.id, d.name, d.active);
    }

    private static DoctorView doctorView(Doctor d) {
        boolean admin="ADMIN".equals(StaffAccess.current().role());
        return new DoctorView(d.id,d.name,d.specialty,d.email,d.department.id,d.department.name,d.obstetric,d.active,
                admin ? d.birthDate : null, admin ? d.phone : null);
    }

    private static PatientView patientView(Patient p, long[] outcomes) {
        return new PatientView(p.id, p.name, p.email, p.phone, p.birthDate, p.active, outcomes[0], outcomes[1]);
    }

    private static SlotView slotView(Slot s, boolean available) {
        return new SlotView(s.id, s.doctor.id, s.doctor.name, s.startsAt, s.endsAt, s.reserved, available, s.active);
    }

    private static String normalizeSearch(String search) {
        return search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
    }

    private static void verifyRange(LocalDateTime start, LocalDateTime end) {
        if (!end.isAfter(start)) {
            throw ApiProblem.bad("End time must be after the start time.");
        }
    }
}
