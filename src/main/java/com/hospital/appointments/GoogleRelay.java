package com.hospital.appointments;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailSendException;
import org.springframework.stereotype.Component;

@Component
class GoogleRelay {
    private final URI endpoint;
    private final String key;
    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();

    GoogleRelay(ObjectMapper json, @Value("${app.mail.mode}") String mode,
                @Value("${GOOGLE_SCRIPT_URL:}") String url,
                @Value("${GOOGLE_RELAY_KEY:}") String key,
                @Value("${app.seed.demo}") boolean demo) {
        this.json = json;
        if ("google".equals(mode)) {
            if (demo || !url.matches("https://script[.]google[.]com/macros/s/[A-Za-z0-9_-]+/exec")
                    || !key.matches("[A-Za-z0-9_-]{48,128}"))
                throw new IllegalStateException("Private Google mail requires a deployment URL and a strong relay key.");
            endpoint = URI.create(url);
        } else endpoint = null;
        this.key = key;
    }

    boolean enabled() { return endpoint != null; }

    boolean authorized(String supplied) {
        return enabled() && supplied != null && MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }

    void send(String to, String subject, String text, String html) {
        try {
            var body = json.writeValueAsString(Map.of("key",key, "to",to, "subject",subject,
                    "text",text,"html",html == null ? "" : html));
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(30))
                    .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var response = client.send(request,HttpResponse.BodyHandlers.ofString());
            // Apps Script ContentService redirects the result. Never forward the POST or key.
            if (response.statusCode()==302 || response.statusCode()==303) {
                URI result = URI.create(response.headers().firstValue("location").orElseThrow());
                if (!"https".equals(result.getScheme()) || !"script.googleusercontent.com".equals(result.getHost()))
                    throw new IllegalStateException();
                response = client.send(HttpRequest.newBuilder(result).timeout(Duration.ofSeconds(15))
                        .GET().build(),HttpResponse.BodyHandlers.ofString());
            }
            if (response.statusCode()==200 && "sent".equals(response.body().trim())) return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // Provider exceptions may include private message content.
        }
        throw new MailSendException("Google mail relay failed.");
    }
}
