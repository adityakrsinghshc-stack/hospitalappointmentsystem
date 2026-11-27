package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class ProfileService {
    static final List<String> STAFF_ROLES = List.of("ADMIN", "RECEPTIONIST", "DOCTOR");

    private final EntityManager db;
    private final StaffAccounts accounts;
    private final SchedulingService scheduling;
    private final Clock clock;

    ProfileService(EntityManager db, StaffAccounts accounts, SchedulingService scheduling, Clock clock) {
        this.db = db;
        this.accounts = accounts;
        this.scheduling = scheduling;
        this.clock = clock;
    }

    ProfileView profile() {
        StaffAccount account = accounts.findByEmailAndEnabledTrue(StaffAccess.current().username())
                .orElseThrow(() -> ApiProblem.forbidden("This account is inactive."));
        String zone = clock.getZone().getId();

        return switch (account.role) {
            case "PATIENT" -> {
                Patient patient = account.patientId == null ? null : db.find(Patient.class, account.patientId);
                if (patient == null || !patient.active) {
                    throw ApiProblem.forbidden("This patient profile is inactive.");
                }
                yield new ProfileView(patient.name, account.email, account.role, zone,
                        new ProfileDetails(patient.phone, patient.birthDate, null, null),
                        List.of(), patientAppointments(patient.id));
            }
            case "DOCTOR" -> {
                Doctor doctor = requireActiveDoctor(account.doctorId);
                List<ShiftView> shifts = Stream.concat(workShifts(account.id).stream(), onCallShifts(doctor.id, null).stream())
                        .sorted(Comparator.comparing(ShiftView::startsAt).thenComparing(ShiftView::type))
                        .toList();
                yield new ProfileView(doctor.name, account.email, account.role, zone,
                        new ProfileDetails(null, null, doctor.specialty, doctor.department.name), shifts, List.of());
            }
            case "ADMIN", "RECEPTIONIST" -> new ProfileView(account.name, account.email, account.role, zone,
                    new ProfileDetails(null, null, null, null), workShifts(account.id), List.of());
            default -> throw ApiProblem.forbidden("This account has no profile.");
        };
    }

    DoctorSchedule schedule(LocalDate date) {
        Doctor doctor = requireActiveDoctor(StaffAccess.current().doctorId());
        LocalDate day = date == null ? LocalDate.now(clock) : date;
        LocalDateTime start = day.atStartOfDay();
        LocalDateTime end = start.plusDays(1);
        List<DoctorAppointment> appointments = db.createQuery("""
                from Appointment a join fetch a.patient
                where a.doctor.id = :doctor and a.scheduledAt >= :start and a.scheduledAt < :end
                    and a.status <> :cancelled
                order by a.scheduledAt, a.id
                """, Appointment.class)
                .setParameter("doctor", doctor.id)
                .setParameter("start", start)
                .setParameter("end", end)
                .setParameter("cancelled", AppointmentStatus.CANCELLED)
                .getResultList().stream()
                .map(a -> new DoctorAppointment(a.id, a.patient.name, a.scheduledAt, a.status, a.emergency))
                .toList();
        List<AvailabilityView> availability = scheduling.slots(doctor.id, day).stream()
                .map(slot -> new AvailabilityView(slot.id(), slot.startsAt(), slot.endsAt(),
                        slot.reserved(), slot.available()))
                .toList();
        return new DoctorSchedule(day, appointments, availability, onCallShifts(doctor.id, day));
    }

    List<StaffView> staff() {
        return db.createQuery("""
                from StaffAccount s
                where s.enabled and s.role in :roles
                    and (s.role <> 'DOCTOR' or exists (select d.id from Doctor d where d.id = s.doctorId and d.active))
                order by s.name, s.id
                """, StaffAccount.class)
                .setParameter("roles", STAFF_ROLES)
                .getResultList().stream()
                .map(account -> new StaffView(account.id, account.name, account.role))
                .toList();
    }

    @Transactional
    ShiftView assignShift(long staffId, LocalDateTime startsAt, LocalDateTime endsAt) {
        if (!endsAt.isAfter(startsAt)) {
            throw ApiProblem.bad("Shift end must be after shift start.");
        }
        StaffAccount account = db.find(StaffAccount.class, staffId, LockModeType.PESSIMISTIC_WRITE);
        if (account == null || !account.enabled || !STAFF_ROLES.contains(account.role)) {
            throw ApiProblem.missing("Active staff account not found.");
        }
        if ("DOCTOR".equals(account.role)) {
            requireActiveDoctor(account.doctorId);
        }
        boolean overlaps = !db.createQuery("""
                select s.id from StaffShift s
                where s.account.id = :account and s.startsAt < :end and s.endsAt > :start
                """, Long.class)
                .setParameter("account", account.id)
                .setParameter("start", startsAt)
                .setParameter("end", endsAt)
                .setMaxResults(1)
                .getResultList().isEmpty();
        if (overlaps) {
            throw ApiProblem.conflict("This staff member already has an overlapping work shift.");
        }
        StaffShift shift = new StaffShift(account, startsAt, endsAt);
        db.persist(shift);
        return new ShiftView(shift.id, shift.startsAt, shift.endsAt, ShiftType.WORK);
    }

    private Doctor requireActiveDoctor(Long id) {
        Doctor doctor = id == null ? null : db.find(Doctor.class, id);
        if (doctor == null || !doctor.active) {
            throw ApiProblem.forbidden("This doctor profile is inactive.");
        }
        return doctor;
    }

    private List<PatientAppointment> patientAppointments(long patientId) {
        return db.createQuery("""
                from Appointment a join fetch a.doctor d join fetch d.department
                where a.patient.id = :patient order by a.scheduledAt, a.id
                """, Appointment.class)
                .setParameter("patient", patientId)
                .getResultList().stream()
                .map(a -> new PatientAppointment(a.id, a.doctor.name, a.doctor.department.name, a.scheduledAt, a.status))
                .toList();
    }

    private List<ShiftView> workShifts(long accountId) {
        return db.createQuery("""
                from StaffShift s where s.account.id = :account order by s.startsAt, s.id
                """, StaffShift.class)
                .setParameter("account", accountId)
                .getResultList().stream()
                .map(shift -> new ShiftView(shift.id, shift.startsAt, shift.endsAt, ShiftType.WORK))
                .toList();
    }

    private List<ShiftView> onCallShifts(long doctorId, LocalDate date) {
        String period = date == null ? "" : " and s.startsAt < :end and s.endsAt > :start";
        var query = db.createQuery("from OnCallShift s where s.doctor.id = :doctor"
                + period + " order by s.startsAt, s.id", OnCallShift.class)
                .setParameter("doctor", doctorId);
        if (date != null) {
            query.setParameter("start", date.atStartOfDay());
            query.setParameter("end", date.plusDays(1).atStartOfDay());
        }
        return query.getResultList().stream()
                .map(shift -> new ShiftView(shift.id, shift.startsAt, shift.endsAt, ShiftType.ON_CALL))
                .toList();
    }

    enum ShiftType { WORK, ON_CALL }

    record ProfileDetails(String phone, LocalDate birthDate, String specialty, String departmentName) {}
    record ProfileView(String name, String email, String role, String timeZone, ProfileDetails details,
                       List<ShiftView> shifts, List<PatientAppointment> appointments) {}
    record ShiftView(Long id, LocalDateTime startsAt, LocalDateTime endsAt, ShiftType type) {}
    record PatientAppointment(Long id, String doctorName, String departmentName, LocalDateTime scheduledAt,
                              AppointmentStatus status) {}
    record DoctorAppointment(Long id, String patientName, LocalDateTime scheduledAt,
                             AppointmentStatus status, boolean emergency) {}
    record AvailabilityView(Long id, LocalDateTime startsAt, LocalDateTime endsAt, boolean reserved, boolean available) {}
    record DoctorSchedule(LocalDate date, List<DoctorAppointment> appointments, List<AvailabilityView> availability,
                          List<ShiftView> onCall) {}
    record StaffView(Long id, String name, String role) {}
}
