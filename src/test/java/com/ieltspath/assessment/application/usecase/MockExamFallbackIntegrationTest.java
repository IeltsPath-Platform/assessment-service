package com.ieltspath.assessment.application.usecase;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.fasterxml.jackson.databind.JsonNode;
import com.ieltspath.assessment.application.command.CompleteHumanReviewCommand;
import com.ieltspath.assessment.application.service.HumanReviewService;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.infrastructure.client.AccessHumanGradingCreditClient;
import com.ieltspath.assessment.infrastructure.client.AccessLearnerEntitlementClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MockExamFallbackIntegrationTest extends ExaminerIntegrationSupport {
    @Autowired MockExamAiGrading grading;
    @Autowired HumanReviewService reviews;
    @Autowired AssessmentAttemptRepository attempts;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean AccessHumanGradingCreditClient credits;
    @MockitoBean AccessLearnerEntitlementClient entitlement;
    @MockitoBean com.ieltspath.commonstorage.ObjectStorage storage;

    @Test void recoverableEssayKeepsFeeAndSlotAndTeacherUpdatesTheResultWithoutAnotherLearningEvent() throws Exception {
        UUID attempt=exam(true,null);
        assertTrue(grading.completeIfGraded(attempt));
        JsonNode first=result(attempt);
        assertTrue(first.path("partial").asBoolean());
        assertFalse(first.path("refundable").asBoolean());
        assertEquals(List.of("WRITING"),json.convertValue(first.path("pendingExaminerSkills"),List.class));
        assertEquals(1,jobs(attempt,"WRITING").size());
        assertFalse(grading.completeIfGraded(attempt), "a duplicate callback does not create more reviews or results");
        assertEquals(1,count("SELECT count(*) FROM human_review_submissions h JOIN mock_examiner_reviews m ON m.review_submission_id=h.id JOIN learner_submissions s ON s.id=h.source_submission_id WHERE m.attempt_id=? AND h.source='MOCK' AND s.user_id=?",attempt,learner));
        assertFalse(event(attempt).path("data").path("partial").asBoolean());
        assertEquals(1,attempts.countMockAttemptsSince(learner,Instant.now().minusSeconds(86400)));
        assertTrue(attempts.earliestMockAttemptSince(learner,Instant.now().minusSeconds(86400)).isPresent());
        assertEquals(0,count("SELECT count(*) FROM mock_examiner_credit_intents WHERE attempt_id=?",attempt));
        assertEquals(0,count("SELECT count(*) FROM mock_examiner_reviews WHERE attempt_id=? AND credit_key IS NOT NULL",attempt));
        finish(jobs(attempt,"WRITING").getFirst(),"WRITING","7.5");
        JsonNode last=result(attempt);
        assertFalse(last.path("partial").asBoolean());
        assertFalse(last.path("refundable").asBoolean());
        assertTrue(last.path("pendingExaminerSkills").isEmpty());
        assertEquals(6.0,last.path("overallBand").asDouble());
        assertEquals("Nhận xét giáo viên.",last.path("sections").get(2).path("essays").get(1).path("feedback").path("summary").asText());
        assertTrue(last.path("pendingExaminerSkills").isEmpty());
        assertEquals(2,count("SELECT count(*) FROM assessment_results WHERE attempt_id=?",attempt));
        assertEquals(1,eventCount(attempt));
        verifyNoInteractions(credits);
    }

    @Test void technicalSpeakingFailureCreatesOneReviewAndReturnsTeacherCriteria() throws Exception {
        UUID attempt=exam(false,"SPEECH_FAILED");
        grading.completeIfGraded(attempt);
        assertEquals(1,jobs(attempt,"SPEAKING").size());
        assertFalse(result(attempt).path("refundable").asBoolean());
        assertFalse(event(attempt).path("data").path("partial").asBoolean());
        assertEquals(1,count("SELECT count(*) FROM human_review_submissions WHERE learner_id=? AND source='MOCK' AND jsonb_array_length(recordings)=1",learner));
        finish(jobs(attempt,"SPEAKING").getFirst(),"SPEAKING","7.0");
        JsonNode last=result(attempt);
        assertEquals("Nhận xét giáo viên.",last.path("speakingFeedback").path("summary").asText());
        assertEquals(4,last.path("speakingFeedback").path("criteria").size());
        assertFalse(last.path("partial").asBoolean());
        assertEquals(1,eventCount(attempt));
        // The owner gets the recorded questions and can hear the answer again; another learner gets nothing.
        assertEquals(1,last.path("speakingFeedback").path("examiner").path("questions").size());
        org.mockito.Mockito.when(storage.exists(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any())).thenReturn(true);
        org.mockito.Mockito.when(storage.signedDownloadUrl(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(java.time.Duration.class))).thenReturn("https://signed.example/mine");
        // The submission history lists the owner's mock exam and nobody else's.
        String history="/api/assessments/attempts/mock/history";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(history)
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(learner.toString()).roles("CUSTOMER")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items.length()").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].attemptId").value(attempt.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].graded").value(true));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(history)
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(UUID.randomUUID().toString()).roles("CUSTOMER")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items.length()").value(0));
        String url="/api/assessments/attempts/{id}/mock-result/recordings/{index}/url";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url,attempt,0)
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(learner.toString()).roles("CUSTOMER")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url,attempt,0)
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(UUID.randomUUID().toString()).roles("CUSTOMER")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void unavailableRecordingRefundsAndReleasesSlotEvenWhenWritingCanBeReviewed(boolean writingFailed) throws Exception {
        UUID attempt=exam(writingFailed,"RECORDING_UNAVAILABLE");
        grading.completeIfGraded(attempt);
        assertTrue(result(attempt).path("refundable").asBoolean());
        assertTrue(event(attempt).path("data").path("partial").asBoolean());
        assertEquals(0,attempts.countMockAttemptsSince(learner,Instant.now().minusSeconds(86400)));
        assertTrue(attempts.earliestMockAttemptSince(learner,Instant.now().minusSeconds(86400)).isEmpty());
        assertTrue(jobs(attempt,"SPEAKING").isEmpty());
        assertEquals(writingFailed?1:0,jobs(attempt,"WRITING").size());
        if(writingFailed) {
            finish(jobs(attempt,"WRITING").getFirst(),"WRITING","7.5");
            assertTrue(result(attempt).path("refundable").asBoolean());
            assertTrue(result(attempt).path("partial").asBoolean());
        }
    }

    @Test void silenceIsZeroWithoutReviewRefundOrReleasedSlot() throws Exception {
        UUID attempt=exam(false,"NO_SPEECH");
        grading.completeIfGraded(attempt);
        JsonNode result=result(attempt);
        assertFalse(result.path("partial").asBoolean());
        assertFalse(result.path("refundable").asBoolean());
        assertFalse(event(attempt).path("data").path("partial").asBoolean());
        assertEquals(0.0,jdbc.queryForObject("SELECT s.band FROM skill_scores s JOIN assessment_results r ON r.id=s.result_id WHERE r.attempt_id=? AND s.skill='SPEAKING'",Double.class,attempt));
        assertTrue(jobs(attempt,"SPEAKING").isEmpty());
        assertEquals(1,attempts.countMockAttemptsSince(learner,Instant.now().minusSeconds(86400)));
    }

    @Test void blankEssayIsZeroAndDoesNotCreateUnnecessaryExaminerWork() throws Exception {
        UUID attempt=exam(true,null);
        jdbc.update("UPDATE learner_submissions SET text_payload='   ' WHERE id IN (SELECT j.submission_id FROM grading_jobs j JOIN learner_submissions s ON s.id=j.submission_id JOIN attempt_items i ON i.id=s.attempt_item_id JOIN attempt_sections sec ON sec.id=i.attempt_section_id WHERE sec.attempt_id=? AND j.llm_band IS NULL)",attempt);
        grading.completeIfGraded(attempt);
        assertFalse(result(attempt).path("partial").asBoolean());
        assertFalse(result(attempt).path("refundable").asBoolean());
        assertTrue(jobs(attempt,"WRITING").isEmpty());
    }

    @Test void pendingSystemReviewCannotBeSentAgainOrCancelledAndCostsNoCredit() throws Exception {
        UUID attempt=exam(true,null);
        grading.completeIfGraded(attempt);
        when(entitlement.premium()).thenReturn(true);
        mvc.perform(get("/api/assessments/attempts/{id}/mock-examiner",attempt).with(user(learner.toString()).roles("CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.skills[0].systemSent").value(true))
                .andExpect(jsonPath("$.skills[0].credits").value(0)).andExpect(jsonPath("$.skills[0].cancellable").value(false));
        mvc.perform(post("/api/assessments/attempts/{id}/mock-examiner/WRITING",attempt).with(user(learner.toString()).roles("CUSTOMER"))
                        .contentType("application/json").content(json.writeValueAsString(Map.of("skill","WRITING","examinerId",examiner))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("Phần này đang chờ giáo viên chấm, bạn không cần gửi thêm."));
        mvc.perform(post("/api/assessments/attempts/{id}/mock-examiner/WRITING/cancel",attempt).with(user(learner.toString()).roles("CUSTOMER"))
                        .contentType("application/json").content("{\"skill\":\"WRITING\"}"))
                .andExpect(status().isConflict());
        verifyNoInteractions(credits);
    }

    @Test void essayLeftAsSavedDraftIsSentForAiGrading() {
        UUID attempt=UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_attempts(id,user_id,package_version_id,attempt_type,mode,channel,status,started_at,submitted_at) VALUES(?,?,?,'MOCK','TIMED','WEB','SUBMITTED',now(),now())",attempt,learner,UUID.randomUUID());
        UUID essay=item(section(attempt,"WRITING",3),1,"TASK_2");
        jdbc.update("INSERT INTO attempt_responses(id,attempt_item_id,response_payload) VALUES(?,?,CAST(? AS jsonb))",UUID.randomUUID(),essay,"{\"answer\":\"A draft essay about transport.\"}");

        new TransactionTemplate(transactions).executeWithoutResult(status -> grading.onSubmit(attempts.findById(attempt).orElseThrow()));

        assertEquals(1,count("SELECT count(*) FROM learner_submissions s JOIN grading_jobs j ON j.submission_id=s.id WHERE s.attempt_item_id=? AND j.grading_mode='AI'",essay));
    }

    private UUID exam(boolean writingFailed,String speakingFailure) {
        UUID attempt=UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_attempts(id,user_id,package_version_id,attempt_type,mode,channel,status,started_at,submitted_at) VALUES(?,?,?,'MOCK','TIMED','WEB','SUBMITTED',now(),now())",attempt,learner,UUID.randomUUID());
        UUID result=UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_results(id,attempt_id,result_version,status) VALUES(?,?,1,'DRAFT')",result,attempt);
        for(String skill:List.of("LISTENING","READING")) {
            UUID item=item(section(attempt,skill,skill.equals("LISTENING")?1:2),1,null);
            jdbc.update("INSERT INTO item_results(id,result_id,attempt_item_id,score,max_score,is_correct,feedback_snapshot) VALUES(?,?,?,1,1,true,'{}')",UUID.randomUUID(),result,item);
            jdbc.update("INSERT INTO skill_scores(id,result_id,skill,band,grading_source) VALUES(?,?,?,6.0,'AUTO')",UUID.randomUUID(),result,skill);
        }
        UUID writing=section(attempt,"WRITING",3);
        essay(item(writing,1,"TASK_1"),new BigDecimal("3.0"));
        essay(item(writing,2,"TASK_2"),writingFailed?null:new BigDecimal("7.5"));
        UUID speaking=item(section(attempt,"SPEAKING",4),1,null);
        UUID submission=UUID.randomUUID();
        jdbc.update("INSERT INTO learner_submissions(id,user_id,attempt_item_id,prompt_snapshot,skill,audio_reference,status,submission_key) VALUES(?,?,?,'{}','SPEAKING',?,'SUBMITTED',?)",submission,learner,speaking,"speaking/"+learner+"/"+submission+".wav","recording-"+submission);
        jdbc.update("INSERT INTO placement_speaking_grades(attempt_id,user_id,status,band,feedback,failure_code,deadline_at) VALUES(?,?,?,?,CAST(? AS jsonb),?,now())",attempt,learner,speakingFailure==null?"GRADED":"FAILED",speakingFailure==null?6.0:null,speakingFailure==null?"{\"summary\":\"Spoken clearly\",\"criteria\":[]}":null,speakingFailure);
        return attempt;
    }
    private UUID section(UUID attempt,String skill,int order) {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO attempt_sections(id,attempt_id,content_section_id,sort_order,section_snapshot) VALUES(?,?,?,?,CAST(? AS jsonb))",id,attempt,UUID.randomUUID(),order,"{\"skill\":\""+skill+"\",\"title\":\""+skill+"\"}");
        return id;
    }
    private UUID item(UUID section,int order,String task) {
        UUID id=UUID.randomUUID();
        String answer=task==null?"{\"answerSpec\":{\"type\":\"CHOICE\",\"correct\":\"A\"},\"maxScore\":1}":"{\"answerSpec\":{\"type\":\"ESSAY\",\"task\":\""+task+"\",\"passBand\":5.5},\"maxScore\":1}";
        jdbc.update("INSERT INTO attempt_items(id,attempt_section_id,question_version_id,sort_order,question_snapshot,answer_snapshot,knowledge_snapshot) VALUES(?,?,?,?,'{\"stem\":\"Discuss transport\"}',CAST(? AS jsonb),'[]')",id,section,UUID.randomUUID(),order,answer);
        return id;
    }
    private void essay(UUID item,BigDecimal band) {
        UUID submission=UUID.randomUUID();
        jdbc.update("INSERT INTO learner_submissions(id,user_id,attempt_item_id,prompt_snapshot,skill,text_payload,status,submission_key) VALUES(?,?,?,'{}','WRITING',?,'SUBMITTED',?)",submission,learner,item,"A considered essay about transport.","essay-"+item);
        jdbc.update("INSERT INTO grading_jobs(id,submission_id,user_id,skill,grading_mode,status,point_cost_snapshot,llm_band,idempotency_key) VALUES(?,?,?,'WRITING','AI','COMPLETED',0,?,?)",UUID.randomUUID(),submission,learner,band,"gate-essay:"+item+":ai");
    }
    private List<UUID> jobs(UUID attempt,String skill) { return jdbc.queryForList("SELECT j.id FROM mock_examiner_reviews m JOIN grading_jobs j ON j.human_review_submission_id=m.review_submission_id WHERE m.attempt_id=? AND m.skill=?",UUID.class,attempt,skill); }
    private JsonNode result(UUID attempt) throws Exception { return json.readTree(mvc.perform(get("/api/assessments/attempts/{id}/mock-result",attempt).with(user(learner.toString()).roles("CUSTOMER"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()); }
    private int eventCount(UUID attempt) { return count("SELECT count(*) FROM outbox_events WHERE event_type='AssessmentCompleted.v2' AND aggregate_id IN (SELECT id::text FROM assessment_results WHERE attempt_id=?)",attempt); }
    private JsonNode event(UUID attempt) throws Exception { return json.readTree(jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE event_type='AssessmentCompleted.v2' AND aggregate_id IN (SELECT id::text FROM assessment_results WHERE attempt_id=?)",String.class,attempt)); }
    private void finish(UUID job,String skill,String band) throws Exception {
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim",job).with(user(examiner.toString()).roles("EXAMINER"))).andExpect(status().isOk());
        BigDecimal value=new BigDecimal(band);
        List<String> codes=skill.equals("SPEAKING")?List.of("FC","LR","GRA","PR"):List.of("taskResponse","coherence","lexical","grammar");
        reviews.complete(job,examiner,new CompleteHumanReviewCommand(value,codes.stream().map(c -> new CompleteHumanReviewCommand.Criterion(c,value,"Rõ ý.")).toList(),List.of(),List.of(),"Nhận xét giáo viên."));
    }
}
