package com.ieltspath.assessment.domain.service;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Grades objective CHOICE and FILL answers by answer-spec v1; any other spec is ungradable, not wrong. */
public final class AnswerSpecGrader {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    /** What phone keyboards type for an apostrophe. */
    private static final Pattern APOSTROPHES = Pattern.compile("[\\u2018\\u2019\\u02BC\\u2032\\u00B4\\u0060]");
    private static final Grade UNGRADABLE = new Grade(false, false, null);

    public Grade grade(Map<String, Object> spec, Object response) {
        String answer = extractAnswer(response);
        if (spec == null) {
            return UNGRADABLE;
        }

        Object type = spec.containsKey("type") ? spec.get("type") : "CHOICE";
        if ("CHOICE".equals(type)) {
            if (!(spec.get("correct") instanceof String correct) || correct.isBlank()) {
                return UNGRADABLE;
            }
            return new Grade(true, answer != null && !answer.isBlank() && correct.equals(answer), correct);
        }
        if ("FILL".equals(type)) {
            if (!(spec.get("accepted") instanceof List<?> accepted) || accepted.isEmpty()) {
                return UNGRADABLE;
            }
            for (Object value : accepted) {
                if (!(value instanceof String text) || normalize(text).isEmpty()) {
                    return UNGRADABLE;
                }
            }
            String normalizedAnswer = answer == null ? "" : normalize(answer);
            boolean correct = !normalizedAnswer.isEmpty()
                    && accepted.stream().anyMatch(value -> normalize((String) value).equals(normalizedAnswer));
            return new Grade(true, correct, (String) accepted.getFirst());
        }
        return UNGRADABLE;
    }

    private static String extractAnswer(Object response) {
        Object answer = response instanceof Map<?, ?> payload ? payload.get("answer") : response;
        if (answer == null || answer instanceof String) {
            return (String) answer;
        }
        throw new IllegalArgumentException("Câu trả lời phải là chuỗi ký tự hoặc để trống.");
    }

    private static String normalize(String value) {
        String typed = Normalizer.normalize(APOSTROPHES.matcher(value).replaceAll("'"), Normalizer.Form.NFC);
        return WHITESPACE.matcher(typed).replaceAll(" ").trim().toLowerCase(Locale.ROOT);
    }

    public record Grade(boolean gradable, boolean correct, String correctAnswer) {
    }
}
