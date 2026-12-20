package com.hospital.appointments;

import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.web.bind.annotation.*;

@RestController
class ReminderTrigger {
    private final GoogleRelay relay;
    private final ReminderService reminders;
    private final AtomicBoolean busy = new AtomicBoolean();
    ReminderTrigger(GoogleRelay relay, ReminderService reminders) {
        this.relay = relay;
        this.reminders = reminders;
    }

    @PostMapping("/api/jobs/due")
    ReminderService.RunResult run(@RequestHeader(value="X-Portal-Key",required=false) String key) {
        if (!relay.authorized(key)) throw ApiProblem.forbidden("Scheduler authorization required.");
        if (!busy.compareAndSet(false,true)) throw ApiProblem.conflict("Already running.");
        try { return reminders.runDue(); }
        finally { busy.set(false); }
    }
}
