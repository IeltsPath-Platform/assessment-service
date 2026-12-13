package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.ieltspath.assessment.application.command.*;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.service.HumanReviewService;
import com.ieltspath.assessment.domain.vo.*;
import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.events.assessment.EssayGradingCompletedV1;
import com.ieltspath.events.assessment.SpeakingGradingCompletedV1;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties = "assessment.placement.speaking-grading.enabled=true")
class PlacementExaminerFallbackIntegrationTest extends ExaminerIntegrationSupport {
    @Autowired PlacementGradingService grading;
    @Autowired PlacementSpeakingGradeStore speakingGrades;
    @Autowired HumanReviewService reviews;
    @Autowired com.ieltspath.assessment.infrastructure.scheduler.PlacementSpeakingTimeoutScheduler timeoutScheduler;
    @Autowired SaveAttemptResponseUseCase answers;
    @Autowired com.ieltspath.assessment.application.port.SpeakingRecordingStore recordingStore;
    @MockitoBean ObjectStorage storage;

    @ParameterizedTest @org.junit.jupiter.params.provider.EnumSource(value=PlacementPool.class, names={"BAND_3_5","BAND_5_9"})
    void failedWritingPublishesTemporaryResultThenWeightedCappedTeacherResult(PlacementPool pool) throws Exception {
        Exam exam = exam(2, false, true, pool);
        learningResults.apply(UUID.randomUUID(), new EssayGradingCompletedV1.Data(exam.attempt(), learner, List.of(
                new EssayGradingCompletedV1.Item(exam.essays().getFirst(), "GRADED", new BigDecimal("3.0"), "AI comment", List.of(), List.of(), null, null),
                new EssayGradingCompletedV1.Item(exam.essays().getLast(), "FAILED", null, null, List.of(), List.of(), null, "NOT_CONFIGURED"))));
        JsonNode first = result(exam.attempt());
        assertEquals(List.of("WRITING"), json.convertValue(first.path("pendingExaminerSkills"), List.class));
        assertTrue(first.path("partial").asBoolean());
        assertEquals(1, first.path("skills").size());
        assertEquals(1, jobs(exam.attempt(), "WRITING").size());
        finish(jobs(exam.attempt(), "WRITING").getFirst(), "WRITING", "7.5");
        JsonNode last = result(exam.attempt());
        assertEquals(pool==PlacementPool.BAND_3_5 ? 5.0 : 7.5, last.path("overallBand").asDouble());
        assertFalse(last.path("partial").asBoolean());
        assertTrue(last.path("pendingExaminerSkills").isEmpty());
        assertEquals(first.path("completedAt"), last.path("completedAt"));
        assertEquals("Nhận xét giáo viên.", last.path("sections").get(1).path("essays").get(1).path("feedback").path("summary").asText());
        assertEquals("taskResponse", last.path("sections").get(1).path("essays").get(1).path("feedback").path("criteria").get(0).path("code").asText());
        // The examiner's essay comes back with what they marked on it; the essay the AI graded carries none.
        assertEquals("A considered essay about public transport.", last.path("sections").get(1).path("essays").get(1).path("examiner").path("essayText").asText());
        assertTrue(last.path("sections").get(1).path("essays").get(0).path("examiner").isMissingNode());
        assertEquals("HUMAN", jdbc.queryForObject("SELECT s.grading_source FROM skill_scores s JOIN assessment_results r ON r.id=s.result_id WHERE r.attempt_id=? AND r.result_version=2 AND s.skill='WRITING'", String.class, exam.attempt()));
        assertEquals(pool==PlacementPool.BAND_3_5 ? 5.0 : 6.0, jdbc.queryForObject("SELECT s.band FROM skill_scores s JOIN assessment_results r ON r.id=s.result_id WHERE r.attempt_id=? AND r.result_version=2 AND s.skill='WRITING'", Double.class, exam.attempt()));
        assertEquals(2, versions(exam.attempt()));
        assertFalse(grading.completeIfGraded(exam.attempt()));
        assertEquals(2, versions(exam.attempt()));
        assertEquals(2, count("SELECT count(*) FROM outbox_events WHERE event_type='AssessmentCompleted.v2' AND aggregate_id IN (SELECT id::text FROM assessment_results WHERE attempt_id=?)", exam.attempt()));
        // The version waiting for the examiner is partial and the complete one is not, so the learner hears once.
        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE event_type='AssessmentCompleted.v2' AND payload::jsonb->'data'->>'partial'='true' AND aggregate_id IN (SELECT id::text FROM assessment_results WHERE attempt_id=? AND result_version=1)", exam.attempt()));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type='AssessmentCompleted.v2' AND payload::jsonb->'data'->'partial' IS NOT NULL AND aggregate_id IN (SELECT id::text FROM assessment_results WHERE attempt_id=? AND result_version=2)", exam.attempt()));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.grading-completed.v1' AND aggregate_id IN (SELECT j.id::text FROM test_examiner_reviews t JOIN grading_jobs j ON j.human_review_submission_id=t.review_submission_id WHERE t.attempt_id=?)", exam.attempt()));
    }

    @Test void eachWholeSkillPublishesOnceWithoutLosingTheOtherTeachersBand() throws Exception {
        Exam exam = exam(2, true, true, PlacementPool.BAND_5_9);
        learningFails(exam.attempt(), "DAILY_LIMIT_REACHED");
        speakingFails(exam.attempt(), "TIMEOUT");
        assertEquals(1, versions(exam.attempt()));
        String completedAt = result(exam.attempt()).path("completedAt").asText();
        List<UUID> writing = jobs(exam.attempt(), "WRITING");
        assertEquals(2, writing.size());
        finish(writing.getFirst(), "WRITING", "6.0");
        assertEquals(1, versions(exam.attempt()));
        finish(jobs(exam.attempt(), "SPEAKING").getFirst(), "SPEAKING", "7.0");
        assertEquals(2, versions(exam.attempt()));
        finish(writing.getLast(), "WRITING", "6.0");
        JsonNode last = result(exam.attempt());
        assertEquals(3, versions(exam.attempt()));
        assertEquals(7.5, last.path("overallBand").asDouble());
        assertEquals(3, last.path("skills").size());
        assertEquals(completedAt, last.path("completedAt").asText());
        assertEquals("Nhận xét giáo viên.", last.path("speakingFeedback").path("summary").asText());
        assertEquals(4, last.path("speakingFeedback").path("criteria").size());
        assertFalse(last.path("speakingFeedback").path("examiner").isMissingNode());
        // One question per recorded answer, and never the storage key of the recording.
        assertEquals(1, last.path("speakingFeedback").path("examiner").path("questions").size());
        assertFalse(last.path("speakingFeedback").toString().contains("objectKey"));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.human-review-completed.v1' AND payload::text LIKE ?", "%" + learner + "%"));
    }

    @ParameterizedTest @ValueSource(strings = {"NOT_CONFIGURED", "SPEECH_FAILED", "RUBRIC_UNAVAILABLE", "TRANSCRIPT_TOO_LONG", "LLM_FAILED", "GRADING_FAILED", "INVALID_RESULT", "TIMEOUT"})
    void technicalSpeakingFailureCreatesOwnedPlayableReview(String code) throws Exception {
        Exam exam = exam(0, true, true, PlacementPool.BAND_5_9);
        speakingFails(exam.attempt(), code);
        List<UUID> jobs = jobs(exam.attempt(), "SPEAKING");
        assertEquals(1, jobs.size());
        assertEquals(1, result(exam.attempt()).path("pendingExaminerSkills").size());
        jdbc.update("UPDATE learner_submissions SET submitted_at=now()-interval '91 days' WHERE user_id=? AND skill='SPEAKING'",learner);
        assertTrue(recordingStore.findExpired(Instant.now().minusSeconds(90L*86400),100).stream().noneMatch(r -> r.userId().equals(learner)));
        claim(jobs.getFirst());
        when(storage.signedDownloadUrl(any(), any(), any(Duration.class))).thenReturn("https://signed.example/take");
        mvc.perform(get("/api/assessments/grading-jobs/{id}/recordings/0/url", jobs.getFirst()).with(user(examiner.toString()).roles("EXAMINER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").value("https://signed.example/take"));
        mvc.perform(get("/api/assessments/grading-jobs/{id}/recordings/0/url", jobs.getFirst()).with(user(UUID.randomUUID().toString()).roles("EXAMINER")))
                .andExpect(status().isForbidden());
        assertEquals(1, count("SELECT count(*) FROM human_review_submissions WHERE learner_id=? AND source='TEST' AND jsonb_array_length(recordings)=1", learner));
    }

    @Test void learnerHearsTheirOwnAnswerAgainOnceTheExaminerFinished() throws Exception {
        Exam exam = exam(0, true, true, PlacementPool.BAND_5_9);
        speakingFails(exam.attempt(), "TIMEOUT");
        String url = "/api/assessments/attempts/{id}/placement-result/recordings/{index}/url";
        mvc.perform(get(url, exam.attempt(), 0).with(user(learner.toString()).roles("CUSTOMER"))).andExpect(status().isNotFound());
        finish(jobs(exam.attempt(), "SPEAKING").getFirst(), "SPEAKING", "6.0");
        when(storage.signedDownloadUrl(any(), any(), any(Duration.class))).thenReturn("https://signed.example/mine");
        mvc.perform(get(url, exam.attempt(), 0).with(user(learner.toString()).roles("CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").value("https://signed.example/mine"));
        mvc.perform(get(url, exam.attempt(), 0).with(user(UUID.randomUUID().toString()).roles("CUSTOMER"))).andExpect(status().isNotFound());
        mvc.perform(get(url, exam.attempt(), 3).with(user(learner.toString()).roles("CUSTOMER"))).andExpect(status().isNotFound());
        when(storage.exists(any(), any())).thenReturn(false);
        mvc.perform(get(url, exam.attempt(), 0).with(user(learner.toString()).roles("CUSTOMER"))).andExpect(status().isNotFound());
    }

    @ParameterizedTest @ValueSource(strings = {"RECORDING_UNAVAILABLE", "NO_SPEECH"})
    void unplayableOrSilentSpeakingDoesNotCreateExaminerWork(String code) throws Exception {
        Exam exam = exam(0, true, true, PlacementPool.BAND_5_9);
        speakingFails(exam.attempt(), code);
        assertTrue(jobs(exam.attempt(), "SPEAKING").isEmpty());
        assertTrue(result(exam.attempt()).path("pendingExaminerSkills").isEmpty());
        assertEquals(1, result(exam.attempt()).path("skills").size());
    }

    @Test void omittedEssaysAndRecordingsDoNotCreateReviews() throws Exception {
        Exam exam = exam(2, true, false, PlacementPool.BAND_5_9);
        assertTrue(jobs(exam.attempt(), "WRITING").isEmpty());
        assertTrue(jobs(exam.attempt(), "SPEAKING").isEmpty());
        assertTrue(result(exam.attempt()).path("pendingExaminerSkills").isEmpty());
    }

    @Test void explicitlyBlankEssayScoresZeroWithoutExaminerWork() throws Exception {
        Exam exam=exam(1,false,true,PlacementPool.BAND_5_9,"   ");
        learningFails(exam.attempt(),"GRADING_FAILED");
        assertTrue(jobs(exam.attempt(),"WRITING").isEmpty());
        JsonNode report=result(exam.attempt());
        assertFalse(report.path("partial").asBoolean());
        assertEquals(0.0,report.path("sections").get(1).path("essays").get(0).path("band").asDouble());
        assertFalse(report.path("sections").get(1).path("essays").get(0).path("submitted").asBoolean());
        assertEquals(0,count("SELECT count(*) FROM outbox_events WHERE event_type=? AND payload::text LIKE ?",
                com.ieltspath.events.assessment.EssayGradingRequestedV1.EVENT_TYPE,"%"+exam.attempt()+"%"));
    }

    @Test void whitespaceOnlyEssaysOfAnyKindAreNeverHandedToLearning() throws Exception {
        Exam exam=exam(2,false,true,PlacementPool.BAND_5_9);
        jdbc.update("UPDATE learner_submissions SET text_payload=? WHERE attempt_item_id=?"," \n\t \r\n ",exam.essays().getFirst());
        Map<UUID,UUID> found=essayJobs.submittedEssays(exam.essays());
        assertEquals(Set.of(exam.essays().getLast()),found.keySet());
        // Still a hand-in, so a saved draft is not graded in its place.
        assertEquals(new HashSet<>(exam.essays()),essayJobs.itemsWithEssayHandIn(exam.essays()));
    }

    @Test void speakingQuestionComesFromTheFrozenItemNotFromTheLearnersPromptSnapshot() throws Exception {
        Exam exam=exam(0,true,true,PlacementPool.BAND_5_9);
        jdbc.update("UPDATE learner_submissions SET prompt_snapshot=CAST(? AS JSONB) WHERE user_id=? AND skill='SPEAKING'",
                "{\"stem\":\"A question the learner wrote\"}",learner);
        var recordings=speakingGrades.recordings(exam.attempt(),learner);
        assertEquals(1,recordings.size());
        assertEquals("Describe your city",recordings.getFirst().question());
    }

    @Test void overdueSpeakingIsTimedOutPerAttemptAndOnlyThenGraded() throws Exception {
        Exam overdue=exam(0,true,true,PlacementPool.BAND_5_9);
        Exam waiting=exam(0,true,true,PlacementPool.BAND_5_9);
        jdbc.update("UPDATE placement_speaking_grades SET deadline_at=now()-interval '1 minute' WHERE attempt_id=?",overdue.attempt());
        assertEquals(List.of(overdue.attempt()),speakingGrades.expiredPending(Instant.now(),50));
        timeoutScheduler.expire();
        assertEquals("FAILED",jdbc.queryForObject("SELECT status FROM placement_speaking_grades WHERE attempt_id=?",String.class,overdue.attempt()));
        assertEquals("TIMEOUT",jdbc.queryForObject("SELECT failure_code FROM placement_speaking_grades WHERE attempt_id=?",String.class,overdue.attempt()));
        assertEquals(1,versions(overdue.attempt()));
        assertEquals("PENDING",jdbc.queryForObject("SELECT status FROM placement_speaking_grades WHERE attempt_id=?",String.class,waiting.attempt()));
        assertEquals(0,versions(waiting.attempt()));
        assertFalse(speakingGrades.expiredPending(Instant.now(),50).contains(overdue.attempt()));
        timeoutScheduler.expire();
        assertEquals(1,versions(overdue.attempt()));
    }

    @Test void fallbackUsesTheSubmissionFrozenInTheJobEvenWhenANewerAnswerExists() throws Exception {
        Exam exam=exam(1,false,true,PlacementPool.BAND_5_9);
        UUID item=exam.essays().getFirst();
        UUID frozen=jdbc.queryForObject("SELECT submission_id FROM grading_jobs WHERE idempotency_key=?",UUID.class,"gate-essay:"+item+":ai");
        // The attempt is already handed in, so a later answer is refused and never reaches the examiner.
        assertThrows(com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException.class, () ->
                submissions.execute(new CreateLearnerSubmissionCommand(learner,item,"{}",Skill.WRITING,"A later answer must not replace the submitted work.",null,"late-"+item)));
        learningFails(exam.attempt(),"NOT_CONFIGURED");
        assertEquals(frozen,jdbc.queryForObject("SELECT h.source_submission_id FROM human_review_submissions h JOIN test_examiner_reviews t ON t.review_submission_id=h.id WHERE t.attempt_id=?",UUID.class,exam.attempt()));
        assertEquals("A considered essay about public transport.",jdbc.queryForObject("SELECT h.essay_text FROM human_review_submissions h JOIN test_examiner_reviews t ON t.review_submission_id=h.id WHERE t.attempt_id=?",String.class,exam.attempt()));
    }

    @Test void concurrentWritingCompletionPublishesOneVersion() throws Exception {
        Exam exam=exam(2,false,true,PlacementPool.BAND_5_9);
        learningFails(exam.attempt(),"NOT_CONFIGURED");
        List<UUID> jobs=jobs(exam.attempt(),"WRITING");
        for(UUID job:jobs) claim(job);
        var ready=new java.util.concurrent.CountDownLatch(2);
        var go=new java.util.concurrent.CountDownLatch(1);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var work=jobs.stream().map(job -> pool.submit(() -> {
                ready.countDown();
                try { assertTrue(go.await(10,java.util.concurrent.TimeUnit.SECONDS)); }
                catch(InterruptedException e) { throw new RuntimeException(e); }
                reviews.complete(job,examiner,command("WRITING","6.0"));
            })).toList();
            assertTrue(ready.await(10,java.util.concurrent.TimeUnit.SECONDS));
            go.countDown();
            for(var future:work) future.get(20,java.util.concurrent.TimeUnit.SECONDS);
        }
        assertEquals(2,versions(exam.attempt()));
        assertFalse(grading.completeIfGraded(exam.attempt()));
    }

    private Exam exam(int essays, boolean speaking, boolean send, PlacementPool pool) {
        return exam(essays,speaking,send,pool,"A considered essay about public transport.");
    }
    private Exam exam(int essays, boolean speaking, boolean send, PlacementPool pool, String essayText) {
        UUID version = UUID.randomUUID();
        List<ContentPackageProvider.Section> sections = new ArrayList<>();
        sections.add(new ContentPackageProvider.Section(UUID.randomUUID(),"Reading","READING","Read",0,null,null,
                List.of(new ContentPackageProvider.Item(UUID.randomUUID(),1,"Choose A",List.of(new ContentPackageProvider.Option("A","Correct",1)),Map.of("type","CHOICE","correct","A"),"",BigDecimal.ONE,List.of()))));
        if (essays > 0) {
            List<ContentPackageProvider.Item> items = new ArrayList<>();
            for (int i=0;i<essays;i++) items.add(new ContentPackageProvider.Item(UUID.randomUUID(), i+1, "Discuss transport", List.of(),
                    Map.of("type","ESSAY","task", i==0 ? "TASK_1" : "TASK_2","passBand",5.5,"chartFacts","Bus use increased from 10 to 20."), "", BigDecimal.ONE, List.of()));
            sections.add(new ContentPackageProvider.Section(UUID.randomUUID(), "Writing", "WRITING", "Write", 1, null, null, items));
        }
        if (speaking) sections.add(new ContentPackageProvider.Section(UUID.randomUUID(), "Speaking", "SPEAKING", "Speak", 2, null, null,
                List.of(new ContentPackageProvider.Item(UUID.randomUUID(), 1, "Describe your city", List.of(), Map.of("type","SPEAKING"), "", BigDecimal.ONE, List.of()))));
        when(content.findPackageVersion(version)).thenReturn(Optional.of(new ContentPackageProvider.PackageVersion(version, UUID.randomUUID(), "PLACEMENT_TEST", sections, pool)));
        UUID attempt = start.execute(new StartAssessmentAttemptCommand(learner,version,AttemptMode.STANDARD,AttemptChannel.WEB)).id();
        UUID reading=jdbc.queryForObject("SELECT i.id FROM attempt_items i JOIN attempt_sections s ON s.id=i.attempt_section_id WHERE s.attempt_id=? AND s.section_snapshot->>'skill'='READING'",UUID.class,attempt);
        answers.execute(new SaveAttemptResponseCommand(learner,attempt,reading,"{\"answer\":\"A\"}",1,0));
        List<UUID> writing = jdbc.queryForList("SELECT i.id FROM attempt_items i JOIN attempt_sections s ON s.id=i.attempt_section_id WHERE s.attempt_id=? AND s.section_snapshot->>'skill'='WRITING' ORDER BY i.sort_order", UUID.class, attempt);
        if (send) for(UUID item:writing) submissions.execute(new CreateLearnerSubmissionCommand(learner,item,"{}",Skill.WRITING,essayText,null,"essay-"+item));
        if (send && speaking) {
            when(storage.exists(any(), any())).thenReturn(true);
            UUID item = jdbc.queryForObject("SELECT i.id FROM attempt_items i JOIN attempt_sections s ON s.id=i.attempt_section_id WHERE s.attempt_id=? AND s.section_snapshot->>'skill'='SPEAKING'", UUID.class, attempt);
            submissions.execute(new CreateLearnerSubmissionCommand(learner,item,"{}",Skill.SPEAKING,null,"speaking/"+learner+"/"+item+".wav","speaking-"+item));
        }
        submit.execute(new SubmitAssessmentAttemptCommand(learner,attempt));
        return new Exam(attempt,writing);
    }
    private void speakingFails(UUID attempt,String code) {
        speakingGrades.complete(new SpeakingGradingCompletedV1(UUID.randomUUID(),SpeakingGradingCompletedV1.EVENT_TYPE,Instant.now(),SpeakingGradingCompletedV1.SOURCE,
                new SpeakingGradingCompletedV1.Data(attempt,learner,"FAILED",null,List.of(),null,null,null,code)));
        grading.completeIfGraded(attempt);
    }
    private List<UUID> jobs(UUID attempt,String skill) { return jdbc.queryForList("SELECT j.id FROM test_examiner_reviews t JOIN grading_jobs j ON j.human_review_submission_id=t.review_submission_id WHERE t.attempt_id=? AND t.skill=? ORDER BY t.attempt_item_id", UUID.class,attempt,skill); }
    private int versions(UUID attempt) { return count("SELECT count(*) FROM assessment_results WHERE attempt_id=?",attempt); }
    private JsonNode result(UUID attempt) throws Exception { return json.readTree(mvc.perform(get("/api/assessments/attempts/{id}/placement-result",attempt).with(user(learner.toString()).roles("CUSTOMER"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()); }
    private void claim(UUID job) throws Exception { mvc.perform(post("/api/assessments/grading-jobs/{id}/claim",job).with(user(examiner.toString()).roles("EXAMINER"))).andExpect(status().isOk()); }
    private void finish(UUID job,String skill,String band) throws Exception {
        claim(job);
        reviews.complete(job,examiner,command(skill,band));
    }
    private CompleteHumanReviewCommand command(String skill,String band) {
        BigDecimal value=new BigDecimal(band);
        List<String> codes=skill.equals("SPEAKING") ? List.of("FC","LR","GRA","PR") : List.of("taskResponse","coherence","lexical","grammar");
        return new CompleteHumanReviewCommand(value,codes.stream().map(code -> new CompleteHumanReviewCommand.Criterion(code,value,"Rõ ý.")).toList(),List.of(),List.of(),"Nhận xét giáo viên.");
    }
    private record Exam(UUID attempt,List<UUID> essays) {}
}
