package com.hospital.appointments;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class AiLanguageService {
    private static final Logger log = LoggerFactory.getLogger(AiLanguageService.class);
    private static final String REMINDER = "This is a friendly reminder about your upcoming appointment. "
            + "Please use the links below to confirm or cancel.";

    private final ObjectProvider<ChatModel> models;
    private final boolean enabled;

    AiLanguageService(ObjectProvider<ChatModel> models, @Value("${app.ai.enabled:false}") boolean enabled) {
        this.models = models;
        this.enabled = enabled;
    }

    Explanation explain(int score, String details) {
        String fallback = "This appointment is in the " + RiskService.riskBand(score)
                + " no-show risk group. " + details;
        return write("""
                Write two plain-English sentences for scheduling staff. Explain this administrative attendance
                estimate. Use only the supplied ordinal category and score contributions. Do not suggest a
                diagnosis, infer personal details, assign blame or offer medical advice.
                """, RiskService.anonymousSummary(score, details), fallback);
    }

    String reminderCopy() {
        return write("""
                Write a brief, friendly appointment reminder for a hospital scheduling office. Ask the reader
                to confirm or cancel using the links provided below. Use one or two plain text sentences.
                Do not include links, phone numbers, dates, names, claims or medical details.
                """, "Write a generic appointment reminder.", REMINDER).text();
    }

    private Explanation write(String instructions, String input, String fallback) {
        if (enabled) {
            try {
                ChatModel model = models.getIfUnique();
                if (model != null) {
                    String generated = ChatClient.create(model).prompt()
                            .system(instructions).user(input).call().content();
                    if (generated != null && !generated.isBlank() && generated.length() <= 600) {
                        return new Explanation(generated.strip(), "SPRING_AI");
                    }
                }
            } catch (RuntimeException error) {
                log.warn("Spring AI copy was unavailable. Reason: {}", error.getClass().getSimpleName());
            }
        }
        return new Explanation(fallback, "TEMPLATE");
    }

    public record Explanation(String text, String source) {}
}
