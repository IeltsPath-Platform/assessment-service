package com.ieltspath.assessment.api.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * What a Speaking examiner adds to the four bands (contract {@code human-review-v1}, "Speaking reviews"): notes pinned to a moment of
 * a recording, a comment and a recorded better way to say it ({@code modelAnswerAudio}, the key of an upload) for each question, and a structured summary. Everything is optional; a
 * recording is named by its position {@code recordingIndex} in the list the examiner reads.
 */
public record SpeakingReviewDetailRequest(
        @Size(max = 60, message = "Mỗi bài nói có tối đa 60 ghi chú theo mốc thời gian.") List<@Valid @NotNull Note> notes,
        @Size(max = 60, message = "Mỗi bài nói có tối đa 60 câu hỏi.") List<@Valid @NotNull Question> questions,
        @Valid Summary summary
) {
    /** The four things a Speaking note can be about, one for each criterion. */
    public enum Category { FLUENCY, VOCABULARY, GRAMMAR, PRONUNCIATION }

    public record Note(@NotNull @PositiveOrZero Integer recordingIndex,
                       @NotNull @PositiveOrZero Long atMs,
                       @NotNull Category category,
                       @NotBlank @Size(max = 500, message = "Ghi chú không dài quá 500 ký tự.") String note,
                       @Size(max = 500, message = "Gợi ý sửa không dài quá 500 ký tự.") String suggestion) {}

    public record Question(@NotNull @PositiveOrZero Integer recordingIndex,
                           @Size(max = 1000, message = "Nhận xét một câu không dài quá 1000 ký tự.") String comment,
                           @Size(max = 300, message = "Khóa giọng mẫu không hợp lệ.") String modelAnswerAudio) {}

    public record Summary(@Size(max = 1500, message = "Điểm mạnh không dài quá 1500 ký tự.") String strengths,
                          @Size(max = 3, message = "Chọn tối đa 3 việc cần sửa trước.") List<@NotBlank @Size(max = 300, message = "Mỗi việc cần sửa không dài quá 300 ký tự.") String> fixFirst,
                          @Size(max = 1500, message = "Hướng lên band kế tiếp không dài quá 1500 ký tự.") String nextBand) {}
}
