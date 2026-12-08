package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.*;
import com.ieltspath.assessment.domain.repository.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.List;
import java.util.UUID;
import static org.mockito.Mockito.*;

class MockExaminerSystemCreditsTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void closingReviewsRefundsOnlyPaidCreditKeys(boolean paid) {
        MockExaminerStore store=mock(MockExaminerStore.class);
        MockExaminerCreditIntents credits=mock(MockExaminerCreditIntents.class);
        var results=mock(AssessmentResultRepository.class);
        var service=new MockExaminerResultService(store,results,mock(SkillScoreRepository.class),
                mock(ItemResultRepository.class),mock(AttemptItemRepository.class),mock(AttemptSectionRepository.class),
                mock(GateEssayJobStore.class),new ObjectMapper(),credits);
        UUID attempt=UUID.randomUUID(), job=UUID.randomUUID(), key=paid ? UUID.randomUUID() : null;
        when(store.targetsOfJobs(List.of(job))).thenReturn(List.of(new MockExaminerStore.Target(attempt,"WRITING")));
        when(store.reviews(attempt)).thenReturn(List.of(new MockExaminerStore.Review(UUID.randomUUID(),job,
                UUID.randomUUID(),"WRITING","TASK_2",key,"CANCELLED",null,null,null,null,0)));
        service.onJobsClosed(List.of(job));
        if (paid) verify(credits).refundPending(key);
        else verifyNoInteractions(credits);
    }
}
