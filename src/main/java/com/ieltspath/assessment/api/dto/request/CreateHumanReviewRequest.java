package com.ieltspath.assessment.api.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public record CreateHumanReviewRequest(
        @NotNull UUID requestId,
        /** Optional and never trusted: the review always belongs to the authenticated learner; a different id is refused. */
        UUID learnerId,
        @NotNull UUID sourceSubmissionId,
        @NotNull Source source,
        /** WRITING (the default when left out) or SPEAKING. */
        @Pattern(regexp = "WRITING|SPEAKING", message = "Kỹ năng chấm bài phải là WRITING hoặc SPEAKING.") String skill,
        /** Writing only: Task 1, Task 2 or a short writing answer. */
        @Pattern(regexp = "TASK_[12]|SHORT", message = "Bài viết phải thuộc Task 1, Task 2 hoặc là bài viết ngắn.") String task,
        /** A short writing answer lists its checklist items here, as {@code checklist: [{code, criterion}]}. */
        @NotNull JsonNode promptSnapshot,
        /** Writing only. */
        String essay,
        /** Left out only by a short writing answer, which has no rubric. */
        JsonNode rubric,
        /** Speaking only: the answered questions, with where each recording is stored. */
        @Size(max = 60, message = "Một bài Speaking có tối đa 60 bản ghi.") List<@Valid @NotNull Recording> recordings,
        /** The examiner the learner chose to grade this answer. */
        UUID examinerId,
        @Pattern(regexp = "LLM_FAILED|LLM_QUOTA|LLM_NOT_CONFIGURED", message = "Lý do gửi giáo viên chấm không hợp lệ.")
        String systemReason
) {
    public enum Source { LESSON, PRACTICE, TEST }

    @JsonIgnore
    @AssertTrue(message = "Hãy chọn giáo viên hoặc cung cấp lý do hệ thống gửi bài, không được chọn cả hai.")
    public boolean isAssignmentValid() {
        return (examinerId != null) != (systemReason != null);
    }

    /** One answer of a Speaking review; the object key is never shown to the examiner. */
    public record Recording(@NotNull @PositiveOrZero Integer partNo, @NotNull @PositiveOrZero Integer questionNo,
                            @NotBlank @Size(max = 2000) String question,
                            @NotBlank @Size(max = 300) String objectKey,
                            @NotNull @PositiveOrZero Long durationMs) {}

    @JsonIgnore
    public String resolvedSkill() {
        return skill == null || skill.isBlank() ? "WRITING" : skill;
    }

    /**
     * A Writing review needs its essay and task and no recordings; a Speaking review needs recordings and no essay. Every
     * review but a short writing answer needs its rubric.
     */
    @JsonIgnore
    @AssertTrue(message = "Bài viết cần có đề (Task 1, Task 2 hoặc viết ngắn), nội dung bài viết và tiêu chí chấm; bài nói cần có bản ghi âm.")
    public boolean isShapeValid() {
        boolean hasRubric = rubric != null && !rubric.isNull();
        if ("SPEAKING".equals(resolvedSkill())) {
            return recordings != null && !recordings.isEmpty()
                    && (essay == null || essay.isBlank()) && task == null && hasRubric;
        }
        return task != null && essay != null && !essay.isBlank() && (recordings == null || recordings.isEmpty())
                && (hasRubric || "SHORT".equals(task));
    }

    /** The rubric, or null when none was sent (a short writing answer has none). */
    public JsonNode rubricOrNull() {
        return rubric == null || rubric.isNull() ? null : rubric;
    }
}
