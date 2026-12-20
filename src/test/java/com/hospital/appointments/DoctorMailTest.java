package com.hospital.appointments;

import static org.assertj.core.api.Assertions.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:doctornotices;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "app.seed.demo=true","app.mail.mode=demo","app.ai.enabled=false"})
@ActiveProfiles("demo")
class DoctorMailTest {
    @Autowired DoctorMessages repo;
    @Autowired GoogleRelay relay;
    @Test @Transactional void onlyTheAssignedDoctorReceivesTheBookingAndFailuresRetry() {
        var clock=Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"),ZoneOffset.UTC);
        var sent=new ArrayList<String>();
        var transport=new ReminderTransport(relay,null,clock,"demo","sender@example.org") {
            @Override void sendSmtp(String recipient,String subject,String body,String html) {
                sent.add(recipient);
                assertThat(subject).isEqualTo("Doctor appointment booked");
                assertThat(body).contains("#123");
                if(sent.size()==1) throw new org.springframework.mail.MailSendException("test");
            }
        };
        var sender=new DoctorMail(repo,transport,clock,"demo",true,"127.0.0.1",true);
        var a=new Appointment();
        a.id=123L;
        a.doctor=new Doctor();
        a.doctor.email="assigned@example.org";
        a.doctor.id=7L;
        a.scheduledAt=LocalDateTime.now(clock).plusDays(1);
        sender.enqueue(a,"booked");
        var item=repo.findAll().get(0);
        assertThat(item.doctorId).isEqualTo(7L);
        sender.deliver();
        assertThat(item.status).isEqualTo("RETRY");
        assertThat(item.dueAt).isEqualTo(LocalDateTime.now(clock).plusMinutes(1));
        var later=new DoctorMail(repo,transport,Clock.offset(clock,Duration.ofMinutes(1)),"demo",true,"127.0.0.1",true);
        later.deliver();
        later.deliver();
        assertThat(item.status).isEqualTo("SUBMITTED");
        assertThat(item.recipient).isNull();
        assertThat(sent).containsExactly("assigned@example.org","assigned@example.org");
    }
}
