package com.ieltspath.assessment.api.exception;

import com.ieltspath.commonsecurity.error.VietnameseErrorMessages;
import com.ieltspath.assessment.application.exception.ChecklistIncompleteException;
import com.ieltspath.assessment.application.exception.EntitlementUnavailableException;
import com.ieltspath.assessment.application.exception.PremiumRequiredException;
import com.ieltspath.assessment.application.exception.ContentUnavailableException;
import com.ieltspath.assessment.application.exception.UnknownErrorCodeException;
import com.ieltspath.assessment.application.exception.UserServiceUnavailableException;
import com.ieltspath.assessment.domain.exception.*;
import com.ieltspath.commonstorage.StorageException;
import jakarta.persistence.OptimisticLockException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** The client left before the response was written (reload, navigation, abort): there is nobody to answer. */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    void handleClientAbort(HttpServletRequest request) {
        log.debug("Client disconnected before response completed path={}", request.getRequestURI());
    }

    @ExceptionHandler(PremiumRequiredException.class)
    public ResponseEntity<ErrorResponse> premiumRequired(PremiumRequiredException exception, HttpServletRequest request) {
        return build(HttpStatus.FORBIDDEN,
                VietnameseErrorMessages.userFacing(HttpStatus.FORBIDDEN.value(), exception.getMessage()),
                request.getRequestURI(), Map.of("code", "PREMIUM_REQUIRED"));
    }

    @ExceptionHandler(EntitlementUnavailableException.class)
    public ResponseEntity<ErrorResponse> entitlementUnavailable(EntitlementUnavailableException exception,
                                                                  HttpServletRequest request) {
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                VietnameseErrorMessages.userFacing(HttpStatus.SERVICE_UNAVAILABLE.value(), exception.getMessage()),
                request.getRequestURI(), Map.of("code", "ENTITLEMENT_UNAVAILABLE"));
    }

    @ExceptionHandler(StorageException.class)
    public ResponseEntity<ErrorResponse> storageUnavailable(StorageException e, HttpServletRequest r) {
        log.error("Speaking recording storage failed: operation={} reason={}", e.operation(), e.reason());
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                "Dịch vụ lưu trữ bản ghi âm tạm thời không khả dụng. Vui lòng thử lại sau.",
                r.getRequestURI(), null, "STORAGE_UNAVAILABLE");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> uploadTooLarge(MaxUploadSizeExceededException e, HttpServletRequest r) {
        return build(HttpStatus.PAYLOAD_TOO_LARGE, "Tệp ghi âm vượt quá dung lượng cho phép.",
                r.getRequestURI(), null, "UPLOAD_TOO_LARGE");
    }

    @ExceptionHandler(com.ieltspath.events.messaging.UnknownDeadLetterQueueException.class)
    public ResponseEntity<ErrorResponse> unknownDeadLetterQueue(Exception e, HttpServletRequest r) {
        return build(HttpStatus.NOT_FOUND, "Không tìm thấy hàng đợi lỗi này.", r.getRequestURI(),
                Map.of("code", "UNKNOWN_DEAD_LETTER_QUEUE"), "UNKNOWN_DEAD_LETTER_QUEUE");
    }

    @ExceptionHandler(com.ieltspath.events.messaging.InvalidDeadLetterBatchException.class)
    public ResponseEntity<ErrorResponse> invalidDeadLetterBatch(Exception e, HttpServletRequest r) {
        return build(HttpStatus.BAD_REQUEST, "Số tin mỗi lượt phải từ 1 đến 500.", r.getRequestURI(),
                Map.of("code", "INVALID_DEAD_LETTER_BATCH"), "INVALID_DEAD_LETTER_BATCH");
    }

    @ExceptionHandler(com.ieltspath.events.messaging.DeadLetterReplayStoppedException.class)
    public ResponseEntity<ErrorResponse> deadLetterReplayStopped(com.ieltspath.events.messaging.DeadLetterReplayStoppedException e,
                                                                 HttpServletRequest r) {
        log.error("Dead-letter replay stopped part way", e);
        java.util.Map<String, String> details = new java.util.LinkedHashMap<>();
        details.put("code", "DEAD_LETTER_REPLAY_STOPPED");
        details.put("moved", String.valueOf(e.moved()));
        if (e.remaining() != null) {
            details.put("remaining", String.valueOf(e.remaining()));
        }
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                "Chạy lại bị dừng giữa chừng: đã gửi lại " + e.moved() + " tin. Hãy kiểm tra RabbitMQ rồi chạy lại phần còn lại.",
                r.getRequestURI(), details, "DEAD_LETTER_REPLAY_STOPPED");
    }

    @ExceptionHandler(JobAlreadyClaimedException.class)
    public ResponseEntity<ErrorResponse> claimed(JobAlreadyClaimedException e, HttpServletRequest r) {
        return build(HttpStatus.CONFLICT, e.getMessage(), r.getRequestURI(), null, "JOB_ALREADY_CLAIMED");
    }
    @ExceptionHandler(ExaminerUnavailableException.class)
    public ResponseEntity<ErrorResponse> examinerUnavailable(ExaminerUnavailableException e, HttpServletRequest r) {
        return build(HttpStatus.CONFLICT, e.getMessage(), r.getRequestURI(), Map.of("reason", e.reason().name()),
                "EXAMINER_UNAVAILABLE");
    }

    @ExceptionHandler(ExaminerChangeNotAllowedException.class)
    public ResponseEntity<ErrorResponse> examinerChangeNotAllowed(ExaminerChangeNotAllowedException e, HttpServletRequest r) {
        return build(HttpStatus.CONFLICT, e.getMessage(), r.getRequestURI(), Map.of("reason", e.reason().name()),
                "EXAMINER_CHANGE_NOT_ALLOWED");
    }

    @ExceptionHandler(GradingCancelNotAllowedException.class)
    public ResponseEntity<ErrorResponse> gradingCancelNotAllowed(GradingCancelNotAllowedException e, HttpServletRequest r) {
        return build(HttpStatus.CONFLICT, e.getMessage(), r.getRequestURI(), Map.of("reason", e.reason().name()),
                "GRADING_CANCEL_NOT_ALLOWED");
    }

    @ExceptionHandler(UserServiceUnavailableException.class)
    public ResponseEntity<ErrorResponse> userServiceUnavailable(UserServiceUnavailableException e, HttpServletRequest r) {
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                "Dịch vụ người dùng tạm thời không khả dụng. Vui lòng thử lại sau.",
                r.getRequestURI(), null, "USER_SERVICE_UNAVAILABLE");
    }

    @ExceptionHandler(HumanGradingCreditInsufficientException.class)
    public ResponseEntity<ErrorResponse> creditsRequired(HumanGradingCreditInsufficientException e, HttpServletRequest r) {
        return build(HttpStatus.PAYMENT_REQUIRED, e.getMessage(), r.getRequestURI(), null, "HUMAN_GRADING_CREDIT_REQUIRED");
    }
    @ExceptionHandler(HumanGradingCreditConflictException.class)
    public ResponseEntity<ErrorResponse> creditConflict(HumanGradingCreditConflictException e, HttpServletRequest r) {
        return build(HttpStatus.CONFLICT, e.getMessage(), r.getRequestURI(), null, "HUMAN_GRADING_CREDIT_CONFLICT");
    }
    @ExceptionHandler(AssessmentNotFoundException.class)
    public ResponseEntity<ErrorResponse> notFound(AssessmentDomainException e, HttpServletRequest r) {
        return build(HttpStatus.NOT_FOUND, e.getMessage(), r.getRequestURI(), null);
    }

    @ExceptionHandler(PendingTestGradingException.class)
    public ResponseEntity<ErrorResponse> pendingTest(PendingTestGradingException e, HttpServletRequest r) {
        return build(e.reason() == PendingTestGradingException.Reason.COURSE_TEST_PENDING ? HttpStatus.CONFLICT : HttpStatus.NOT_FOUND,
                e.getMessage(), r.getRequestURI(), Map.of("code", e.reason().name()));
    }

    @ExceptionHandler({InvalidAssessmentStateException.class, IllegalArgumentException.class})
    public ResponseEntity<ErrorResponse> bad(Exception e, HttpServletRequest r) {
        return build(HttpStatus.BAD_REQUEST, e.getMessage(), r.getRequestURI(), null);
    }

    @ExceptionHandler({org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.web.method.annotation.HandlerMethodValidationException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class})
    public ResponseEntity<ErrorResponse> invalidParameter(Exception e, HttpServletRequest r) {
        return build(HttpStatus.BAD_REQUEST, "Tham số yêu cầu không hợp lệ. Vui lòng kiểm tra lại.", r.getRequestURI(), null);
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ErrorResponse> missingRoute(Exception e, HttpServletRequest r) {
        return build(HttpStatus.NOT_FOUND, "Không tìm thấy đường dẫn được yêu cầu.", r.getRequestURI(), null);
    }

    @ExceptionHandler(PendingMockExaminerException.class)
    public ResponseEntity<ErrorResponse> pendingMockExaminer(PendingMockExaminerException e, HttpServletRequest r) {
        return build(HttpStatus.CONFLICT, e.getMessage(), r.getRequestURI(), null);
    }

    /** A body that is not valid JSON, or has a value of the wrong kind (an unknown category, say): the sender's mistake, not ours. */
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> unreadable(org.springframework.http.converter.HttpMessageNotReadableException e,
                                                    HttpServletRequest r) {
        return build(HttpStatus.BAD_REQUEST, "Dữ liệu gửi lên không đọc được hoặc có giá trị không hợp lệ.", r.getRequestURI(), null);
    }

    @ExceptionHandler(AttemptExpiredException.class)
    public ResponseEntity<ErrorResponse> expired(AttemptExpiredException e, HttpServletRequest r) {
        return build(HttpStatus.CONFLICT, e.getMessage(), r.getRequestURI(), null, "ATTEMPT_EXPIRED");
    }

    @ExceptionHandler(PlacementLimitReachedException.class)
    public ResponseEntity<ErrorResponse> placementLimitReached(PlacementLimitReachedException e, HttpServletRequest r) {
        return build(HttpStatus.TOO_MANY_REQUESTS, e.getMessage(), r.getRequestURI(), null, "PLACEMENT_LIMIT_REACHED");
    }

    @ExceptionHandler(com.ieltspath.assessment.domain.exception.MockLimitReachedException.class)
    public ResponseEntity<ErrorResponse> mockLimitReached(com.ieltspath.assessment.domain.exception.MockLimitReachedException e,
                                                          HttpServletRequest r) {
        return build(HttpStatus.TOO_MANY_REQUESTS, e.getMessage(), r.getRequestURI(), null, "MOCK_LIMIT_REACHED");
    }

    @ExceptionHandler(com.ieltspath.assessment.domain.exception.AttemptNotRebuildableException.class)
    public ResponseEntity<ErrorResponse> notRebuildable(
            com.ieltspath.assessment.domain.exception.AttemptNotRebuildableException e, HttpServletRequest r) {
        return build(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage(), r.getRequestURI(), null, "ATTEMPT_NOT_REBUILDABLE");
    }

    @ExceptionHandler(PackageNotAttemptableException.class)
    public ResponseEntity<ErrorResponse> notAttemptable(PackageNotAttemptableException e, HttpServletRequest r) {
        return build(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage(), r.getRequestURI(), null,
                "PACKAGE_NOT_ATTEMPTABLE");
    }

    @ExceptionHandler(UnknownErrorCodeException.class)
    public ResponseEntity<ErrorResponse> unknownErrorCode(UnknownErrorCodeException e, HttpServletRequest r) {
        return build(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage(), r.getRequestURI(), null, "UNKNOWN_ERROR_CODE");
    }

    @ExceptionHandler(ChecklistIncompleteException.class)
    public ResponseEntity<ErrorResponse> checklistIncomplete(ChecklistIncompleteException e, HttpServletRequest r) {
        return build(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage(), r.getRequestURI(),
                Map.of("expectedCodes", String.join(",", e.getExpectedCodes())), "CHECKLIST_INCOMPLETE");
    }

    @ExceptionHandler(ContentUnavailableException.class)
    public ResponseEntity<ErrorResponse> contentUnavailable(ContentUnavailableException e, HttpServletRequest r) {
        return build(HttpStatus.SERVICE_UNAVAILABLE,
                "Dịch vụ nội dung tạm thời không khả dụng. Vui lòng thử lại sau.",
                r.getRequestURI(), null, "CONTENT_UNAVAILABLE");
    }

    @ExceptionHandler({RevisionConflictException.class, OptimisticLockException.class,
            org.springframework.orm.ObjectOptimisticLockingFailureException.class})
    public ResponseEntity<ErrorResponse> conflict(Exception e, HttpServletRequest r) {
        return build(HttpStatus.CONFLICT, "Bài thi đã được cập nhật bởi một yêu cầu khác. Vui lòng tải lại và thử lại.",
                r.getRequestURI(), null);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorResponse> integrity(DataIntegrityViolationException e, HttpServletRequest r) {
        return build(HttpStatus.CONFLICT, "Yêu cầu xung đột với dữ liệu hiện có. Vui lòng kiểm tra lại.",
                r.getRequestURI(), null);
    }

    @ExceptionHandler(AssessmentAccessDeniedException.class)
    public ResponseEntity<ErrorResponse> denied(AssessmentAccessDeniedException e, HttpServletRequest r) {
        return build(HttpStatus.FORBIDDEN, "Bạn không có quyền truy cập tài nguyên này.", r.getRequestURI(), null);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> validation(MethodArgumentNotValidException e, HttpServletRequest r) {
        Map<String, String> details = new HashMap<>();
        for (FieldError f : e.getBindingResult().getFieldErrors()) details.put(f.getField(), f.getDefaultMessage());
        return build(HttpStatus.BAD_REQUEST, "Dữ liệu gửi lên không hợp lệ.", r.getRequestURI(), details);
    }

    @ExceptionHandler(org.springframework.web.client.RestClientException.class)
    public ResponseEntity<ErrorResponse> dependencyUnavailable(org.springframework.web.client.RestClientException e, HttpServletRequest r) {
        return build(HttpStatus.SERVICE_UNAVAILABLE, "Dịch vụ liên quan tạm thời không khả dụng. Vui lòng thử lại sau.",
                r.getRequestURI(), null);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> securityDenied(AccessDeniedException e, HttpServletRequest r) {
        return build(HttpStatus.FORBIDDEN, "Bạn không có quyền thực hiện thao tác này.", r.getRequestURI(), null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> methodNotAllowed(HttpRequestMethodNotSupportedException e, HttpServletRequest r) {
        return build(HttpStatus.METHOD_NOT_ALLOWED, "Phương thức yêu cầu không được hỗ trợ.", r.getRequestURI(), null);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorResponse> responseStatus(ResponseStatusException e, HttpServletRequest r) {
        HttpStatusCode status = e.getStatusCode();
        HttpStatus knownStatus = HttpStatus.resolve(status.value());
        String error = knownStatus == null ? "Request failed" : knownStatus.getReasonPhrase();
        String reason = e.getReason();
        String raw = reason == null ? error : reason;
        String userMessage = VietnameseErrorMessages.userFacing(status.value(), raw);
        if (!userMessage.equals(raw)) {
            log.warn("Replaced non-Vietnamese ResponseStatusException message (status={}): {}", status.value(), raw);
        }
        return ResponseEntity.status(status).body(new ErrorResponse(LocalDateTime.now(), status.value(), error,
                userMessage, r.getRequestURI(), null, reason));
    }

    @ExceptionHandler(com.ieltspath.search.InvalidSearchException.class)
    public ResponseEntity<ErrorResponse> invalidSearch(com.ieltspath.search.InvalidSearchException e, HttpServletRequest r) {
        return build(HttpStatus.BAD_REQUEST, e.getMessage(), r.getRequestURI(), Map.of("code", e.code()), e.code());
    }

    @ExceptionHandler(org.springframework.validation.BindException.class)
    public ResponseEntity<ErrorResponse> queryBinding(org.springframework.validation.BindException e, HttpServletRequest r) {
        return build(HttpStatus.BAD_REQUEST, "Bộ lọc tìm kiếm không hợp lệ. Vui lòng kiểm tra ngày và số bản ghi.",
                r.getRequestURI(), null, "INVALID_FILTER");
    }

    @ExceptionHandler(com.ieltspath.assessment.application.exception.StaffDirectoryUnavailableException.class)
    public ResponseEntity<ErrorResponse> directoryUnavailable(Exception e, HttpServletRequest r) {
        return build(HttpStatus.SERVICE_UNAVAILABLE, "Danh sách tên giáo viên đang được đồng bộ. Vui lòng thử lại sau.",
                r.getRequestURI(), null, "STAFF_DIRECTORY_UNAVAILABLE");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> generic(Exception e, HttpServletRequest r) {
        log.error("Unhandled exception: method={} path={}", r.getMethod(), r.getRequestURI(), e);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "Hệ thống gặp lỗi nội bộ, vui lòng thử lại sau.",
                r.getRequestURI(), null);
    }

    private ResponseEntity<ErrorResponse> build(HttpStatus s, String m, String p, Map<String, String> d) {
        return build(s, m, p, d, null);
    }

    private ResponseEntity<ErrorResponse> build(HttpStatus s, String m, String p, Map<String, String> d, String code) {
        String userMessage = VietnameseErrorMessages.userFacing(s.value(), m);
        if (!userMessage.equals(m)) {
            log.warn("Replaced non-Vietnamese error message (status={}, code={}): {}", s.value(), code, m);
        }
        return ResponseEntity.status(s)
                .body(new ErrorResponse(LocalDateTime.now(), s.value(), s.getReasonPhrase(), userMessage, p, d, code));
    }
}
