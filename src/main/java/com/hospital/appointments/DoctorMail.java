package com.hospital.appointments;

import jakarta.persistence.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Entity
@Table(name="doctor_mail_queue",indexes=@Index(name="ix_doctor_mail_due",columnList="due_at"))
class DoctorMessage {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    Long requestId;
    String clinicianName;
    Long appointmentId;
    Long doctorId;
    String recipient;
    String changeType;
    LocalDateTime visitTime;
    @Column(name="due_at") LocalDateTime dueAt;
    int attempts;
    boolean live;
    String status;
}

interface DoctorMessages extends JpaRepository<DoctorMessage,Long> {
    List<DoctorMessage> findTop20ByDueAtLessThanEqualOrderById(LocalDateTime now);
}

@Service
class DoctorMail {
    private final DoctorMessages messages;
    private final ReminderTransport mail;
    private final Clock clock;
    private final boolean live;
    private final boolean doctorSmtp;
    private static final DateTimeFormatter WHEN=DateTimeFormatter.ofPattern("EEE, d MMM uuuu 'at' h:mm a", Locale.ENGLISH);
    DoctorMail(DoctorMessages messages, ReminderTransport mail, Clock clock,
               @Value("${app.mail.mode}") String mode,
               @Value("${app.doctor.smtp:false}") boolean doctorSmtp,
               @Value("${server.address:}") String bind,
               @Value("${app.seed.demo}") boolean demo) {
        if (doctorSmtp && demo && !"127.0.0.1".equals(bind))
            throw new IllegalStateException("Demo doctor mail requires loopback binding.");
        this.messages=messages;
        this.mail=mail;
        this.clock=clock;
        this.doctorSmtp=doctorSmtp;
        this.live=doctorSmtp || (!demo && ("smtp".equals(mode)||"google".equals(mode)));
    }

    boolean live() { return live; }

    // Called in the booking transaction. A rollback also removes the notification.
    void enqueue(Appointment appointment,String change) {
        Doctor doctor=appointment.doctor;
        if(doctor.email==null || doctor.email.isBlank()) return;
        var item=new DoctorMessage();
        item.appointmentId=appointment.id;
        item.doctorId=doctor.id;
        item.recipient=doctor.email.trim();
        item.changeType=change;
        item.visitTime=appointment.scheduledAt;
        queue(item);
    }

    void request(WaitlistEntry entry) {
        var item=new DoctorMessage();
        item.requestId=entry.id;
        item.doctorId=entry.doctor.id;
        item.changeType="waitlist";
        item.recipient=entry.doctor.email;
        queue(item);
    }

    void confirmation(Appointment visit) {
        var item=new DoctorMessage();
        item.appointmentId=visit.id;
        item.doctorId=visit.doctor.id;
        item.clinicianName=visit.doctor.name;
        item.visitTime=visit.scheduledAt;
        item.changeType="confirmed";
        item.recipient=visit.patient.email;
        queue(item);
    }

    private void queue(DoctorMessage item) {
        if(item.recipient==null || item.recipient.isBlank()) return;
        item.recipient=item.recipient.trim();
        item.live=live && !item.recipient.toLowerCase(Locale.ROOT).matches(".*[.](test|demo|invalid|example)$");
        item.status="QUEUED";
        item.dueAt=LocalDateTime.now(clock);
        messages.save(item);
    }

    @Scheduled(fixedDelayString="${app.doctor.poll-ms:5000}")
    public synchronized void deliver() {
        for(var item:messages.findTop20ByDueAtLessThanEqualOrderById(LocalDateTime.now(clock))) {
            if(item.live && !live) continue;
            String subject, body;
            if ("waitlist".equals(item.changeType)) {
                subject="New waitlist request";
                body="Request #"+item.requestId+" was added to your waitlist. Sign in to Aarogya Sadan and open Waitlist requests to assign a time.";
            } else if ("confirmed".equals(item.changeType)) {
                subject="Appointment confirmed";
                body="Your appointment #"+item.appointmentId+" with "+item.clinicianName+" is confirmed for "
                    +item.visitTime.format(WHEN)+" ("+clock.getZone()+"). Sign in to Aarogya Sadan to review your upcoming appointments.";
            } else {
            subject="Doctor appointment "+item.changeType;
            body="Appointment #"+item.appointmentId+" was "+item.changeType+".\nTime: "
                +item.visitTime.format(WHEN)+" ("+clock.getZone()+").\n\nOpen My schedule in the hospital portal for details.";
            }
            try {
                if(!item.live) mail.previewDoctor(item.recipient,subject,body);
                else if(doctorSmtp) mail.sendSmtp(item.recipient,subject,body,null);
                else mail.send(item.recipient,subject,body,null,null,null);
                item.status=item.live?"SUBMITTED":"PREVIEW";
                item.dueAt=null;
                item.recipient=null;
            } catch (RuntimeException failure) {
                item.attempts++;
                item.status=item.attempts>=4?"FAILED":"RETRY";
                item.dueAt=item.attempts>=4?null:LocalDateTime.now(clock).plusMinutes(1L << (item.attempts-1));
                org.slf4j.LoggerFactory.getLogger(DoctorMail.class).warn("Doctor notice {} attempt {} failed",item.id,item.attempts);
            }
            messages.save(item);
        }
    }
}
