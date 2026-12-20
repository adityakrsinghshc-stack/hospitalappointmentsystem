package com.hospital.appointments;

import jakarta.persistence.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

@Entity
@Table(name="visit_records")
class VisitRecord {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @ManyToOne(optional=false) Appointment visit;
    LocalDateTime published;
    @Column(length=2000) String summary;
    @Column(length=3000) String prescription;
    @Column(length=2000) String results;
    LocalDate followUp;
}

@RestController
@RequestMapping("/api/profile/care")
@PreAuthorize("hasRole('PATIENT')")
@Transactional(isolation=Isolation.READ_COMMITTED)
class CareController {
    private final EntityManager db;
    private final SchedulingService scheduler;
    CareController(EntityManager db, SchedulingService scheduler) {
        this.db=db;
        this.scheduler=scheduler;
    }

    private long patient() {
        var actor=StaffAccess.current();
        var p=actor.patientId()==null ? null : db.find(Patient.class,actor.patientId());
        if (!"PATIENT".equals(actor.role()) || p==null || !p.active)
            throw ApiProblem.forbidden("An active patient account is required.");
        return p.id;
    }

    record DoctorCard(long id,String name,String department,String specialty,boolean obstetric,
                      String qualifications,String languages,String room,String introduction) {}
    record Bio(@Size(max=160) String qualifications,@Size(max=120) String languages,
               @Size(max=80) String room,@Size(max=600) String introduction) {}

    private static DoctorCard card(Doctor d) {
        return new DoctorCard(d.id,d.name,d.department.name,d.specialty,d.obstetric,
                d.qualifications,d.languages,d.room,d.introduction);
    }

    @GetMapping("/doctors")
    List<DoctorCard> doctors() {
        patient();
        return db.createQuery("from Doctor d join fetch d.department where d.active and d.department.active order by d.name",Doctor.class)
                .getResultList().stream().map(CareController::card).toList();
    }

    private Doctor clinician() {
        Long id=StaffAccess.current().doctorId();
        Doctor d=id==null ? null : db.find(Doctor.class,id);
        if (d==null || !d.active) throw ApiProblem.forbidden("Active doctor required.");
        return d;
    }

    @GetMapping("/bio") @PreAuthorize("hasRole('DOCTOR')")
    DoctorCard bio() { return card(clinician()); }

    @PostMapping("/bio") @PreAuthorize("hasRole('DOCTOR')")
    DoctorCard bio(@Valid @RequestBody Bio input) {
        Doctor d=clinician();
        d.qualifications=input.qualifications();
        d.languages=input.languages();
        d.room=input.room();
        d.introduction=input.introduction();
        return card(d);
    }

    record Opening(long id,LocalDateTime start,LocalDateTime end) {}
    @GetMapping("/openings")
    List<Opening> openings(@RequestParam long doctorId,@RequestParam LocalDate date) {
        patient();
        return scheduler.slots(doctorId,date).stream()
                .filter(s->s.active() && s.available() && !s.reserved())
                .map(s->new Opening(s.id(),s.startsAt(),s.endsAt())).toList();
    }

    record Request(@Positive long slotId,@Positive Long visitId) {}
    @PostMapping("/book")
    Map<String,Long> book(@Valid @RequestBody Request request) {
        long owner=patient();
        if (request.visitId()==null) return Map.of("id",scheduler.book(owner,request.slotId()).id());
        var v=scheduler.lockAppointment(request.visitId());
        if (v.patient.id!=owner) throw ApiProblem.missing("Visit not found.");
        return Map.of("id",scheduler.reschedule(v.id,request.slotId()).id());
    }

    record Pending(long id,String patient,LocalDateTime requested,Long slotId,LocalDateTime time) {}
    @GetMapping("/doctor-queue") @PreAuthorize("hasRole('DOCTOR')")
    List<Pending> pending() {
        return db.createQuery("from WaitlistEntry w left join w.slot s where w.doctor.id=:id and w.patient.active "
                +"and (w.status=:waiting or (w.status=:offered and s.startsAt>:now)) order by w.createdAt,w.id",WaitlistEntry.class)
                .setParameter("id",clinician().id).setParameter("waiting",WaitlistStatus.WAITING)
                .setParameter("offered",WaitlistStatus.OFFERED).setParameter("now",scheduler.now()).getResultList().stream()
                .map(w->new Pending(w.id,w.patient.name,w.createdAt,w.slot==null?null:w.slot.id,w.slot==null?null:w.slot.startsAt)).toList();
    }

    @GetMapping("/doctor-openings") @PreAuthorize("hasRole('DOCTOR')")
    List<Opening> available(@RequestParam LocalDate date) {
        return scheduler.slots(clinician().id,date).stream().filter(s->s.active() && s.available() && !s.reserved())
                .map(s->new Opening(s.id(),s.startsAt(),s.endsAt())).toList();
    }

    record Choices(List<Opening> openings,LocalDateTime start,LocalDateTime end) {}

