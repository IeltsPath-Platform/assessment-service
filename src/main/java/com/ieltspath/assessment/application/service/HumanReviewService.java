package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ieltspath.assessment.application.command.CompleteHumanReviewCommand;
import com.ieltspath.assessment.application.exception.ChecklistIncompleteException;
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
    private static final String SHORT = "SHORT";
    private static final Set<String> JUDGMENTS = Set.of("PASS", "FAIL");
    private static final Set<String> SYSTEM_REASONS = Set.of("LLM_FAILED", "LLM_QUOTA", "LLM_NOT_CONFIGURED", "COURSE_GATE_POLICY");
    private static final Set<String> SPEAKING_CRITERIA = Set.of("FC", "LR", "GRA", "PR");
    private static final Set<String> WRITING_CRITERIA = Set.of("taskResponse", "coherence", "lexical", "grammar");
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
    private final TestExaminerResultService testResults;

    public HumanReviewService(HumanReviewStore store, ObjectMapper json, ErrorTypeCatalog errorTypes,
                              ExaminerAssignmentService assignments, GradingRequestAnnouncer announcer,
                              GradingCompletedAnnouncer completedAnnouncer,
                              HumanReviewCompletedAnnouncer learningAnnouncer, MockExaminerResultService mockResults,
                              TestExaminerResultService testResults) {
        this.mockResults = mockResults;
        this.testResults = testResults;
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
        boolean systemSent = review.systemReason() != null;
        if ((review.examinerId() != null) == systemSent
                || (systemSent && !SYSTEM_REASONS.contains(review.systemReason()))) {
            throw new InvalidAssessmentStateException("Hãy chọn giáo viên hoặc cung cấp lý do hệ thống gửi bài hợp lệ, không được chọn cả hai.");
        }
        requireObject(review.promptSnapshot(), "promptSnapshot");
        requireTaskPointItems(review);
        if (SHORT.equals(review.task())) requireChecklistItems(review.promptSnapshot());
        else requireObject(review.rubric(), "rubric");
        if (SPEAKING.equals(review.skill())) requireOwnedRecordings(review);
        // A repeated request keeps the examiner chosen the first time and is not held to the limit again.
        boolean repeated = store.exists(review.requestId());
        if (!repeated && !systemSent) {
            if (examiner == null) assignments.requireAvailable(review.examinerId(), 1);
            else {
                if (!examiner.id().equals(review.examinerId())) throw new IllegalArgumentException("Giám khảo không khớp với yêu cầu chấm.");
                assignments.requireAvailable(examiner, 1);
            }
        }
        HumanReviewStore.Review created = store.create(review);
        // Only the first request tells the examiner; a repeated one finds the job already announced.
        if (!repeated && !systemSent) {
            announcer.announce(review.examinerId(), store.jobIdOf(created.reviewSubmissionId()), review.skill(), Instant.now());
        }
        return created;
    }

    /**
     * A short writing review has no rubric: the examiner judges the prompt's checklist, so the snapshot must list at least
     * one item with a code and a criterion, and no code twice.
     */
    private static void requireChecklistItems(JsonNode promptSnapshot) {
        JsonNode items = promptSnapshot.path("checklist");
        if (!items.isArray() || items.isEmpty()) {
            throw new InvalidAssessmentStateException("Bài viết ngắn cần có danh sách kiểm tra để giáo viên chấm.");
        }
        Set<String> codes = new LinkedHashSet<>();
        for (JsonNode item : items) {
            String code = item.path("code").asText("");
            if (code.isBlank() || item.path("criterion").asText("").isBlank() || !codes.add(code)) {
                throw new InvalidAssessmentStateException(
                        "Mỗi mục của danh sách kiểm tra cần có mã riêng và nội dung tiêu chí.");
            }
        }
    }

    private static void requireTaskPointItems(HumanReviewStore.CreateReview review) {
        JsonNode items = review.promptSnapshot().get("taskPoints");
        if (items == null || items.isNull()) return;
        if (!"WRITING".equals(review.skill()) || !("TASK_1".equals(review.task()) || "TASK_2".equals(review.task()))
                || !("LESSON".equals(review.source()) || "PRACTICE".equals(review.source()))
                || !items.isArray() || items.isEmpty() || items.size() > 4) {
            throw new InvalidAssessmentStateException("KP của đề chỉ dùng cho bài luyện Writing dài, từ 1 đến 4 mục.");
        }
        Set<String> codes = new LinkedHashSet<>();
        for (JsonNode item : items) {
            String code = item.path("code").asText("");
            try {
                if (!UUID.fromString(code).toString().equals(code) || !codes.add(code)
                        || !item.path("criterion").isTextual() || item.path("criterion").asText().isBlank()) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException invalid) {
                throw new InvalidAssessmentStateException("Mỗi KP của đề cần có mã hợp lệ, không trùng và nội dung đánh giá.");
            }
        }
    }

    /**
     * Every recording of a Speaking review must be one of the learner's own recordings (practice work, or a mock exam for a
     * review of one): the examiner is later given a signed URL for the key, so a key that belongs to somebody else must
     * never be accepted here.
     */
    private static void requireOwnedRecordings(HumanReviewStore.CreateReview review) {
        JsonNode recordings = review.recordings();
        if (recordings == null || !recordings.isArray() || recordings.isEmpty()) {
            throw new InvalidAssessmentStateException("Bài nói cần có ít nhất một bản ghi âm để giáo viên chấm.");
        }
        boolean mockExam = "MOCK".equals(review.source()) || "TEST".equals(review.source());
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
                () -> new AssessmentNotFoundException("Không tìm thấy yêu cầu chấm bài bởi giáo viên."));
        if (!"DONE".equals(result.status())) return result;
        Set<String> approved = approvedCodes();
        List<String> codes = result.errorCodes() == null ? null
                : result.errorCodes().stream().filter(approved::contains).toList();
        return new HumanReviewStore.ReviewResult(result.reviewSubmissionId(), result.status(), result.band(),
                result.criteria(), codes, result.feedback(), withoutUnapprovedCodes(result.annotations(), approved),
                result.examinerId(), result.speakingDetail(), result.checklist(), result.systemSent(), result.taskPoints());
    }

    /**
     * The learner gives up a late review whose examiner can no longer be changed. Idempotent: a review already cancelled
     * answers again with its status. A review that was graded in the meantime stays graded (409).
     */
    @Transactional
    public HumanReviewStore.ReviewResult cancel(UUID reviewId, UUID learnerId) {
        store.find(reviewId, learnerId).orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy bài chấm của giáo viên."));
        assignments.cancel(learnerId, store.jobIdOf(reviewId));
        return get(reviewId, learnerId);
    }

    @Transactional
    public void complete(UUID jobId, UUID examinerId, CompleteHumanReviewCommand request) {
        // A short writing review has a checklist to judge; every other review is banded.
        Optional<List<String>> checklistCodes = store.checklistCodesOf(jobId);
        List<CompleteHumanReviewCommand.ChecklistJudgment> checklist = checklistCodes.isPresent()
                ? orderedChecklist(request, checklistCodes.get()) : requireBandedShape(request);
        List<CompleteHumanReviewCommand.ChecklistJudgment> taskPoints = orderedTaskPoints(request.taskPoints(),
                store.taskPointCodesOf(jobId));
        List<String> errorCodes = request.errorCodes() == null ? List.of() : request.errorCodes();
        List<CompleteHumanReviewCommand.Annotation> annotations =
                request.annotations() == null ? List.of() : request.annotations();
        boolean speaking = SPEAKING.equals(store.skillOf(jobId).orElse(null));
        if (speaking) {
            requireSpeakingShape(request, annotations, store.recordingCountOf(jobId).orElse(0), examinerId);
        } else {
            if (checklist == null) requireWritingCriteria(request.criteria());
            if (request.speakingDetail() != null) {
                throw new InvalidAssessmentStateException("Chi tiết bài nói chỉ dùng cho bài chấm Speaking.");
            }
            requireNoSpeakingCodes(errorCodes, annotations);
        }
        requireKnownCodes(errorCodes, annotations);
        requireAnnotationsQuoteTheEssay(jobId, annotations);
        JsonNode criteria = checklist == null ? json.valueToTree(request.criteria()) : null;
        JsonNode judged = checklist == null ? null : json.valueToTree(checklist);
        JsonNode marked = annotations.isEmpty() ? null : json.valueToTree(annotations);
        String feedback = checklist != null && (request.feedback() == null || request.feedback().isBlank())
                ? null : request.feedback();
        // Only the call that finished the review tells the learner; a repeated request finds it already announced.
        var completed = taskPoints == null
                ? store.complete(jobId, examinerId, request.band(), criteria, errorCodes, feedback, marked,
                    request.speakingDetail(), judged)
                : store.complete(jobId, examinerId, request.band(), criteria, errorCodes, feedback, marked,
                    request.speakingDetail(), judged, json.valueToTree(taskPoints));
        completed
                .ifPresent(done -> {
                    Instant now = Instant.now();
                    if (!testResults.isPlacementReview(done.reviewSubmissionId())) {
                        completedAnnouncer.announce(done.learnerId(), jobId, done.reviewSubmissionId(), done.skill(), now);
                    }
                    if (testResults.onReviewFinished(done.reviewSubmissionId())) return;
                    // A mock exam's review changes the exam's result here; Learning has no essay of its own for it.
                    if (mockResults.onReviewFinished(done.reviewSubmissionId())) return;
                    // Learning decides what the grade counts for: a Writing review of a lesson or Practice essay, or a Speaking
                    // answer of a lesson's practice attempt. A short writing review has no criteria and carries its
                    // checklist judgments instead.
                    if (taskPoints == null) {
                        learningAnnouncer.announce(done.learnerId(), done.reviewSubmissionId(), done.sourceSubmissionId(),
                                request.criteria() == null ? List.of() : criterionBands(request.criteria()),
                                countedErrorCodes(errorCodes, annotations), eventChecklist(checklist), now);
                    } else {
                        learningAnnouncer.announce(done.learnerId(), done.reviewSubmissionId(), done.sourceSubmissionId(),
                                criterionBands(request.criteria()), countedErrorCodes(errorCodes, annotations),
                                null, eventChecklist(taskPoints), now);
                    }
                });
    }

    private static List<CompleteHumanReviewCommand.ChecklistJudgment> orderedTaskPoints(
            List<CompleteHumanReviewCommand.ChecklistJudgment> given, Optional<List<String>> expected) {
        if (expected.isEmpty()) {
            if (given != null) throw new InvalidAssessmentStateException("Bài này không có KP của đề để đánh giá.");
            return null;
        }
        if (given == null || given.size() != expected.get().size() || given.isEmpty() || given.size() > 4) {
            throw new InvalidAssessmentStateException("Hãy chọn Đạt hoặc Chưa đạt cho mọi KP của đề.");
        }
        Map<String, CompleteHumanReviewCommand.ChecklistJudgment> byCode = new HashMap<>();
        for (var item : given) {
            if (item == null || item.code() == null || item.judgment() == null || !JUDGMENTS.contains(item.judgment())
                    || byCode.put(item.code(), item) != null) {
                throw new InvalidAssessmentStateException("Mỗi KP của đề phải được đánh Đạt hoặc Chưa đạt đúng một lần.");
            }
        }
        if (!byCode.keySet().equals(Set.copyOf(expected.get()))) {
            throw new InvalidAssessmentStateException("Danh sách KP đánh giá không khớp với KP của đề.");
        }
        return expected.get().stream().map(byCode::get).toList();
    }

    /**
     * A banded review (Task 1, Task 2, Speaking) has a band and a band for each criterion, in half steps, and no checklist.
     * Returns null: a banded review has no checklist to store.
     */
    private static List<CompleteHumanReviewCommand.ChecklistJudgment> requireBandedShape(
            CompleteHumanReviewCommand request) {
        if (request.checklist() != null) {
            throw new InvalidAssessmentStateException("Danh sách kiểm tra chỉ dùng cho bài viết ngắn.");
        }
        if (request.criteria() == null) {
            throw new InvalidAssessmentStateException("Bài chấm cần có điểm của từng tiêu chí.");
        }
        requireHalfBand(request.band(), "band");
        for (var criterion : request.criteria()) {
            if (criterion == null) throw new InvalidAssessmentStateException("Tiêu chí chấm điểm không được để trống.");
            requireHalfBand(criterion.band(), "criterion band");
        }
        return null;
    }

    /** Learning maps these four names to the essay's rubric; any other name would silently lose mastery evidence. */
    private static void requireWritingCriteria(List<CompleteHumanReviewCommand.Criterion> criteria) {
        Set<String> given = new LinkedHashSet<>();
        for (var criterion : criteria) given.add(criterion.criterion());
        if (criteria.size() != WRITING_CRITERIA.size() || !given.equals(WRITING_CRITERIA)) {
            throw new InvalidAssessmentStateException(
                    "Bài viết cần đủ bốn tiêu chí: đáp ứng yêu cầu đề, mạch lạc, từ vựng và ngữ pháp; mỗi tiêu chí đúng một lần.");
        }
    }

    /**
     * A short writing review has no band and no criteria; the examiner judges every item of the review's checklist PASS or
     * FAIL, once each. Returns the judgments in the order of the checklist so the same review always stores the same JSON.
     * A missing, repeated or unknown item is refused with the items the review expects.
     */
    private static List<CompleteHumanReviewCommand.ChecklistJudgment> orderedChecklist(
            CompleteHumanReviewCommand request, List<String> expectedCodes) {
        if (request.band() != null || (request.criteria() != null && !request.criteria().isEmpty())
                || request.speakingDetail() != null) {
            throw new InvalidAssessmentStateException("Bài viết ngắn được chấm theo danh sách kiểm tra, không có điểm band.");
        }
        List<CompleteHumanReviewCommand.ChecklistJudgment> given = request.checklist();
        if (given == null) {
            throw new ChecklistIncompleteException(expectedCodes);
        }
        Map<String, CompleteHumanReviewCommand.ChecklistJudgment> byCode = new HashMap<>();
        for (var judgment : given) {
            if (judgment == null || judgment.code() == null || byCode.put(judgment.code(), judgment) != null) {
                throw new ChecklistIncompleteException(expectedCodes);
            }
            if (judgment.judgment() == null || !JUDGMENTS.contains(judgment.judgment())) {
                throw new InvalidAssessmentStateException("Mỗi mục của danh sách kiểm tra chỉ được chấm Đạt (PASS) hoặc Chưa đạt (FAIL).");
            }
        }
        if (byCode.size() != expectedCodes.size() || !byCode.keySet().containsAll(expectedCodes)) {
            throw new ChecklistIncompleteException(expectedCodes);
        }
        return expectedCodes.stream().map(byCode::get).toList();
    }

    private static List<HumanReviewCompletedV1.ChecklistItem> eventChecklist(
            List<CompleteHumanReviewCommand.ChecklistJudgment> checklist) {
        return checklist == null ? null : checklist.stream()
                .map(item -> new HumanReviewCompletedV1.ChecklistItem(item.code(), item.judgment())).toList();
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
