package com.hospital.appointments;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@ConditionalOnProperty(name="app.sms.enabled", havingValue="true")
class SmsReminder {
    record Notice(String phone, String when) {}
    private final Environment env;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    SmsReminder(Environment env) { this.env = env; }

    static boolean eligible(String number, String consent) {
        return number != null && number.matches("[+][1-9][0-9]{7,14}")
            && Arrays.stream(consent.split(",")).map(String::trim).anyMatch(number::equals);
    }

    @TransactionalEventListener
    public void deliver(Notice notice) {
        if (env.matchesProfiles("demo") || !eligible(notice.phone(), env.getProperty("SMS_CONSENTED_NUMBERS",""))) return;
        try {
            String sid = env.getRequiredProperty("TWILIO_ACCOUNT_SID");
            if (!sid.matches("AC[0-9a-fA-F]{32}")) throw new IllegalArgumentException();
            String auth = sid + ":" + env.getRequiredProperty("TWILIO_AUTH_TOKEN");
            String body = "To=" + encode(notice.phone()) + "&From=" + encode(env.getRequiredProperty("TWILIO_FROM"))
                + "&Body=" + encode("Reminder: your appointment is " + notice.when() + ". Check your email to confirm or cancel.");
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.twilio.com/2010-04-01/Accounts/"+sid+"/Messages.json"))
                .timeout(Duration.ofSeconds(8))
                .header("Authorization","Basic " + Base64.getEncoder().encodeToString(auth.getBytes(StandardCharsets.UTF_8)))
                .header("Content-Type","application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status / 100 != 2) throw new IllegalStateException();
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            org.slf4j.LoggerFactory.getLogger(SmsReminder.class).warn("SMS submission failed. Check Twilio settings and delivery logs.");
        }
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
}
