package com.ieltspath.assessment.api.controller;
import com.ieltspath.assessment.application.port.*;
import com.ieltspath.assessment.application.usecase.SearchAssessmentUseCase;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.search.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@WebMvcTest(controllers=AssessmentSearchController.class,properties="spring.cloud.config.enabled=false")
@Import(GradingControllerTest.MethodSecurityConfig.class)
class AssessmentSearchControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean CurrentUserProvider user;
    @MockitoBean SearchAssessmentUseCase search;
    @Test void rolesRemainSeparateAndAdministratorsCannotBrowseExaminerWork() throws Exception {
        for(String role:List.of("ADMIN","CUSTOMER","CONTENT_AUTHOR"))
            mvc.perform(get("/api/assessments/grading-jobs/search").with(user("staff").roles(role))).andExpect(status().isForbidden());
        mvc.perform(get("/api/assessments/qa-reviews/queue/search").with(user("staff").roles("EXAMINER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/assessments/admin/examiner-quality/search").with(user("staff").roles("ADMIN"))).andExpect(status().isForbidden());
        verifyNoInteractions(search);
    }
    @Test void queryBindingUsesCurrentPrincipalAndCursorContract() throws Exception {
        UUID id=UUID.randomUUID();when(user.requireUserId()).thenReturn(id);
        when(search.queue(eq(id),eq(AssessmentSearchStore.QueueView.EXAMINER),any(),any(),eq("HUMAN")))
                .thenReturn(new AssessmentSearchStore.QueueResult(new CursorPage<>(List.of(),20,false,null,0L),Map.of("ALL",0L)));
        mvc.perform(get("/api/assessments/grading-jobs/search").param("skill","WRITING").param("includeTotal","true").with(user(id.toString()).roles("EXAMINER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hasMore").value(false)).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/api/assessments/grading-jobs/search").param("size","51").with(user(id.toString()).roles("EXAMINER")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.details.code").value("INVALID_SIZE"));
        mvc.perform(get("/api/assessments/grading-jobs/search").param("skill","INVALID").with(user(id.toString()).roles("EXAMINER")))
                .andExpect(status().isBadRequest());
    }
    @Test void invalidDatesAndReversedRangesReturnBadRequest() throws Exception {
        when(user.requireUserId()).thenReturn(UUID.randomUUID());
        mvc.perform(get("/api/assessments/examiners/me/completed/search").param("from","not-a-date").with(user("examiner").roles("EXAMINER")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/assessments/examiners/me/completed/search").param("from","2026-12-12T00:00:00Z").param("to","2026-12-11T00:00:00Z")
                .with(user("examiner").roles("EXAMINER"))).andExpect(status().isBadRequest());
        verifyNoInteractions(search);
    }
}
