package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DraftEssayTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void joinsTheWrittenParagraphsWithABlankLine() {
        String payload = "{\"answer\":\"{\\\"parts\\\":[\\\" Intro \\\",\\\"\\\",\\\"Body\\\",\\\"End\\\"]}\"}";
        assertThat(DraftEssay.text(json, payload)).isEqualTo("Intro\n\nBody\n\nEnd");
    }

    @Test
    void anOlderPlainTextDraftIsTheEssayItself() {
        assertThat(DraftEssay.text(json, "{\"answer\":\"  My town is small.  \"}")).isEqualTo("My town is small.");
    }

    @Test
    void anythingUnreadableOrEmptyIsNoEssay() {
        assertThat(DraftEssay.text(json, null)).isEmpty();
        assertThat(DraftEssay.text(json, "not json")).isEmpty();
        assertThat(DraftEssay.text(json, "{\"answer\":42}")).isEmpty();
        assertThat(DraftEssay.text(json, "{\"answer\":\"{\\\"parts\\\":[\\\"\\\",\\\" \\\"]}\"}")).isEmpty();
    }
}
