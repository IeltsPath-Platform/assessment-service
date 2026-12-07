package com.ieltspath.assessment.application.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** {@code serverNow} is the server clock when the structure was read, so a client can show a countdown that follows it. */
public record AttemptStructureResult(List<Section> sections, Instant serverNow) {
    public AttemptStructureResult(List<Section> sections) {
        this(sections, Instant.now());
    }

    /** {@code deadlineAt} is when the section locks, set only for a mock exam whose skill has opened. */
    public record Section(UUID id, UUID contentSectionId, int sortOrder, Integer partNo, String snapshot, List<Item> items,
                          Instant startedAt, Instant completedAt, Instant deadlineAt) {
        public Section(UUID id, UUID contentSectionId, int sortOrder, Integer partNo, String snapshot, List<Item> items,
                       Instant startedAt, Instant completedAt) {
            this(id, contentSectionId, sortOrder, partNo, snapshot, items, startedAt, completedAt, null);
        }

        public Section(UUID id, UUID contentSectionId, int sortOrder, String snapshot, List<Item> items) {
            this(id, contentSectionId, sortOrder, null, snapshot, items, null, null, null);
        }
    }

    /** {@code answerSeconds} is how long a spoken answer may last; null for any other kind of question. */
    public record Item(UUID id, UUID questionVersionId, int sortOrder,
                       String questionSnapshot, String knowledgeSnapshot, Integer answerSeconds) {
        public Item(UUID id, UUID questionVersionId, int sortOrder, String questionSnapshot, String knowledgeSnapshot) {
            this(id, questionVersionId, sortOrder, questionSnapshot, knowledgeSnapshot, null);
        }
    }
}
