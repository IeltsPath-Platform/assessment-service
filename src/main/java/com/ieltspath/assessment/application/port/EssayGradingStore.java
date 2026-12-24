package com.ieltspath.assessment.application.port;

import com.ieltspath.assessment.application.result.EssayGradeResult;
import com.ieltspath.events.grading.WritingGradingRequestedV1;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Hands the queued essay jobs of an attempt to the AI grader (grading-service) and records what comes back. */
public interface EssayGradingStore {
    record Essay(UUID jobId, UUID submissionId, UUID attemptItemId, UUID questionVersionId, String text,
                 String questionSnapshot, String answerSnapshot, List<UUID> knowledgePointIds) { }

    /** An AI job whose essay nobody graded; {@code code} says why (the grader's failure code, or {@code NO_ANSWER}). */
    record Ungraded(UUID jobId, UUID userId, UUID attemptId, UUID attemptItemId, UUID submissionId, String code) { }

    /** The attempt's essays whose AI job is still waiting. */
    List<Essay> queued(UUID attemptId, UUID userId);

    /** Marks the job of the essay as being graded, remembers its request and records the event for publishing. */
    void delegate(WritingGradingRequestedV1 event, Instant now);

    /**
     * Puts waiting jobs in processing without a request, so they can be moved on at once (an essay the grader cannot
     * use).
     */
    void startWithoutRequest(java.util.Collection<UUID> jobIds, Instant now);

    /**
     * Completes the graded essays and returns the essays that could not be graded, still waiting for the caller to move
     * them on. An event already applied changes nothing.
     */
    List<Ungraded> record(UUID eventId, EssayGradeResult result, Instant now);

    /**
     * Sends again, with the same request id, every request whose jobs have been waiting since before
     * {@code startedBefore} and were sent fewer than {@code maxSends} times. Returns how many requests went out.
     */
    int resendSilent(Instant startedBefore, int maxSends, Instant now);

    /** The jobs that were sent {@code maxSends} times and still wait since before {@code startedBefore}. */
    List<Ungraded> exhausted(Instant startedBefore, int maxSends);
}
