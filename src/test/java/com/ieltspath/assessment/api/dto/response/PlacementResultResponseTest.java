package com.ieltspath.assessment.api.dto.response;

import com.ieltspath.assessment.application.result.PlacementResult;
import com.ieltspath.assessment.domain.vo.PlacementPool;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PlacementResultResponseTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @org.junit.jupiter.params.provider.ValueSource(strings = {"AI", "EXAMINER"})
    void serializesTheSourceOfEachEssayWithoutDroppingNull(String source) {
        var essay = new PlacementResult.Essay("TASK_1", source == null ? null : 6.0, true, null, source);
        var result = new PlacementResult(UUID.randomUUID(), null, null, List.of(), List.of(
                new PlacementResult.Section(com.ieltspath.assessment.domain.vo.Skill.WRITING, "Writing", List.of(), List.of(essay))));
        var tree = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(PlacementResultResponse.from(result));
        var serialized = tree.path("sections").get(0).path("essays").get(0);
        assertThat(serialized.has("gradedBy")).isTrue();
        assertThat(serialized.path("gradedBy").asText(null)).isEqualTo(source);
        assertThat(serialized.path("task").asText()).isEqualTo("TASK_1");
    }

    @Test
    void mapsPoolCeilingPartialAndLegacyDefaults() {
        UUID attempt = UUID.randomUUID();
        var capped = PlacementResultResponse.from(new PlacementResult(attempt, 3.0, Instant.now(), List.of(), List.of(),
                PlacementPool.BAND_0_3, 3.0, true, false));
        assertThat(capped.pool()).isEqualTo(PlacementPool.BAND_0_3);
        assertThat(capped.ceiling()).isEqualTo(3.0);
        assertThat(capped.reachedCeiling()).isTrue();
        assertThat(capped.partial()).isFalse();

        var legacy = PlacementResultResponse.from(new PlacementResult(attempt, 6.0, Instant.now(), List.of()));
        assertThat(legacy.pool()).isNull();
        assertThat(legacy.ceiling()).isNull();
        assertThat(legacy.reachedCeiling()).isFalse();
        assertThat(legacy.partial()).isFalse();
    }
}
