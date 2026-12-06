package com.ieltspath.assessment.domain.repository;

import com.ieltspath.assessment.domain.entity.OutboxEvent;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository {
    OutboxEvent save(OutboxEvent event);
}
