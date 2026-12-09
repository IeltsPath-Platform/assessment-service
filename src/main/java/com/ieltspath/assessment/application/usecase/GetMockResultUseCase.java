package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.result.PlacementResult;
import com.ieltspath.assessment.domain.entity.SkillScore;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AssessmentResultRepository;
import com.ieltspath.assessment.domain.repository.SkillScoreRepository;
import com.ieltspath.assessment.domain.vo.AttemptType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * The learner's own completed mock exam: one band per graded skill, the overall band, and the per-question and
 * per-essay report. Shares the placement report shape. A skill that could not be graded has no band, and the result is
 * {@code partial}. Not found until the exam has been graded.
 */
@Service
public class GetMockResultUseCase {
    private final AssessmentAttemptRepository attempts;
    private final AssessmentResultRepository results;
    private final SkillScoreRepository skillScores;
    private final PlacementReportAssembler report;
    private final PlacementSpeakingGradeStore speakingGrades;
    private final ObjectMapper json;

    public GetMockResultUseCase(AssessmentAttemptRepository attempts, AssessmentResultRepository results,
                                SkillScoreRepository skillScores, PlacementReportAssembler report,
                                PlacementSpeakingGradeStore speakingGrades, ObjectMapper json) {
        this.attempts = attempts;
        this.results = results;
        this.skillScores = skillScores;
        this.report = report;
        this.speakingGrades = speakingGrades;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public PlacementResult execute(UUID userId, UUID attemptId) {
        var attempt = attempts.findByIdAndUserId(attemptId, userId)
                .filter(candidate -> candidate.getAttemptType() == AttemptType.MOCK)
                .orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy lượt thi thử."));
        var result = results.findLatestCompletedByAttemptId(attempt.getId())
                .orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy kết quả bài thi."));
        List<PlacementResult.SkillBand> skills = new ArrayList<>();
        for (SkillScore score : skillScores.findByResultId(result.id())) {
            if (score.band() != null) skills.add(new PlacementResult.SkillBand(score.skill(), score.band()));
        }
        skills.sort(Comparator.comparingInt(band -> band.skill().ordinal()));
        return new PlacementResult(attempt.getId(), result.overallBand(), result.completedAt(), skills,
                report.sections(attempt.getId(), result.id()), null, null, false, result.partial(),
                speakingFeedback(attempt.getId()), report.pendingExaminerSkills(attempt.getId()).stream()
                        .filter(skill -> skills.stream().noneMatch(band -> band.skill() == skill)).toList(), result.refundable());
    }

    private PlacementResult.SpeakingFeedback speakingFeedback(UUID attemptId) {
        var teacher = report.examinerSpeaking(attemptId);
        if (teacher != null) return teacher;
        var grade = speakingGrades.find(attemptId).orElse(null);
        if (grade == null || !"GRADED".equals(grade.status()) || grade.feedback() == null) return null;
        try {
            JsonNode data = json.readTree(grade.feedback());
            var criteria = new ArrayList<PlacementResult.Criterion>();
            for (JsonNode criterion : data.path("criteria")) {
                criteria.add(new PlacementResult.Criterion(criterion.path("code").asText(),
                        criterion.path("band").isNumber() ? criterion.path("band").doubleValue() : null,
                        criterion.path("comment").isTextual() ? criterion.path("comment").asText() : null));
            }
            return new PlacementResult.SpeakingFeedback(data.path("summary").isTextual()
                    ? data.path("summary").asText() : null, criteria, grade.band() == null ? null : "AI");
        } catch (Exception unreadable) {
            return null;
        }
    }
}
