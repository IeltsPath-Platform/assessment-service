package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.GradingPoolNoticeStore;
import com.ieltspath.assessment.domain.entity.OutboxEvent;
import com.ieltspath.assessment.domain.repository.OutboxEventRepository;
import com.ieltspath.events.assessment.GradingPoolWaitingV1;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class AnnounceGradingPoolUseCase {
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private final GradingPoolNoticeStore store;
    private final OutboxEventRepository outbox;
    private final ObjectMapper json;

    public AnnounceGradingPoolUseCase(GradingPoolNoticeStore store, OutboxEventRepository outbox, ObjectMapper json) {
        this.store = store;
        this.outbox = outbox;
        this.json = json;
    }

    @Transactional
    public int execute(Instant now) {
        Instant hour = now.truncatedTo(ChronoUnit.HOURS);
        // Check before marking: arrivals after this hour's digest must wait for the next one.
        if (!store.tryLock() || store.announcedSince(hour)) return 0;
        var counts = store.markAndCount(now, now.minus(Duration.ofHours(48)));
        if (counts.waiting() == 0 || (counts.fresh() == 0 && counts.overdue() == 0)) return 0;
        String period = counts.fresh() > 0 ? "hour:" + hour : "day:" + LocalDate.ofInstant(now, VIETNAM);
        UUID eventId = UUID.nameUUIDFromBytes(("grading-pool:" + period).getBytes(StandardCharsets.UTF_8));
        // The shared outbox retains published rows for at least two days, longer than either deduplication window.
        if (store.announced(eventId)) return 0;
        var event = new GradingPoolWaitingV1(eventId, GradingPoolWaitingV1.EVENT_TYPE, now, period,
                counts.waiting(), counts.fresh(), counts.overdue());
        try {
            outbox.save(OutboxEvent.pending(eventId, "GradingPool", period, GradingPoolWaitingV1.EVENT_TYPE,
                    json.writeValueAsString(event), now));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot serialize grading pool digest", failure);
        }
        return 1;
    }
}
