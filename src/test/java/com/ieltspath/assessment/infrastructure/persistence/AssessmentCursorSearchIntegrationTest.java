package com.ieltspath.assessment.infrastructure.persistence;

import com.ieltspath.assessment.application.port.*;
import com.ieltspath.assessment.application.query.GradingSearchFilter;
import com.ieltspath.assessment.infrastructure.persistence.adapter.*;
import com.ieltspath.events.user.StaffDirectoryChangedV1;
import com.ieltspath.search.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker=true)
class AssessmentCursorSearchIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:15-alpine");
    static JdbcTemplate jdbc;
    static JdbcAssessmentSearchStore search;
    static JdbcStaffDirectoryProjection directory;
    static UUID me;
    @BeforeAll static void setup() {
        var ds=new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
        Flyway.configure().dataSource(ds).load().migrate();jdbc=new JdbcTemplate(ds);
        var named=new NamedParameterJdbcTemplate(ds);
        search=new JdbcAssessmentSearchStore(named,CursorCodec.fromSecret(UUID.randomUUID().toString(),"assessment"));
        directory=new JdbcStaffDirectoryProjection(named);
    }
    @BeforeEach void reset() {
        jdbc.execute("TRUNCATE staff_directory_sync,staff_directory,examiner_qa_reviews,essay_grade_comparisons,human_reviews,grading_jobs,learner_submissions,human_review_submissions,deleted_users CASCADE");me=UUID.randomUUID();
    }
    static SearchRequest request(String q,int size,String cursor,String sort) { return new SearchRequest(q,size,cursor,cursor==null,sort); }
    static GradingSearchFilter filter(String skill,String source,String deadline,String state) {
        return new GradingSearchFilter(skill,List.of("QUEUED","PROCESSING"),source,deadline,state,"",null,null);
    }
    UUID job(String skill,String status,String source,int hours,UUID chosen,UUID assigned,boolean draft) {
        UUID submission=UUID.randomUUID(),id=UUID.randomUUID();
        jdbc.update("INSERT INTO human_review_submissions(id,request_id,learner_id,source_submission_id,source,task,prompt_snapshot,essay_text,rubric_snapshot) VALUES(?,?,?,?,?,'TASK_2','{}','essay','{}')",
                submission,UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),source);
        Instant at=Instant.now().minusSeconds(hours*3600L);
        jdbc.update("INSERT INTO grading_jobs(id,human_review_submission_id,user_id,skill,grading_mode,status,idempotency_key,reason,requested_examiner_id,assigned_examiner_id,claimed_at,requested_at,created_at) VALUES(?,?,?,?,'HUMAN',?,?,'LLM_FAILED',?,?,CURRENT_TIMESTAMP,?,?)",
                id,submission,UUID.randomUUID(),skill,status,id.toString(),chosen,assigned,chosen==null?null:Timestamp.from(at),Timestamp.from(at));
        if(draft) jdbc.update("INSERT INTO human_reviews(id,grading_job_id,status,draft_payload,draft_saved_at) VALUES(?,?,'QUEUED','{}',CURRENT_TIMESTAMP)",UUID.randomUUID(),id);
        return id;
    }
    @Test void filtersCountsAndGlobalOrderPrecedePagingAcrossBothStatuses() {
        UUID late=job("WRITING","PROCESSING","LESSON",60,me,me,false);
        UUID soon=job("WRITING","QUEUED","LESSON",40,me,me,true);
        UUID waiting=job("WRITING","QUEUED","LESSON",10,me,null,false);
        job("SPEAKING","QUEUED","LESSON",80,me,null,false);
        job("WRITING","QUEUED","PRACTICE",80,me,null,false);
        job("WRITING","QUEUED","LESSON",80,UUID.randomUUID(),null,false);
        var f=filter("WRITING","LESSON","","");
        var first=search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",1,null,"DUE_FIRST"),f);
        assertEquals(List.of(late),first.page().content().stream().map(ExaminerQueueStore.QueueEntry::id).toList());
        assertEquals(3,first.page().totalElements());assertEquals(2,first.counts().get("PROCESSING"));assertEquals(1,first.counts().get("QUEUED"));
        assertEquals(1,first.counts().get("DUE_SOON"));assertEquals(1,first.counts().get("OVERDUE"));
        var second=search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",1,first.page().nextCursor(),"DUE_FIRST"),f);
        assertEquals(soon,second.page().content().getFirst().id());assertNull(second.page().totalElements());
        var third=search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",1,second.page().nextCursor(),"DUE_FIRST"),f);
        assertEquals(waiting,third.page().content().getFirst().id());assertFalse(third.page().hasMore());
        assertEquals(soon,search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("#"+soon,1,null,"DUE_FIRST"),f).page().content().getFirst().id());
        assertEquals(2,search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",1,null,"DUE_FIRST"),filter("WRITING","LESSON","","PROCESSING")).page().totalElements());
        assertThrows(InvalidSearchException.class,()->search.queue(UUID.randomUUID(),AssessmentSearchStore.QueueView.EXAMINER,request("",1,first.page().nextCursor(),"DUE_FIRST"),f));
        assertThrows(InvalidSearchException.class,()->search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",1,first.page().nextCursor(),"DUE_LAST"),f));
    }
    @Test void attentionSortFindsProgressBehindALargeWaitingQueueAndContinuesByRank() {
        for(int i=0;i<55;i++) job("WRITING","QUEUED","LESSON",20,me,null,false);
        UUID progress=job("WRITING","PROCESSING","LESSON",2,me,me,false);
        UUID late=job("WRITING","QUEUED","LESSON",60,me,null,false);
        var f=filter("WRITING","","","");
        var first=search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",1,null,"ATTENTION_FIRST"),f).page();
        assertEquals(57,first.totalElements());assertEquals(late,first.content().getFirst().id());
        var second=search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",1,first.nextCursor(),"ATTENTION_FIRST"),f).page();
        assertEquals(progress,second.content().getFirst().id());
        var third=search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",1,second.nextCursor(),"ATTENTION_FIRST"),f).page();
        assertNotEquals(late,third.content().getFirst().id());assertNotEquals(progress,third.content().getFirst().id());
    }
    @Test void keysetSurvivesInsertionBeforeLastKeyAndTreatsWildcardsLiterally() {
        UUID oldest=job("WRITING","QUEUED","LESSON",30,me,null,false);
        UUID next=job("WRITING","QUEUED","LESSON",10,me,null,false);
        var f=filter("WRITING","","","");
        var page=search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",1,null,"DUE_FIRST"),f).page();
        assertEquals(oldest,page.content().getFirst().id());job("WRITING","QUEUED","LESSON",90,me,null,false);
        assertEquals(next,search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",1,page.nextCursor(),"DUE_FIRST"),f).page().content().getFirst().id());
        assertEquals(0,search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("%_",1,null,"DUE_FIRST"),f).page().totalElements());
    }
    @Test void chosenJobsStayPrivateAndPoolClaimsRespectExpiry() {
        job("WRITING","QUEUED","LESSON",80,UUID.randomUUID(),null,false);
        UUID pool=job("WRITING","QUEUED","LESSON",30,null,null,false);
        UUID held=job("WRITING","QUEUED","LESSON",80,null,UUID.randomUUID(),false);
        assertEquals(List.of(pool),search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",20,null,"DUE_FIRST"),filter("","","","")).page().content().stream().map(ExaminerQueueStore.QueueEntry::id).toList());
        jdbc.update("UPDATE grading_jobs SET claimed_at=CURRENT_TIMESTAMP-INTERVAL '49 hours' WHERE id=?",held);
        assertEquals(2,search.queue(me,AssessmentSearchStore.QueueView.EXAMINER,request("",20,null,"DUE_FIRST"),filter("","","","")).page().totalElements());
    }
    @Test void completedIsOwnedAndDateFilteredBeforeKeyset() {
        UUID first=job("WRITING","COMPLETED","LESSON",20,me,me,false);
        UUID second=job("WRITING","COMPLETED","LESSON",10,me,me,false);
        UUID other=job("WRITING","COMPLETED","LESSON",5,UUID.randomUUID(),UUID.randomUUID(),false);
        jdbc.update("UPDATE human_review_submissions SET band=6,criteria='{}',error_codes='{}',feedback='Reviewed',completed_at=CURRENT_TIMESTAMP");
        jdbc.update("UPDATE grading_jobs SET completed_at=requested_at");
        var f=filter("WRITING","LESSON","","");
        var p=search.completed(me,request("",1,null,"COMPLETED_DESC"),f);
        assertEquals(2,p.totalElements());assertEquals(second,p.content().getFirst().jobId());
        assertEquals(first,search.completed(me,request("",1,p.nextCursor(),"COMPLETED_DESC"),f).content().getFirst().jobId());
        assertEquals(0,search.completed(me,request(other.toString(),1,null,"COMPLETED_DESC"),f).totalElements());
        var dated=new GradingSearchFilter("WRITING",List.of("COMPLETED"),"LESSON","","","",Instant.now().minusSeconds(15*3600),Instant.now());
        assertEquals(List.of(second),search.completed(me,request("",20,null,"COMPLETED_DESC"),dated).content().stream().map(ExaminerHistoryStore.Item::jobId).toList());
    }
    UUID review(UUID examiner,int band,int reviewerBand) {
        UUID submission=UUID.randomUUID();
        jdbc.update("INSERT INTO learner_submissions(id,user_id,prompt_snapshot,skill,text_payload,status,submission_key) VALUES(?,?,'{}','WRITING','essay','SUBMITTED',?)",submission,UUID.randomUUID(),submission.toString());
        jdbc.update("INSERT INTO examiner_qa_reviews(submission_id,examiner_id,examiner_band,reviewer_id,reviewer_band,reviewer_criteria) VALUES(?,?,?,?,?,'{}')",submission,examiner,band,UUID.randomUUID(),reviewerBand);
        return submission;
    }
    void name(UUID examiner,String name,long revision,boolean deleted) { directory.apply(new StaffDirectoryChangedV1(UUID.randomUUID(),examiner,name,deleted,revision,Instant.now())); }
    @Test void qualityNamesAreSearchedBeforePagingAndAggregatesSortGlobally() {
        UUID a=UUID.randomUUID(),b=UUID.randomUUID();review(a,7,6);review(b,8,5);review(b,7,5);
        assertThrows(com.ieltspath.assessment.application.exception.StaffDirectoryUnavailableException.class,()->search.quality(me,request("",1,null,"COUNT_DESC")));
        name(a,"Ánh",1,false);name(b,"Đặng Hồng",1,false);
        var page=search.quality(me,request("",1,null,"COUNT_DESC"));
        assertEquals(b,page.content().getFirst().examinerId());assertEquals(2,page.totalElements());
        assertEquals(a,search.quality(me,request("",1,page.nextCursor(),"COUNT_DESC")).content().getFirst().examinerId());
        assertEquals(b,search.quality(me,request("dang hong",1,null,"NAME_ASC")).content().getFirst().examinerId());
        assertEquals(0,search.quality(me,request("%_",1,null,"NAME_ASC")).totalElements());
        assertEquals(b,search.quality(me,request("",1,null,"DIFFERENCE_DESC")).content().getFirst().examinerId());
    }
    @Test void directoryRejectsOldEventsProtectsTombstonesAndLeasesDistinctBatches() {
        UUID examiner=UUID.randomUUID();review(examiner,7,6);name(examiner,"Mới",3,false);name(examiner,"Cũ",2,false);
        assertEquals("Mới",jdbc.queryForObject("SELECT display_name FROM staff_directory WHERE user_id=?",String.class,examiner));
        UUID token=UUID.randomUUID();assertEquals(List.of(examiner),directory.claim(token));assertTrue(directory.claim(UUID.randomUUID()).isEmpty());
        directory.reconcile(token,List.of(examiner),List.of(new StaffDirectoryProjection.Entry(examiner,"Cũ",false,1)),Instant.now());
        name(examiner,null,4,true);name(examiner,"Cũ",3,false);
        assertNull(jdbc.queryForObject("SELECT display_name FROM staff_directory WHERE user_id=?",String.class,examiner));
        assertEquals(0,search.quality(me,request("moi",1,null,"NAME_ASC")).totalElements());
        UUID deleted=UUID.randomUUID();review(deleted,7,6);jdbc.update("INSERT INTO deleted_users(user_id,deleted_at) VALUES(?,CURRENT_TIMESTAMP)",deleted);
        name(deleted,"Không được lộ",1,false);
        assertNull(jdbc.queryForObject("SELECT display_name FROM staff_directory WHERE user_id=?",String.class,deleted));
    }
    @Test void qaExcludesSelfAndScopesMineToReviewer() {
        UUID submission=review(me,7,6),id=UUID.randomUUID(),reviewer=UUID.randomUUID();
        jdbc.update("INSERT INTO essay_grade_comparisons(submission_id,attempt_type,task,examiner_id,examiner_band) VALUES(?,'COURSE_GATE','TASK_2',?,7)",submission,me);
        jdbc.update("INSERT INTO grading_jobs(id,submission_id,user_id,skill,grading_mode,status,idempotency_key,reason,assigned_examiner_id,claimed_at) VALUES(?,?,?,'WRITING','HUMAN','QUEUED',?,'QA_SAMPLE',?,CURRENT_TIMESTAMP)",id,submission,UUID.randomUUID(),id.toString(),reviewer);
        var f=filter("","","","");
        assertEquals(0,search.queue(me,AssessmentSearchStore.QueueView.QA_QUEUE,request("",1,null,"DUE_FIRST"),f).page().totalElements());
        assertEquals(1,search.queue(reviewer,AssessmentSearchStore.QueueView.QA_MINE,request("",1,null,"CLAIMED_ASC"),f).page().totalElements());
        assertEquals(0,search.queue(UUID.randomUUID(),AssessmentSearchStore.QueueView.QA_MINE,request("",1,null,"CLAIMED_ASC"),f).page().totalElements());
    }
    @Test void nameLookupRunsWithoutTransactionAndRejectsAnOuterTransaction() {
        var repository=org.mockito.Mockito.mock(ExaminerQaRepository.class);
        org.mockito.Mockito.when(repository.quality()).thenReturn(List.of(new ExaminerQaRepository.ExaminerQuality(me,1,
                java.math.BigDecimal.ONE,java.math.BigDecimal.ZERO)));
        UserDirectory users=ids->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return Map.of();
        };
        var target=new com.ieltspath.assessment.application.service.ExaminerQaService(repository,users,0);
        var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource());
        var proxyFactory=new org.springframework.aop.framework.ProxyFactory(target);
        proxyFactory.setProxyTargetClass(true);
        proxyFactory.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(manager,
                new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource()));
        var proxy=(com.ieltspath.assessment.application.service.ExaminerQaService)proxyFactory.getProxy();
        assertNull(proxy.qualityWithNames().getFirst().examinerName());
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->
                assertThrows(org.springframework.transaction.IllegalTransactionStateException.class,proxy::qualityWithNames));
    }
    @Test void deletionBeforeFirstDirectoryEventWinsEvenAgainstAnInFlightStaleSnapshot() throws Exception {
        UUID examiner=UUID.randomUUID();review(examiner,7,6);
        var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource());
        var store=new JdbcDeletedUserStore(jdbc);
        var inFlight=new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Void>>();
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
            store.recordDeletion(UUID.randomUUID(),examiner,Instant.now());
            inFlight.set(java.util.concurrent.CompletableFuture.runAsync(()->name(examiner,"Old private name",1,false)));
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).until(()->Boolean.TRUE.equals(
                    jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE wait_event_type='Lock' AND query LIKE '%INSERT INTO staff_directory(%')",Boolean.class)));
        });
        inFlight.get().get(5,java.util.concurrent.TimeUnit.SECONDS);
        assertNull(jdbc.queryForObject("SELECT display_name FROM staff_directory WHERE user_id=?",String.class,examiner));
        assertTrue(jdbc.queryForObject("SELECT deleted FROM staff_directory WHERE user_id=?",Boolean.class,examiner));
        assertTrue(directory.claim(UUID.randomUUID()).isEmpty());

        // A revision-zero missing-identity lookup is not an authoritative account deletion.
        UUID futureStaff=UUID.randomUUID();review(futureStaff,7,6);UUID token=UUID.randomUUID();
        assertEquals(List.of(futureStaff),directory.claim(token));
        directory.reconcile(token,List.of(futureStaff),List.of(new StaffDirectoryProjection.Entry(futureStaff,null,true,0)),Instant.now());
        name(futureStaff,"New staff member",1,false);
        assertEquals("New staff member",jdbc.queryForObject("SELECT display_name FROM staff_directory WHERE user_id=?",String.class,futureStaff));
    }
    @Test void reconciliationCommitsItsLeaseBeforeCallingUserAndRejectsStaleWorkers() {
        UUID examiner=UUID.randomUUID();review(examiner,7,6);
        var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource());
        var transactions=new org.springframework.transaction.interceptor.TransactionInterceptor(manager,
                new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource());
        var projectionFactory=new org.springframework.aop.framework.ProxyFactory(directory);
        projectionFactory.addAdvice(transactions);
        var projection=(StaffDirectoryProjection)projectionFactory.getProxy();
        StaffDirectoryClient remote=ids->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(List.of(examiner),ids);
            assertTrue(projection.claim(UUID.randomUUID()).isEmpty());
            return List.of(new StaffDirectoryProjection.Entry(examiner,"Tên đã đối soát",false,2));
        };
        var useCase=new com.ieltspath.assessment.application.usecase.ReconcileStaffDirectoryUseCase(projection,remote);
        var useCaseFactory=new org.springframework.aop.framework.ProxyFactory(useCase);
        useCaseFactory.setProxyTargetClass(true);useCaseFactory.addAdvice(transactions);
        var proxied=(com.ieltspath.assessment.application.usecase.ReconcileStaffDirectoryUseCase)useCaseFactory.getProxy();
        proxied.execute();
        assertEquals("Tên đã đối soát",jdbc.queryForObject("SELECT display_name FROM staff_directory WHERE user_id=?",String.class,examiner));
        jdbc.update("UPDATE staff_directory_sync SET next_attempt_at=CURRENT_TIMESTAMP-INTERVAL '1 hour' WHERE user_id=?",examiner);
        UUID stale=UUID.randomUUID(),current=UUID.randomUUID();
        assertEquals(List.of(examiner),projection.claim(stale));
        jdbc.update("UPDATE staff_directory_sync SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE user_id=?",examiner);
        assertEquals(List.of(examiner),projection.claim(current));
        projection.reconcile(stale,List.of(examiner),List.of(new StaffDirectoryProjection.Entry(examiner,"Không được ghi",false,3)),Instant.now());
        assertEquals(2,jdbc.queryForObject("SELECT revision FROM staff_directory WHERE user_id=?",Long.class,examiner));
        projection.reconcile(current,List.of(examiner),List.of(new StaffDirectoryProjection.Entry(examiner,"Mới",false,3)),Instant.now());
        assertEquals(3,jdbc.queryForObject("SELECT revision FROM staff_directory WHERE user_id=?",Long.class,examiner));
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->
                assertThrows(org.springframework.transaction.IllegalTransactionStateException.class,proxied::execute));
    }
}
