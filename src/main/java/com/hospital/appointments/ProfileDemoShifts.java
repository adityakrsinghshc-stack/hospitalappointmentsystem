package com.hospital.appointments;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Order(1)
class ProfileDemoShifts implements ApplicationRunner {
    private static final List<String> DEMO_STAFF_EMAILS = List.of(
            InitialData.DEMO_ADMIN, "reception@hospital.demo", "aditya@hospital.demo", "doctor@hospital.demo",
            "rohan@hospital.demo", "mira@hospital.demo", "neha@hospital.demo", "vikram@hospital.demo");

    private final EntityManager db;
    private final Clock clock;
    private final boolean demo;

    ProfileDemoShifts(EntityManager db, Clock clock, @Value("${app.seed.demo}") boolean demo) {
        this.db = db;
        this.clock = clock;
        this.demo = demo;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!demo) {
            return;
        }
        var accounts = db.createQuery("""
                from StaffAccount s
                where s.enabled and s.role in :roles and s.email in :emails
                    and (s.role <> 'DOCTOR' or exists (select d.id from Doctor d where d.id = s.doctorId and d.active))
                order by s.id
                """, StaffAccount.class)
                .setParameter("roles", ProfileService.STAFF_ROLES)
                .setParameter("emails", DEMO_STAFF_EMAILS)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
        var assigned = new HashSet<>(db.createQuery("""
                select distinct s.account.id from StaffShift s where s.account.email in :emails
                """, Long.class).setParameter("emails", DEMO_STAFF_EMAILS).getResultList());
        LocalDate today = LocalDate.now(clock);
        for (StaffAccount account : accounts) {
            if (assigned.contains(account.id)) {
                continue;
            }
            int hour = "aditya@hospital.demo".equals(account.email) ? 12 : 9;
            for (int day = 0; day < 7; day++) {
                var start = today.plusDays(day).atTime(hour, 0);
                db.persist(new StaffShift(account, start, start.plusHours(8)));
            }
        }
    }
}
