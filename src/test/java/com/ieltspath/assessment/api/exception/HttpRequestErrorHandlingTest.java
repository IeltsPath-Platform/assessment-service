package com.ieltspath.assessment.api.exception;

import com.ieltspath.assessment.api.dto.request.StartAssessmentAttemptRequest;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import jakarta.validation.Valid;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class HttpRequestErrorHandlingTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AttemptProbe())
            .setControllerAdvice(handler).build();

    @RestController
    static class AttemptProbe {
        @GetMapping("/api/assessments/attempts/{id}")
        void get(@PathVariable("id") UUID id) {
            throw new AssessmentNotFoundException("Không tìm thấy lượt làm bài thi. Vui lòng kiểm tra lại.");
        }

        @PostMapping("/api/assessments/attempts")
        void start(@Valid @RequestBody StartAssessmentAttemptRequest request) { }

        @GetMapping("/api/assessments/resource")
        void resource() throws NoResourceFoundException {
            throw new NoResourceFoundException(HttpMethod.GET, "/api/assessments/resource");
        }
    }

    @Test
    void missingRouteIsNotAServerFailure() throws Exception {
        mvc.perform(get("/api/assessments/unknown/path"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Không tìm thấy đường dẫn được yêu cầu."));
    }

    @Test
    void missingStaticResourceUsesTheSameNotFoundResponse() throws Exception {
        mvc.perform(get("/api/assessments/resource"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Không tìm thấy đường dẫn được yêu cầu."));
    }

    @Test
    void malformedIdIsBadRequestWithVietnameseMessage() throws Exception {
        mvc.perform(get("/api/assessments/attempts/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Tham số yêu cầu không hợp lệ. Vui lòng kiểm tra lại."));
    }

    @Test
    void unknownEnumAndMalformedJsonAreBadRequests() throws Exception {
        for (String body : new String[] {"{", """
                {"packageVersionId":"%s","mode":"INVALID","channel":"WEB"}
                """.formatted(UUID.randomUUID())}) {
            mvc.perform(post("/api/assessments/attempts").contentType("application/json").content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Dữ liệu gửi lên không đọc được hoặc có giá trị không hợp lệ."));
        }
    }

    @Test
    void absentAttemptReturnsItsVietnameseBusinessMessage() throws Exception {
        mvc.perform(get("/api/assessments/attempts/{id}", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Không tìm thấy lượt làm bài thi. Vui lòng kiểm tra lại."));
    }
}
