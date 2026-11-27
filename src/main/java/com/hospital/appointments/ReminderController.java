package com.hospital.appointments;

import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller
public class ReminderController {
    private final ReminderDelivery delivery;
    private final ReminderService reminders;
    private final ReminderTransport mail;

    ReminderController(ReminderDelivery delivery, ReminderService reminders, ReminderTransport mail) {
        this.delivery = delivery;
        this.reminders = reminders;
        this.mail = mail;
    }

    @GetMapping("/api/reminders/demo")
    @ResponseBody
    public ResponseEntity<List<ReminderTransport.DemoMessage>> inbox() {
        if (!List.of("ADMIN", "RECEPTIONIST").contains(StaffAccess.current().role())) {
            throw ApiProblem.forbidden("This role cannot view the demo inbox.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(mail.demoMessages());
    }

    @PostMapping("/api/reminders/run")
    @ResponseBody
    public ReminderService.RunResult runTomorrow() {
        if (!"ADMIN".equals(StaffAccess.current().role())) {
            throw ApiProblem.forbidden("Only an administrator can run the reminder job.");
        }
        return reminders.runTomorrow();
    }

    @GetMapping("/reminders/respond/{token}")
    public String preview(@PathVariable String token, HttpServletResponse response, Model model) {
        replyHeaders(response);
        ReminderDelivery.ReplyAction action = delivery.preview(token);
        if (action == null) {
            return unavailable(response, model);
        }
        boolean confirm = action == ReminderDelivery.ReplyAction.CONFIRM;
        model.addAttribute("title", confirm ? "Confirm appointment" : "Cancel appointment");
        model.addAttribute("message", confirm ? "Confirm that you plan to attend your appointment."
                : "Release this time so it can be offered to another patient.");
        model.addAttribute("button", confirm ? "Confirm appointment" : "Cancel appointment");
        model.addAttribute("token", token);
        return "appointment-reminder-reply";
    }

    @PostMapping("/reminders/respond/{token}")
    public String respond(@PathVariable String token, HttpServletResponse response, Model model) {
        replyHeaders(response);
        ReminderDelivery.ReplyAction action = delivery.respond(token);
        if (action == null) {
            return unavailable(response, model);
        }
        boolean confirm = action == ReminderDelivery.ReplyAction.CONFIRM;
        model.addAttribute("title", confirm ? "Appointment confirmed" : "Appointment cancelled");
        model.addAttribute("message", confirm ? "Thank you for confirming your appointment."
                : "Your appointment has been cancelled.");
        return "appointment-reminder-reply";
    }

    private static String unavailable(HttpServletResponse response, Model model) {
        response.setStatus(HttpServletResponse.SC_GONE);
        model.addAttribute("title", "Link unavailable");
        model.addAttribute("message", "This link has expired or has already been used. Contact the scheduling office for help.");
        return "appointment-reminder-reply";
    }

    private static void replyHeaders(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Robots-Tag", "noindex, nofollow");
    }
}
