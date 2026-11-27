package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class InitialData implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(InitialData.class);
    static final String DEMO_ADMIN = "admin@hospital.demo";
    static final String DEMO_PASSWORD = "DemoPass123!";
    static final List<DemoReceptionist> DEMO_RECEPTIONISTS = List.of(
            new DemoReceptionist("reception", "Riya Das"),
            new DemoReceptionist("aditya", "Aditya"));

    record DemoReceptionist(String account, String name) {
        String email() {
            return account + "@hospital.demo";
        }
    }

    private final EntityManager db;
    private final TransactionTemplate transactions;
    private final StaffAccounts users;
    private final PasswordEncoder passwords;
    private final RiskService risk;
    private final Clock clock;
    private final boolean demo;
    private final int reserveEvery;
    private final String adminEmail;
    private final String adminPassword;

    InitialData(EntityManager db, TransactionTemplate transactions, StaffAccounts users, PasswordEncoder passwords,
                RiskService risk, Clock clock, @Value("${app.seed.demo}") boolean demo,
                @Value("${app.scheduling.emergency-reserve-every:4}") int reserveEvery,
                @Value("${app.bootstrap.email}") String adminEmail, @Value("${app.bootstrap.password}") String adminPassword) {
        this.db = db;
        this.transactions = transactions;
        this.users = users;
        this.passwords = passwords;
        this.risk = risk;
        this.clock = clock;
        this.demo = demo;
        this.reserveEvery = reserveEvery;
        this.adminEmail = adminEmail;
        this.adminPassword = adminPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        transactions.executeWithoutResult(status -> {
            if (demo) {
                if (!users.existsByEmail(DEMO_ADMIN)) {
                    if (users.count() != 0 || db.createQuery("select count(p) from Patient p", Long.class).getSingleResult() != 0) {
                        throw new IllegalStateException("Demo seed requires an empty application database.");
                    }
                    createDemo();
                }
                seedDemoReceptionists();
            } else if (users.count() == 0) {
                if (adminEmail.isBlank() || adminPassword.isBlank()) {
                    throw new IllegalStateException("Set APP_BOOTSTRAP_EMAIL and APP_BOOTSTRAP_PASSWORD for the first admin.");
                }
                validatePassword(adminPassword);
                saveAccount(users, passwords, adminEmail, "Hospital administrator", adminPassword, "ADMIN", null);
            }
        });
        var model = risk.train();
        if (model.trained()) {
            log.info("No-show model trained on startup using {} completed appointment snapshots.", model.sampleCount());
        }
    }

    static void validatePassword(String password) {
        if (password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw ApiProblem.bad("Use a password of at least 12 characters and at most 72 UTF-8 bytes.");
        }
    }

    static StaffAccount saveAccount(StaffAccounts users, PasswordEncoder passwords, String email, String name,
                                    String password, String role, Long doctorId) {
        StaffAccount user = new StaffAccount();
        user.email = email.trim().toLowerCase(Locale.ROOT);
        user.name = name.trim();
        user.passwordHash = passwords.encode(password);
        user.role = role;
        user.doctorId = doctorId;
        return users.save(user);
    }

    private void createDemo() {
        LocalDateTime now = LocalDateTime.now(clock).withSecond(0).withNano(0);
        LocalDate today = now.toLocalDate();
        Department medicine = department("General Medicine");
        Department cardio = department("Cardiology");
        Department obstetrics = department("Obstetrics");
        Department dermatology = department("Dermatology");
        Doctor[] doctors = {
            doctor("Dr. Ananya Rao", "Internal Medicine", medicine, false, "doctor"),
            doctor("Dr. Rohan Mehta", "Cardiology", cardio, false, "rohan"),
            doctor("Dr. Mira Shah", "Obstetrics", obstetrics, true, "mira"),
            doctor("Dr. Neha Iyer", "Obstetrics", obstetrics, true, "neha"),
            doctor("Dr. Vikram Nair", "Dermatology", dermatology, false, "vikram")
        };

        String[] first = {"Aarav", "Isha", "Meera", "Ravi", "Nisha", "Kabir", "Sana", "Diya",
                "Zoya", "Aditi", "Priya", "Kiran", "Ira", "Maya", "Arjun", "Dev"};
        String[] last = {"Kapoor", "Menon", "Patel", "Verma"};
        var patients = new ArrayList<Patient>();
        for (int i = 0; i < 32; i++) {
            Patient patient = new Patient();
            patient.name = first[i % first.length] + " " + last[(i + i / first.length) % last.length];
            patient.email = "patient" + (i + 1) + "@example.test";
            patient.phone = "+91 00000 " + String.format(Locale.ROOT, "%05d", i + 1);
            patient.birthDate = today.minusYears(17 + (i * 7) % 66).minusMonths(i % 12);
            db.persist(patient);
            patients.add(patient);
        }

        saveAccount(users, passwords, DEMO_ADMIN, "Asha Sen", DEMO_PASSWORD, "ADMIN", null);
        saveAccount(users, passwords, "doctor@hospital.demo", "Dr. Ananya Rao", DEMO_PASSWORD, "DOCTOR", doctors[0].id);

        seedHistory(today, doctors, patients);
        seedSchedule(now, doctors, patients);
        for (int day = 0; day < 14; day++) {
            LocalDate date = today.plusDays(day);
            OnCallShift shift = new OnCallShift();
            shift.doctor = doctors[2 + day % 2];
            shift.startsAt = date.atStartOfDay();
            shift.endsAt = date.plusDays(1).atStartOfDay();
            db.persist(shift);
        }
    }

    private void seedDemoReceptionists() {
        for (DemoReceptionist receptionist : DEMO_RECEPTIONISTS) {
            if (!users.existsByEmail(receptionist.email())) {
                saveAccount(users, passwords, receptionist.email(), receptionist.name(), DEMO_PASSWORD, "RECEPTIONIST", null);
            }
        }
    }

    private void seedHistory(LocalDate today, Doctor[] doctors, List<Patient> patients) {
        Random random = new Random(8127);
        List<List<SeedOutcome>> history = new ArrayList<>();
        for (Patient patient : patients) {
            history.add(new ArrayList<>());
        }
        for (int i = 0; i < 320; i++) {
            LocalDateTime start = today.minusDays(80).plusDays(i / 4).atTime(9 + 2 * (i % 4), 0);
            Doctor doctor = doctors[i % doctors.length];
            Slot slot = slot(doctor, start, false);
            int patientIndex = random.nextInt(patients.size());
            Patient patient = patients.get(patientIndex);
            int leadDays = 1 + random.nextInt(40);
            var appointment = appointment(patient, slot, start.minusDays(leadDays));
            var knownOutcomes = history.get(patientIndex).stream()
                    .filter(outcome -> !outcome.recordedAt().isAfter(appointment.bookedAt)).toList();
            long earlierNoShows = knownOutcomes.stream().filter(SeedOutcome::noShow).count();
            appointment.featureLeadMinutes = leadDays * 1_440L;
            appointment.featurePastNoShowRate = knownOutcomes.isEmpty() ? 0
                    : (double) earlierNoShows / knownOutcomes.size();
            appointment.featureReminderSent = random.nextBoolean();
            appointment.reminderSent = appointment.featureReminderSent;
            appointment.featureDayOfWeek = start.getDayOfWeek().getValue();
            appointment.featureAge = Period.between(patient.birthDate, appointment.bookedAt.toLocalDate()).getYears();
            double logOdds = -2.8 + 0.063 * leadDays + 2.1 * appointment.featurePastNoShowRate
                    + (appointment.reminderSent ? 0 : 0.62) + (appointment.featureDayOfWeek >= 5 ? 0.44 : 0)
                    + (appointment.featureAge < 25 ? 0.35 : 0);
            double syntheticProbability = 1.0 / (1.0 + Math.exp(-logOdds));
            boolean noShow = random.nextDouble() < syntheticProbability;
            appointment.status = noShow ? AppointmentStatus.NO_SHOW : AppointmentStatus.SHOWED;
            appointment.updatedAt = slot.endsAt;
            appointment.activeSlotId = null;
            risk.rescore(appointment);
            appointment.predictedProbability = syntheticProbability;
            db.persist(appointment);
            history.get(patientIndex).add(new SeedOutcome(slot.endsAt, noShow));
        }
    }

    private record SeedOutcome(LocalDateTime recordedAt, boolean noShow) {}

    private void seedSchedule(LocalDateTime now, Doctor[] doctors, List<Patient> patients) {
        LocalDate today = now.toLocalDate();
        int slotsPerDay = 8;
        for (int day = 0; day < 8; day++) {
            for (int d = 0; d < doctors.length; d++) {
                Doctor doctor = doctors[d];
                for (int index = 0; index < slotsPerDay; index++) {
                    LocalDateTime start = today.plusDays(day).atTime(9 + index, 0);
                    int ordinal = day * slotsPerDay + index + 1;
                    Slot slot = slot(doctor, start, doctor.obstetric && ordinal % reserveEvery == 0);
                    if (slot.reserved || day > 1 || (index + d) % 4 != 0) {
                        continue;
                    }
                    Patient patient = patients.get((day * 13 + d * 6 + index) % patients.size());
                    var appointment = appointment(patient, slot, start.minusDays(2 + (d + index) * 2L));
                    risk.score(appointment);
                    if (slot.endsAt.isBefore(now)) {
                        appointment.status = d % 3 == 0 ? AppointmentStatus.NO_SHOW : AppointmentStatus.SHOWED;
                        appointment.updatedAt = slot.endsAt;
                        appointment.activeSlotId = null;
                    }
                    db.persist(appointment);
                    AuditEntry event = new AuditEntry();
                    event.appointment = appointment;
                    event.actor = "DEMO_SEED";
                    event.action = appointment.status == AppointmentStatus.BOOKED ? "BOOKED" : appointment.status.name();
                    event.details = "Synthetic demonstration record";
                    event.createdAt = appointment.updatedAt;
                    db.persist(event);
                }
            }
        }
    }

    private Department department(String name) {
        Department department = new Department();
        department.name = name;
        db.persist(department);
        return department;
    }

    private Doctor doctor(String name, String specialty, Department department, boolean obstetric, String emailPrefix) {
        Doctor doctor = new Doctor();
        doctor.name = name;
        doctor.specialty = specialty;
        doctor.department = department;
        doctor.obstetric = obstetric;
        doctor.email = emailPrefix + "@hospital.demo";
        db.persist(doctor);
        return doctor;
    }

    private Slot slot(Doctor doctor, LocalDateTime start, boolean reserved) {
        Slot slot = new Slot();
        slot.doctor = doctor;
        slot.startsAt = start;
        slot.endsAt = start.plusMinutes(30);
        slot.reserved = reserved;
        db.persist(slot);
        return slot;
    }

    private Appointment appointment(Patient patient, Slot slot, LocalDateTime booked) {
        Appointment appointment = new Appointment();
        appointment.patient = patient;
        appointment.doctor = slot.doctor;
        appointment.slot = slot;
        appointment.activeSlotId = slot.id;
        appointment.bookedAt = booked;
        appointment.updatedAt = booked;
        appointment.scheduledAt = slot.startsAt;
        return appointment;
    }
}
