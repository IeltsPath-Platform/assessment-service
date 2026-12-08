package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * The essay inside a saved Writing response. The browser saves {@code {"answer": "<draft>"}}, where the draft is
 * {@code {"parts": [introduction, ..., conclusion]}} (an older draft is plain text); handing in joins the non-empty parts
 * with a blank line, and so does this.
 */
final class DraftEssay {
    private DraftEssay() {}

    /** The essay as written, or an empty string when nothing readable was saved. */
    static String text(ObjectMapper json, String payload) {
        if (payload == null) return "";
        try {
            JsonNode answer = json.readTree(payload).path("answer");
            if (!answer.isTextual()) return "";
            String draft = answer.asText();
            JsonNode parts = readParts(json, draft);
            if (parts == null) return draft.trim();
            List<String> written = new ArrayList<>();
            parts.forEach(part -> {
                String value = part.asText("").trim();
                if (!value.isEmpty()) written.add(value);
            });
            return String.join("\n\n", written);
        } catch (Exception unreadable) {
            return "";
        }
    }

    private static JsonNode readParts(ObjectMapper json, String draft) {
        try {
            JsonNode parts = json.readTree(draft).path("parts");
            return parts.isArray() ? parts : null;
        } catch (Exception plainText) {
            return null;
        }
    }
}
