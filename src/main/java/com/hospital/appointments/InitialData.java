package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Order(0)
class InitialData implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(InitialData.class);
    static final String DEMO_ADMIN = "admin@hospital.demo";
    static final String DEMO_PASSWORD = "DemoPass123!";
    static final String DEMO_PATIENT_EMAIL = "patient1@example.test";
    private static final int DEMO_PATIENT_COUNT = 32;
    private static final String[] PATIENT_FIRST_NAMES = {"Aarav", "Isha", "Meera", "Ravi", "Nisha", "Kabir", "Sana", "Diya",
            "Zoya", "Aditi", "Priya", "Kiran", "Ira", "Maya", "Arjun", "Dev"};
    private static final String[] PATIENT_LAST_NAMES = {"Kapoor", "Menon", "Patel", "Verma"};
    private static final Map<String, String> DEMO_DOCTOR_NAMES = Map.of(
            "doctor@hospital.demo", "Dr. Ananya Rao",
            "rohan@hospital.demo", "Dr. Rohan Mehta",
            "mira@hospital.demo", "Dr. Mira Shah",
            "neha@hospital.demo", "Dr. Neha Iyer",
            "vikram@hospital.demo", "Dr. Vikram Nair");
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
    private final Validator validator;
    private final boolean demo;
    private final int reserveEvery;
    private final String adminEmail;
    private final String adminPassword;

    InitialData(EntityManager db, TransactionTemplate transactions, StaffAccounts users, PasswordEncoder passwords,
                RiskService risk, Clock clock, Validator validator, Environment environment,
                @Value("${app.seed.demo}") boolean demo,
                @Value("${app.scheduling.emergency-reserve-every:4}") int reserveEvery,
                @Value("${app.bootstrap.email}") String adminEmail, @Value("${app.bootstrap.password}") String adminPassword) {
        if (demo && environment.matchesProfiles("private")) {
            throw new IllegalStateException("The private profile requires APP_SEED_DEMO=false.");
        }
        this.db = db;
        this.transactions = transactions;
        this.users = users;
        this.passwords = passwords;
        this.risk = risk;
        this.clock = clock;
        this.validator = validator;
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
                seedDemoProfileAccounts();
                seedMajorDepartments();
            } else if (users.existsByEmail(DEMO_ADMIN)) {
                throw new IllegalStateException("Use a separate database for private accounts, without demo users.");
            } else if (users.count() == 0) {
                if (adminEmail.isBlank() || adminPassword.isBlank()) {
                    throw new IllegalStateException("Set APP_BOOTSTRAP_EMAIL and APP_BOOTSTRAP_PASSWORD for the first admin.");
                }
                if (!validator.validateValue(AuthController.Credentials.class, "email", adminEmail.trim()).isEmpty()
                        || DEMO_ADMIN.equalsIgnoreCase(adminEmail.trim())) {
                    throw new IllegalStateException("Set APP_BOOTSTRAP_EMAIL to your administrator's email.");
                }
                validatePersonalPassword(adminPassword);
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

    static void validatePersonalPassword(String password) {
        validatePassword(password);
        if (DEMO_PASSWORD.equals(password)) {
            throw ApiProblem.bad("Choose a personal password different from the demo password.");
        }
    }

    static StaffAccount saveAccount(StaffAccounts users, PasswordEncoder passwords, String email, String name,
                                    String password, String role, Long doctorId) {
        return saveAccount(users, passwords, email, name, password, role, doctorId, null);
    }

    static StaffAccount saveAccount(StaffAccounts users, PasswordEncoder passwords, String email, String name,
                                    String password, String role, Long doctorId, Long patientId) {
        StaffAccount user = new StaffAccount();
        user.email = email.trim().toLowerCase(Locale.ROOT);
        user.name = name.trim();
        user.passwordHash = passwords.encode(password);
        user.role = role;
        user.doctorId = doctorId;
        user.patientId = patientId;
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

        for (int index=0; index<doctors.length; index++) {
            Doctor d=doctors[index];
            d.qualifications = index==1 ? "MBBS, DM Cardiology" : "MBBS, MD ("+d.specialty+")";
            d.languages = index%2==0 ? "Hindi, English" : "English, Hindi, Marathi";
            d.room = "OPD "+(101+index);
            d.introduction = "Outpatient consultations and follow-up visits in "+d.specialty+".";
        }
        var patients = new ArrayList<Patient>();
        for (int i = 0; i < DEMO_PATIENT_COUNT; i++) {
            Patient patient = new Patient();
            patient.name = demoPatientName(i);
            patient.email = demoPatientEmail(i);
            patient.phone = "+91 00000 " + String.format(Locale.ROOT, "%05d", i + 1);
            patient.birthDate = today.minusYears(17 + (i * 7) % 66).minusMonths(i % 12);
            db.persist(patient);
            patients.add(patient);
        }

        saveAccount(users, passwords, DEMO_ADMIN, "Asha Sen", DEMO_PASSWORD, "ADMIN", null);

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

    private void seedDemoProfileAccounts() {
        Map<String, String> expectedPatients = IntStream.range(0, DEMO_PATIENT_COUNT).boxed()
                .collect(Collectors.toMap(InitialData::demoPatientEmail, InitialData::demoPatientName));

        var patients = db.createQuery("""
                select patient from Patient patient where patient.active = true and patient.email in :emails
                order by patient.id
                """, Patient.class)
                .setParameter("emails", expectedPatients.keySet()).getResultList();
        for (Patient patient : patients) {
            if (patient.name.equals(expectedPatients.get(patient.email))
                    && !users.existsByEmail(patient.email) && !users.existsByPatientId(patient.id)) {
                saveAccount(users, passwords, patient.email, patient.name, DEMO_PASSWORD, "PATIENT", null, patient.id);
            }
        }

        var doctors = db.createQuery("""
                select doctor from Doctor doctor where doctor.active = true and doctor.email in :emails
                """, Doctor.class)
                .setParameter("emails", DEMO_DOCTOR_NAMES.keySet()).getResultList();
        for (Doctor doctor : doctors) {
            if (doctor.name.equals(DEMO_DOCTOR_NAMES.get(doctor.email))
                    && !users.existsByEmail(doctor.email) && !users.existsByDoctorId(doctor.id)) {
                saveAccount(users, passwords, doctor.email, doctor.name, DEMO_PASSWORD, "DOCTOR", doctor.id);
            }
        }
    }

    private static String demoPatientEmail(int index) {
        return "patient" + (index + 1) + "@example.test";
    }

    private static String demoPatientName(int index) {
        return PATIENT_FIRST_NAMES[index % PATIENT_FIRST_NAMES.length] + " "
                + PATIENT_LAST_NAMES[(index + index / PATIENT_FIRST_NAMES.length) % PATIENT_LAST_NAMES.length];
    }

    private void seedHistory(LocalDate today, Doctor[] doctors, List<Patient> patients) {
        boolean exampleRecord = false;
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
            if (!exampleRecord && patientIndex==0 && !noShow) {
                var sample = new VisitRecord();
                sample.visit=appointment;
                sample.published=slot.endsAt;
                sample.summary="Sample follow-up consultation. The clinician reviewed the previous visit.";
                sample.prescription="Demo only. No medication prescribed.";
                sample.results="Example report reviewed during the visit.";
                sample.followUp=today.plusDays(2);
                db.persist(sample);
                exampleRecord=true;
            }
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

    private void seedMajorDepartments() {
        for (String name : List.of("Emergency Department (ER / Casualty)", "Outpatient Department (OPD)",
                "Inpatient Wards & Critical Care (ICU)", "Operation Theatre (OT) & Anesthesiology",
                "Internal Medicine & General Surgery", "Neurology & Neurosurgery")) {
            boolean exists = !db.createQuery("select d.id from Department d where lower(d.name) = :name", Long.class)
                    .setParameter("name", name.toLowerCase(Locale.ROOT)).getResultList().isEmpty();
            if (!exists) department(name);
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