    @GetMapping("/doctor-queue/{id}/choices") @PreAuthorize("hasRole('DOCTOR')")
    Choices choices(@PathVariable long id,@RequestParam LocalDate date) {
        Long doctor=clinician().id;
        var entry=db.createQuery("from WaitlistEntry w where w.id=:id and w.doctor.id=:doctor and w.status=:waiting",WaitlistEntry.class)
                .setParameter("id",id).setParameter("doctor",doctor).setParameter("waiting",WaitlistStatus.WAITING)
                .getResultStream().findFirst().orElseThrow(()->ApiProblem.missing("Refresh your waitlist to see current requests."));
        var from=date.atStartOfDay();
        var until=from.plusDays(1);
        var openings=available(date);
        var busy=db.createQuery("select a.slot from Appointment a where a.patient.id=:patient and a.status=:booked "
                +"and a.slot.startsAt<:until and a.slot.endsAt>:from",Slot.class)
                .setParameter("patient",entry.patient.id).setParameter("booked",AppointmentStatus.BOOKED)
                .setParameter("from",from).setParameter("until",openings.stream().map(Opening::end)
                        .max(LocalDateTime::compareTo).filter(t->t.isAfter(until)).orElse(until)).getResultList();
        var mutual=openings.stream().filter(o->free(busy,o.start(),o.end())).toList();
        var schedule=db.createQuery("from Slot s where s.active and s.doctor.id=:doctor and s.startsAt<:until and s.endsAt>:from",Slot.class)
                .setParameter("doctor",doctor).setParameter("from",from).setParameter("until",until).getResultList();
        var now=scheduler.now();
        for(var start=date.atTime(9,0);start.isBefore(date.atTime(18,0));start=start.plusMinutes(30)) {
            var end=start.plusMinutes(30);
            if(start.isAfter(now) && free(busy,start,end) && free(schedule,start,end))
                return new Choices(mutual,start,end);
        }
        return new Choices(mutual,null,null);
    }

    private static boolean free(List<Slot> slots,LocalDateTime start,LocalDateTime end) {
        return slots.stream().noneMatch(s->s.startsAt.isBefore(end) && s.endsAt.isAfter(start));
    }

    record Approval(@Positive Long slotId,LocalDateTime start,LocalDateTime end) {}
    @PostMapping("/doctor-queue/{id}/confirm") @PreAuthorize("hasRole('DOCTOR')")
    Map<String,Long> approve(@PathVariable long id,@Valid @RequestBody Approval input) {
        clinician();
        return Map.of("id",scheduler.approveRequest(id,input.slotId(),input.start(),input.end()));
    }

    record QueueItem(long id,String doctor,String status,LocalDateTime time) {}
    @GetMapping("/queue")
    List<QueueItem> queue() {
        return db.createQuery("from WaitlistEntry w where w.patient.id=:id order by w.createdAt desc",WaitlistEntry.class)
                .setParameter("id",patient()).getResultList().stream()
                .filter(w->w.status==WaitlistStatus.WAITING || (w.status==WaitlistStatus.OFFERED && w.slot.startsAt.isAfter(scheduler.now())))
                .map(w->new QueueItem(w.id,w.doctor.name,w.status.name(),w.slot==null?null:w.slot.startsAt)).toList();
    }

    @PostMapping("/queue/{id}/{choice}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void queue(@PathVariable long id,@PathVariable String choice) {
        long owner=patient();
        if ("join".equals(choice)) { scheduler.joinWaitlist(owner,id); return; }
        var w=db.find(WaitlistEntry.class,id);
        if (w==null || w.patient.id!=owner) throw ApiProblem.missing("Entry not found.");
        switch(choice) {
            case "accept" -> scheduler.acceptOffer(id);
            case "leave" -> scheduler.declineOffer(id);
            default -> throw ApiProblem.bad("Choose accept or leave.");
        }
    }

    record Notes(@NotBlank @Size(max=2000) String summary,@Size(max=3000) String prescription,
                 @Size(max=2000) String results,LocalDate followUp) {}
    record RecordView(long id,long visitId,String doctor,String department,LocalDateTime visitTime,
                      LocalDateTime published,Notes notes) {}
    private RecordView view(VisitRecord r) {
        var a=r.visit;
        return new RecordView(r.id,a.id,a.doctor.name,a.doctor.department.name,a.scheduledAt,r.published,
                new Notes(r.summary,r.prescription,r.results,r.followUp));
    }

    @GetMapping("/records")
    List<RecordView> records() {
        return db.createQuery("from VisitRecord r where r.visit.patient.id=:id order by r.id desc",VisitRecord.class)
                .setParameter("id",patient()).getResultList().stream().map(this::view).toList();
    }

    private Appointment assigned(long id) {
        var visit=scheduler.lockAppointment(id);
        if (!visit.doctor.id.equals(clinician().id)) throw ApiProblem.missing("Visit not found.");
        if (visit.status!=AppointmentStatus.SHOWED || visit.scheduledAt.isAfter(scheduler.now()))
            throw ApiProblem.conflict("Record attendance after the appointment starts first.");
        return visit;
    }

    @GetMapping("/records/{id}") @PreAuthorize("hasRole('DOCTOR')")
    List<RecordView> history(@PathVariable long id) {
        assigned(id);
        return db.createQuery("from VisitRecord r where r.visit.id=:id order by r.id desc",VisitRecord.class)
                .setParameter("id",id).getResultList().stream().map(this::view).toList();
    }

    @PostMapping("/records/{id}") @PreAuthorize("hasRole('DOCTOR')")
    RecordView publish(@PathVariable long id,@Valid @RequestBody Notes notes) {
        var r=new VisitRecord();
        r.visit=assigned(id);
        r.published=scheduler.now();
        if (notes.followUp()!=null && notes.followUp().isBefore(r.published.toLocalDate()))
            throw ApiProblem.bad("Select today or a future follow-up date.");
        r.summary=notes.summary();
        r.results=notes.results();
        r.prescription=notes.prescription();
        r.followUp=notes.followUp();
        db.persist(r);
        return view(r);
    }
}
