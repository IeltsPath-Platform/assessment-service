package com.ieltspath.assessment.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Only blind projections leave the examiner queue adapter. */
public interface ExaminerQueueStore {
    QueuePage list(String mode, String status, int page, int size);
    default QueuePage listByReason(String mode, String status, int page, int size, String reason) {
        return list(mode, status, page, size);
    }
    /** The jobs the learners chose this examiner for. */
    QueuePage listFor(UUID examinerId, String mode, String status, int page, int size);
    /**
     * Quality-review jobs the reviewer claimed and has not yet submitted a review for, oldest claim first. The default
     * is empty so stores without this view stay valid.
     */
    default QueuePage claimedQaBy(UUID reviewerId, int page, int size) {
        return new QueuePage(List.of(), page, size, 0);
    }
    default QueuePage listByReason(String mode, String status, int page, int size, String reason, String query) {
        throw new UnsupportedOperationException("Queue search is not supported by this store");
    }
    default QueuePage listFor(UUID examinerId, String mode, String status, int page, int size, String query) {
        throw new UnsupportedOperationException("Queue search is not supported by this store");
    }
    default QueuePage claimedQaBy(UUID reviewerId, int page, int size, String query) {
        throw new UnsupportedOperationException("Queue search is not supported by this store");
    }
    Optional<QueueEntry> find(UUID jobId);
    boolean claim(UUID jobId, UUID examinerId);
    Optional<Essay> essay(UUID jobId);
    List<QueueEntry> lockAttempt(UUID attemptId);
    void completeAttempt(UUID attemptId, UUID examinerId);
    void reopenCompleted(UUID attemptId);

    record QueuePage(List<QueueEntry> content, int page, int size, long totalElements) {}
    record QueueEntry(UUID id, UUID submissionId, UUID attemptId, UUID attemptItemId, String attemptType,
                      String source, String skill, String task, String status, String reason, UUID assignedExaminerId,
                      Instant claimedAt, Instant createdAt, long waitSeconds, boolean overdue,
                      UUID requestedExaminerId, boolean hasDraft, boolean systemSent) {
        public QueueEntry(UUID id, UUID submissionId, UUID attemptId, UUID attemptItemId, String attemptType,
                          String source, String skill, String task, String status, String reason, UUID assignedExaminerId,
                          Instant claimedAt, Instant createdAt, long waitSeconds, boolean overdue,
                          UUID requestedExaminerId, boolean hasDraft) {
            this(id, submissionId, attemptId, attemptItemId, attemptType, source, skill, task, status, reason,
                    assignedExaminerId, claimedAt, createdAt, waitSeconds, overdue, requestedExaminerId, hasDraft, false);
        }
    }
    /**
     * One answer of a Speaking review as the examiner sees it. The storage key is never part of it: the examiner asks for a
     * signed URL by {@code index}, the position of the answer in the list.
     */
    record Recording(int index, int partNo, int questionNo, String question, long durationMs) {}

    /** One thing a short writing answer must do; the examiner judges each item PASS or FAIL. */
    record ChecklistItem(String code, String criterion) {}

    /**
     * {@code images} are the chart images of the prompt (Task 1), empty when the task has none. A Speaking review has no
     * {@code essay}: it lists its {@code recordings} instead. A short writing answer ({@code task} SHORT) has no
     * {@code rubric}: it lists the {@code checklist} the examiner judges, and every other answer leaves it out.
     */
    record Essay(UUID jobId, UUID attemptId, UUID attemptItemId, String prompt, String essay, String task,
                 Object rubric, String source, List<PromptImage> images, String skill, List<Recording> recordings,
                 @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                 List<ChecklistItem> checklist,
                 @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                 List<ChecklistItem> taskPoints) {
        public Essay {
            images = images == null ? List.of() : List.copyOf(images);
            recordings = recordings == null ? List.of() : List.copyOf(recordings);
            checklist = checklist == null ? List.of() : List.copyOf(checklist);
            taskPoints = taskPoints == null ? List.of() : List.copyOf(taskPoints);
        }

        public Essay(UUID jobId, UUID attemptId, UUID attemptItemId, String prompt, String essay, String task,
                     Object rubric, String source, List<PromptImage> images, String skill, List<Recording> recordings,
                     List<ChecklistItem> checklist) {
            this(jobId, attemptId, attemptItemId, prompt, essay, task, rubric, source, images, skill, recordings, checklist, List.of());
        }

        /** An essay to grade: no recordings and no checklist. */
        public Essay(UUID jobId, UUID attemptId, UUID attemptItemId, String prompt, String essay, String task,
                     Object rubric, String source, List<PromptImage> images) {
            this(jobId, attemptId, attemptItemId, prompt, essay, task, rubric, source, images, "WRITING", List.of(),
                    List.of());
        }
        @Override public String toString() { return "Essay[jobId=" + jobId + "]"; }
    }
}
