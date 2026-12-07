package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ieltspath.assessment.application.command.CompleteHumanReviewCommand;
import com.ieltspath.assessment.application.exception.ContentUnavailableException;
import com.ieltspath.assessment.application.exception.UnknownErrorCodeException;
import com.ieltspath.assessment.application.port.ErrorTypeCatalog;
import com.ieltspath.assessment.application.port.ExaminerDirectory;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.events.assessment.HumanReviewCompletedV1;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class HumanReviewService {
    private static final int MAX_DRAFT_BYTES = 204_800;
    private static final String SPEAKING = "SPEAKING";
    private static final Set<String> SPEAKING_CRITERIA = Set.of("FC", "LR", "GRA", "PR");
    /** Every Speaking error code starts with this; a code of another skill is not heard in a recording. */
    private static final String SPEAKING_ERROR_PREFIX = "SPK_";

    private final HumanReviewStore store;
    private final ObjectMapper json;
    private final ErrorTypeCatalog errorTypes;
    private final ExaminerAssignmentService assignments;
    private final GradingRequestAnnouncer announcer;
    private final GradingCompletedAnnouncer completedAnnouncer;
    private final HumanReviewCompletedAnnouncer learningAnnouncer;
    private final MockExaminerResultService mockResults;

    public HumanReviewService(HumanReviewStore store, ObjectMapper json, ErrorTypeCatalog errorTypes,
                              ExaminerAssignmentService assignments, GradingRequestAnnouncer announcer,
                              GradingCompletedAnnouncer completedAnnouncer,
                              HumanReviewCompletedAnnouncer learningAnnouncer, MockExaminerResultService mockResults) {
        this.mockResults = mockResults;
        this.store = store;
        this.json = json;
        this.errorTypes = errorTypes;
        this.assignments = assignments;
        this.announcer = announcer;
        this.completedAnnouncer = completedAnnouncer;
        this.learningAnnouncer = learningAnnouncer;
    }

    @Transactional
    public HumanReviewStore.Review create(HumanReviewStore.CreateReview review) {
        return createPrepared(review, null);
    }

    /** Mock recovery preloads examiner metadata so its intent and capacity locks never span an HTTP call. */
    @Transactional
    public HumanReviewStore.Review createPrepared(HumanReviewStore.CreateReview review, ExaminerDirectory.Examiner examiner) {
        requireObject(review.promptSnapshot(), "promptSnapshot");
        requireObject(review.rubric(), "rubric");
        if (SPEAKING.equals(review.skill())) requireOwnedRecordings(review);
        // A repeated request keeps the examiner chosen the first time and is not held to the limit again.
        boolean repeated = store.exists(review.requestId());
        if (!repeated) {
            if (examiner == null) assignments.requireAvailable(review.examinerId(), 1);
            else {
                if (!examiner.id().equals(review.examinerId())) throw new IllegalArgumentException("Giám khảo không khớp với yêu cầu chấm.");
                assignments.requireAvailable(examiner, 1);
            }
        }
        HumanReviewStore.Review created = store.create(review);
        // Only the first request tells the examiner; a repeated one finds the job already announced.
        if (!repeated) {
            announcer.announce(review.examinerId(), store.jobIdOf(created.reviewSubmissionId()), review.skill(), Instant.now());
        }
        return created;
    }

    /**
     * Every recording of a Speaking review must be one of the learner's own recordings (practice work, or a mock exam for a
     * review of one): the examiner is later given a signed URL for the key, so a key that belongs to somebody else must
     * never be accepted here.
     */
    private static void requireOwnedRecordings(HumanReviewStore.CreateReview review) {
        JsonNode recordings = review.recordings();
        if (recordings == null || !recordings.isArray() || recordings.isEmpty()) {
            throw new InvalidAssessmentStateException("Bài nói cần có ít nhất một bản ghi âm để giám khảo chấm.");
        }
        boolean mockExam = "MOCK".equals(review.source());
        for (JsonNode recording : recordings) {
            String key = recording.path("objectKey").asText("");
            boolean owned = mockExam ? PracticeRecordingKeys.isExamRecordingOwnedBy(key, review.learnerId())
                    : PracticeRecordingKeys.isOwnedBy(key, review.learnerId());
            if (!owned) {
                throw new InvalidAssessmentStateException("Bản ghi âm không thuộc tài khoản đang đăng nhập.");
            }
        }
    }

    /**
     * What the learner may read. An error code whose catalog entry is still in review is not shown, so the code is
     * dropped from {@code errorCodes} and from each marked error; the examiner's own excerpt and suggestion stay.
     */
    @Transactional(readOnly = true)
    public HumanReviewStore.ReviewResult get(UUID reviewId, UUID learnerId) {
        HumanReviewStore.ReviewResult result = store.find(reviewId, learnerId).orElseThrow(
                () -> new AssessmentNotFoundException("Không tìm thấy yêu cầu chấm bài bởi giám khảo."));
        if (!"DONE".equals(result.status())) return result;
        Set<String> approved = approvedCodes();
        List<String> codes = result.errorCodes() == null ? null
                : result.errorCodes().stream().filter(approved::contains).toList();
        return new HumanReviewStore.ReviewResult(result.reviewSubmissionId(), result.status(), result.band(),
                result.criteria(), codes, result.feedback(), withoutUnapprovedCodes(result.annotations(), approved),
                result.examinerId(), result.speakingDetail());
    }

    /**
     * The learner gives up a late review whose examiner can no longer be changed. Idempotent: a review already cancelled
     * answers again with its status. A review that was graded in the meantime stays graded (409).
     */
    @Transactional
    public HumanReviewStore.ReviewResult cancel(UUID reviewId, UUID learnerId) {
        store.find(reviewId, learnerId).orElseThrow(() -> new AssessmentNotFoundException("Human review not found"));
        assignments.cancel(learnerId, store.jobIdOf(reviewId));
        return get(reviewId, learnerId);
    }

    @Transactional
    public void complete(UUID jobId, UUID examinerId, CompleteHumanReviewCommand request) {
        requireHalfBand(request.band(), "band");
        for (var criterion : request.criteria()) requireHalfBand(criterion.band(), "criterion band");
        List<String> errorCodes = request.errorCodes() == null ? List.of() : request.errorCodes();
        List<CompleteHumanReviewCommand.Annotation> annotations =
                request.annotations() == null ? List.of() : request.annotations();
        boolean speaking = SPEAKING.equals(store.skillOf(jobId).orElse(null));
        if (speaking) {
            requireSpeakingShape(request, annotations, store.recordingCountOf(jobId).orElse(0), examinerId);
        } else {
            if (request.speakingDetail() != null) {
                throw new InvalidAssessmentStateException("Chi tiết bài nói chỉ dùng cho bài chấm Speaking.");
            }
            requireNoSpeakingCodes(errorCodes, annotations);
        }
        requireKnownCodes(errorCodes, annotations);
        requireAnnotationsQuoteTheEssay(jobId, annotations);
        JsonNode criteria = json.valueToTree(request.criteria());
        JsonNode marked = annotations.isEmpty() ? null : json.valueToTree(annotations);
        // Only the call that finished the review tells the learner; a repeated request finds it already announced.
        store.complete(jobId, examinerId, request.band(), criteria, errorCodes, request.feedback(), marked, request.speakingDetail())
                .ifPresent(done -> {
                    Instant now = Instant.now();
                    completedAnnouncer.announce(done.learnerId(), jobId, done.reviewSubmissionId(), done.skill(), now);
                    // A mock exam's review changes the exam's result here; Learning has no essay of its own for it.
                    if (mockResults.onReviewFinished(done.reviewSubmissionId())) return;
                    // Learning decides what the grade counts for: a Writing review of a lesson or Practice essay, or a Speaking
                    // answer of a lesson's practice attempt.
                    learningAnnouncer.announce(done.learnerId(), done.reviewSubmissionId(), done.sourceSubmissionId(),
                            criterionBands(request.criteria()), countedErrorCodes(errorCodes, annotations), now);
                });
    }

    /**
     * A Speaking review grades the four IELTS Speaking criteria, once each. It has no text to mark errors in, but the examiner
     * may list the Speaking error codes (SPK_) they heard, each of which counts against its trap point.
     */
    private static void requireSpeakingShape(CompleteHumanReviewCommand request,
                                             List<CompleteHumanReviewCommand.Annotation> annotations, int recordings,
                                             UUID examinerId) {
        Set<String> given = new LinkedHashSet<>();
        for (var criterion : request.criteria()) given.add(criterion.criterion());
        if (request.criteria().size() != SPEAKING_CRITERIA.size() || !given.equals(SPEAKING_CRITERIA)) {
            throw new InvalidAssessmentStateException(
                    "Bài nói cần đúng 4 tiêu chí: Fluency (FC), Lexical (LR), Grammar (GRA) và Pronunciation (PR), mỗi tiêu chí một lần.");
        }
        if (!annotations.isEmpty()) {
            throw new InvalidAssessmentStateException("Bài nói không có văn bản để đánh dấu lỗi.");
        }
        if (request.errorCodes() != null && request.errorCodes().stream()
                .anyMatch(code -> code == null || !code.startsWith(SPEAKING_ERROR_PREFIX))) {
            throw new InvalidAssessmentStateException("Bài nói chỉ nhận mã lỗi của Speaking (bắt đầu bằng SPK_).");
        }
        requireDetailPointsAtRecordings(request.speakingDetail(), recordings);
        requireModelAnswersAreTheExaminers(request.speakingDetail(), examinerId);
    }

    /**
     * The catalogue shares its categories between skills, and a Speaking code names a trap point of its own: an essay marked
     * with one would count against the learner's speaking.
     */
    private static void requireNoSpeakingCodes(List<String> errorCodes, List<CompleteHumanReviewCommand.Annotation> annotations) {
        boolean speakingCode = errorCodes.stream().anyMatch(code -> code != null && code.startsWith(SPEAKING_ERROR_PREFIX))
                || annotations.stream().anyMatch(a -> a.errorCode() != null && a.errorCode().startsWith(SPEAKING_ERROR_PREFIX));
        if (speakingCode) {
            throw new InvalidAssessmentStateException("Bài viết không nhận mã lỗi của Speaking (bắt đầu bằng SPK_).");
        }
    }

    /** Every note and question comment must name a recording the review has, so the learner finds it where it belongs. */
    private static void requireDetailPointsAtRecordings(JsonNode detail, int recordings) {
        if (detail == null) return;
        for (String list : List.of("notes", "questions")) {
            for (JsonNode item : detail.path(list)) {
                int index = item.path("recordingIndex").asInt(-1);
                if (index < 0 || index >= recordings) {
                    throw new InvalidAssessmentStateException("Ghi chú hoặc nhận xét gắn với một câu hỏi không có trong bài nói này.");
                }
            }
        }
    }

    /** The learner is later given a signed URL for each model answer key, so only a file this examiner uploaded is accepted. */
    private static void requireModelAnswersAreTheExaminers(JsonNode detail, UUID examinerId) {
        if (detail == null) return;
        for (JsonNode question : detail.path("questions")) {
            String key = question.path("modelAnswerAudio").asText("");
            if (!key.isEmpty() && !ModelAnswerKeys.isOwnedBy(key, examinerId)) {
                throw new InvalidAssessmentStateException("Giọng mẫu không phải do bạn thu cho bài này.");
            }
        }
    }

    /** Each criterion's band, named as the examiner named it; the comments stay in Assessment. */
    static List<HumanReviewCompletedV1.Criterion> criterionBands(List<CompleteHumanReviewCommand.Criterion> criteria) {
        return criteria.stream().map(criterion -> new HumanReviewCompletedV1.Criterion(criterion.criterion(), criterion.band()))
                .toList();
    }

    /**
     * Each error code once, with how often the examiner marked it in the essay. A code listed without any mark counts once.
     * The most frequent comes first, a tie goes to the alphabetically first code, so the same grade always yields the same list.
     */
    static List<HumanReviewCompletedV1.ErrorCodeCount> countedErrorCodes(List<String> errorCodes,
                                                                         List<CompleteHumanReviewCommand.Annotation> annotations) {
        Map<String, Integer> counts = new HashMap<>();
        for (CompleteHumanReviewCommand.Annotation annotation : annotations) {
            counts.merge(annotation.errorCode(), 1, Integer::sum);
        }
        for (String code : errorCodes) counts.putIfAbsent(code, 1);
        return counts.entrySet().stream()
                .map(entry -> new HumanReviewCompletedV1.ErrorCodeCount(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingInt(HumanReviewCompletedV1.ErrorCodeCount::count).reversed()
                        .thenComparing(HumanReviewCompletedV1.ErrorCodeCount::code))
                .toList();
    }

    /** Keeps an unfinished review. The shape is the examiner's own, so only its type and size are checked. */
    @Transactional
    public void saveDraft(UUID jobId, UUID examinerId, JsonNode payload) {
        requireObject(payload, "draft");
        if (payload.toString().getBytes(StandardCharsets.UTF_8).length > MAX_DRAFT_BYTES) {
            throw new InvalidAssessmentStateException("Bản nháp nhận xét không được vượt quá 200 KB.");
        }
        store.saveDraft(jobId, examinerId, payload);
    }

    @Transactional(readOnly = true)
    public Optional<HumanReviewStore.Draft> draft(UUID jobId, UUID examinerId) {
        return store.draft(jobId, examinerId);
    }

    /** A grader may record any active code, reviewed or not. Only learners wait for the review. */
    private void requireKnownCodes(List<String> errorCodes, List<CompleteHumanReviewCommand.Annotation> annotations) {
        Set<String> wanted = new LinkedHashSet<>(errorCodes);
        annotations.forEach(annotation -> wanted.add(annotation.errorCode()));
        if (wanted.isEmpty()) return;
        Set<String> known = errorTypes.staffCodes();
        List<String> unknown = wanted.stream().filter(code -> !known.contains(code)).toList();
        if (!unknown.isEmpty()) throw new UnknownErrorCodeException(unknown);
    }

    private void requireAnnotationsQuoteTheEssay(UUID jobId, List<CompleteHumanReviewCommand.Annotation> annotations) {
        if (annotations.isEmpty()) return;
        String essay = store.essay(jobId).orElseThrow(
                () -> new AssessmentNotFoundException("Không tìm thấy bài viết cần chấm."));
        for (int index = 0; index < annotations.size(); index++) {
            var annotation = annotations.get(index);
            if (annotation.start() < 0 || annotation.end() <= annotation.start() || annotation.end() > essay.length()
                    || !essay.substring(annotation.start(), annotation.end()).equals(annotation.excerpt())) {
                throw new InvalidAssessmentStateException(
                        "Đoạn trích lỗi đánh dấu không khớp chính xác với vị trí trong bài viết.");
            }
        }
    }

    /** A learner read must not fail because the catalog is down: with no catalog, no code is shown. */
    private Set<String> approvedCodes() {
        try {
            return errorTypes.activeCodes();
        } catch (ContentUnavailableException exception) {
            return Set.of();
        }
    }

    private JsonNode withoutUnapprovedCodes(JsonNode annotations, Set<String> approved) {
        if (annotations == null || !annotations.isArray()) return annotations;
        ArrayNode visible = json.createArrayNode();
        for (JsonNode annotation : annotations) {
            ObjectNode copy = annotation.deepCopy();
            if (!approved.contains(copy.path("errorCode").asText())) copy.remove("errorCode");
            visible.add(copy);
        }
        return visible;
    }

    private static void requireHalfBand(java.math.BigDecimal band, String field) {
        if (band == null || band.signum() < 0 || band.compareTo(java.math.BigDecimal.valueOf(9)) > 0
                || band.multiply(java.math.BigDecimal.valueOf(2)).stripTrailingZeros().scale() > 0) {
            throw new InvalidAssessmentStateException("Điểm tiêu chí phải là điểm band IELTS từ 0 đến 9 theo bước 0,5.");
        }
    }

    private static void requireObject(JsonNode node, String field) {
        if (node == null || !node.isObject()) throw new InvalidAssessmentStateException("Dữ liệu nhận xét phải ở định dạng đối tượng JSON hợp lệ.");
    }
}
