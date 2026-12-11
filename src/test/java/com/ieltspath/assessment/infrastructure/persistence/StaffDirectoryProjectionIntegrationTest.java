package com.ieltspath.assessment.infrastructure.persistence;

import com.ieltspath.assessment.application.port.StaffDirectoryProjection;
import com.ieltspath.assessment.application.port.StaffDirectoryProjection.Entry;
import com.ieltspath.assessment.infrastructure.persistence.adapter.JdbcStaffDirectoryProjection;
import com.ieltspath.events.user.StaffDirectoryChangedV1;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Testcontainers
class StaffDirectoryProjectionIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:15-alpine");
    static JdbcTemplate jdbc;
    static DriverManagerDataSource source;
    static DataSourceTransactionManager manager;
    NamedParameterJdbcTemplate named;
    StaffDirectoryProjection directory;

    @BeforeAll static void setup() {
        source=new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
        var flyway=Flyway.configure().dataSource(source).target("50").load();
        flyway.migrate();
        assertEquals("50",flyway.info().current().getVersion().getVersion());
        jdbc=new JdbcTemplate(source);
        manager=new DataSourceTransactionManager(source);
    }

    @BeforeEach void reset() {
        jdbc.execute("TRUNCATE staff_directory_sync,staff_directory,examiner_qa_reviews,learner_submissions,deleted_users CASCADE");
        named=spy(new NamedParameterJdbcTemplate(source));
        var factory=new ProxyFactory(new JdbcStaffDirectoryProjection(named));
        factory.addAdvice(new TransactionInterceptor(manager,new AnnotationTransactionAttributeSource()));
        directory=(StaffDirectoryProjection)factory.getProxy();
    }

    private List<UUID> seed(int count) {
        var ids=IntStream.range(0,count).mapToObj(i->UUID.randomUUID()).toList();
        var submissions=new ArrayList<Object[]>();
        var reviews=new ArrayList<Object[]>();
        for(UUID id:ids) {
            // Two reviews per examiner prove the discovery bound is on distinct identities.
            for(int i=0;i<2;i++) {
                UUID submission=UUID.randomUUID();
                submissions.add(new Object[]{submission,UUID.randomUUID(),submission.toString()});
                reviews.add(new Object[]{submission,id,UUID.randomUUID()});
            }
        }
        jdbc.batchUpdate("INSERT INTO learner_submissions(id,user_id,prompt_snapshot,skill,text_payload,status,submission_key) "
                +"VALUES(?,?,'{}','WRITING','essay','SUBMITTED',?)",submissions);
        jdbc.batchUpdate("INSERT INTO examiner_qa_reviews(submission_id,examiner_id,examiner_band,reviewer_id,reviewer_band,reviewer_criteria) "
                +"VALUES(?,?,7,?,6,'{}')",reviews);
        return ids;
    }

    private void event(UUID id,String name,long revision,boolean deleted) {
        directory.apply(new StaffDirectoryChangedV1(UUID.randomUUID(),id,name,deleted,revision,Instant.now()));
    }
    private long revision(UUID id) {
        return jdbc.queryForObject("SELECT revision FROM staff_directory WHERE user_id=?",Long.class,id);
    }
    private String name(UUID id) {
        return jdbc.queryForObject("SELECT display_name FROM staff_directory WHERE user_id=?",String.class,id);
    }
    private UUID token(UUID id) {
        return jdbc.queryForObject("SELECT lease_token FROM staff_directory_sync WHERE user_id=?",UUID.class,id);
    }

    @Test void discoveryAndLeasesAreBoundedToFiftyDistinctNewExaminers() {
        var candidates=seed(121);
        UUID deleted=candidates.getLast();
        jdbc.update("INSERT INTO deleted_users(user_id,deleted_at) VALUES(?,CURRENT_TIMESTAMP)",deleted);
        UUID firstToken=UUID.randomUUID(),secondToken=UUID.randomUUID(),thirdToken=UUID.randomUUID();
        var first=directory.claim(firstToken);
        assertEquals(50,first.size());
        assertEquals(50,new HashSet<>(first).size());
        assertEquals(50,jdbc.queryForObject("SELECT count(*) FROM staff_directory_sync",Integer.class));
        var second=directory.claim(secondToken);
        assertEquals(50,second.size());
        assertTrue(Collections.disjoint(first,second));
        assertEquals(100,jdbc.queryForObject("SELECT count(*) FROM staff_directory_sync",Integer.class));
        var third=directory.claim(thirdToken);
        assertEquals(20,third.size());
        assertTrue(Collections.disjoint(first,third));
        assertTrue(Collections.disjoint(second,third));
        assertFalse(third.contains(deleted));
        assertEquals(120,jdbc.queryForObject("SELECT count(*) FROM staff_directory_sync",Integer.class));
        assertTrue(directory.claim(UUID.randomUUID()).isEmpty());
        assertEquals(50,jdbc.queryForObject("SELECT count(*) FROM staff_directory_sync WHERE lease_token=?",Integer.class,firstToken));
    }

    @Test void aSecondWorkerSkipsRowsLockedByTheFirstWorker() {
        seed(60);
        jdbc.update("INSERT INTO staff_directory_sync(user_id) SELECT DISTINCT examiner_id FROM examiner_qa_reviews");
        var first=new ArrayList<UUID>();
        var second=new ArrayList<UUID>();
        new TransactionTemplate(manager).executeWithoutResult(tx->{
            first.addAll(directory.claim(UUID.randomUUID()));
            var concurrent=CompletableFuture.supplyAsync(()->directory.claim(UUID.randomUUID()));
            try { second.addAll(concurrent.get(10,TimeUnit.SECONDS)); }
            catch(Exception failure) { throw new AssertionError("Second worker must not wait for the first lease transaction",failure); }
        });
        assertEquals(50,first.size());
        assertEquals(10,second.size());
        assertTrue(Collections.disjoint(first,second));
    }

    @Test void reconciliationUsesOneFenceOneBatchAndOneReleaseForFiftyEntries() {
        seed(50);
        UUID lease=UUID.randomUUID();
        var ids=directory.claim(lease);
        var entries=ids.stream().map(id->new Entry(id,"Tên nhân viên",false,1)).toList();
        clearInvocations(named);
        directory.reconcile(lease,ids,entries,Instant.now());
        verify(named,times(1)).queryForList(anyString(),anyMap(),eq(UUID.class));
        verify(named,times(1)).batchUpdate(anyString(),any(SqlParameterSource[].class));
        verify(named,times(1)).update(anyString(),anyMap());
        assertEquals(50,jdbc.queryForObject("SELECT count(*) FROM staff_directory WHERE revision=1",Integer.class));
        assertEquals(50,jdbc.queryForObject("SELECT count(*) FROM staff_directory_sync WHERE lease_token IS NULL AND lease_until IS NULL "
                +"AND next_attempt_at>CURRENT_TIMESTAMP+INTERVAL '59 minutes'",Integer.class));
    }

    @Test void missingResponseIdsKeepTheirLeaseAndForeignIdsCannotBeWrittenOrReleased() {
        seed(3);
        UUID lease=UUID.randomUUID();
        var ids=directory.claim(lease);
        UUID answered=ids.getFirst(),missing=ids.get(1),unclaimed=ids.get(2),foreign=UUID.randomUUID();
        UUID otherLease=UUID.randomUUID();
        jdbc.update("INSERT INTO staff_directory_sync(user_id,lease_token,lease_until) VALUES(?,?,CURRENT_TIMESTAMP+INTERVAL '2 minutes')",foreign,otherLease);
        directory.reconcile(lease,List.of(answered,missing),List.of(new Entry(answered,"Đã đọc",false,2),
                new Entry(unclaimed,"Ngoài lô",false,9),new Entry(foreign,"Khác người giữ",false,9)),Instant.now());
        assertEquals("Đã đọc",name(answered));
        assertNull(token(answered));
        assertEquals(lease,token(missing));
        assertEquals(lease,token(unclaimed));
        assertEquals(otherLease,token(foreign));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM staff_directory",Integer.class));
        jdbc.update("UPDATE staff_directory_sync SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE user_id=?",missing);
        assertEquals(List.of(missing),directory.claim(UUID.randomUUID()));
    }

    @Test void expiredAndReplacedLeasesFenceStaleWorkers() {
        UUID id=seed(1).getFirst(),stale=UUID.randomUUID(),current=UUID.randomUUID();
        var ids=directory.claim(stale);
        jdbc.update("UPDATE staff_directory_sync SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE user_id=?",id);
        directory.reconcile(stale,ids,List.of(new Entry(id,"Hết hạn",false,7)),Instant.now());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM staff_directory",Integer.class));
        assertEquals(ids,directory.claim(current));
        directory.reconcile(stale,ids,List.of(new Entry(id,"Người cũ",false,8)),Instant.now());
        assertEquals(current,token(id));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM staff_directory",Integer.class));
        directory.reconcile(current,ids,List.of(new Entry(id,"Người mới",false,2)),Instant.now());
        assertEquals(2,revision(id));
        assertEquals("Người mới",name(id));
        assertNull(token(id));
    }

    @Test void batchPreservesNewerEventsAuthoritativeDeletionAndMissingIdentityPromotion() {
        var ids=seed(4);
        UUID newer=ids.get(0),deleted=ids.get(1),marked=ids.get(2),future=ids.get(3),lease=UUID.randomUUID();
        var claimed=directory.claim(lease);
        event(newer,"Mới nhất",5,false);
        event(newer,"Lặp khác tên",5,false);
        event(newer,"Cũ",4,false);
        event(deleted,null,4,true);
        jdbc.update("INSERT INTO deleted_users(user_id,deleted_at) VALUES(?,CURRENT_TIMESTAMP)",marked);
        directory.reconcile(lease,claimed,List.of(new Entry(newer,"Snapshot cũ",false,3),
                new Entry(deleted,"Không được phục hồi",false,8),new Entry(marked,"Không được lộ",false,1),
                new Entry(future,null,true,0)),Instant.now());
        assertEquals("Mới nhất",name(newer));
        assertEquals(5,revision(newer));
        assertNull(name(deleted));
        assertEquals(8,revision(deleted));
        assertNull(name(marked));
        event(deleted,"Event cũ",7,false);
        event(deleted,"Event mới vẫn bị xóa",9,false);
        assertNull(name(deleted));
        event(future,"Nhân viên mới",1,false);
        assertEquals("Nhân viên mới",name(future));
    }

    @Test void rejectsOversizedReconciliationBeforeQuerying() {
        var ids=IntStream.range(0,51).mapToObj(i->UUID.randomUUID()).toList();
        assertThrows(IllegalArgumentException.class,()->directory.reconcile(UUID.randomUUID(),ids,List.of(),Instant.now()));
        var entries=ids.stream().map(id->new Entry(id,"Tên",false,1)).toList();
        assertThrows(IllegalArgumentException.class,()->directory.reconcile(UUID.randomUUID(),List.of(ids.getFirst()),entries,Instant.now()));
        verifyNoInteractions(named);
    }

    @Test void newMigrationCreatesDirectoryTablesAndLeaseFenceIndexAfterV49() {
        assertNotNull(getClass().getResource("/db/migration/V50__admin_search_and_staff_directory.sql"));
        assertNull(getClass().getResource("/db/migration/V85__admin_search_and_staff_directory.sql"));
        assertEquals(38,jdbc.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_type='BASE TABLE'",Integer.class));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name IN ('staff_directory','staff_directory_sync')",Integer.class));
        String definition=jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE schemaname='public' AND indexname='staff_directory_sync_lease_idx'",String.class);
        assertTrue(definition.contains("(lease_token, user_id)"));
        assertTrue(definition.contains("WHERE (lease_token IS NOT NULL)"));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE version='85'",Integer.class));
    }
}
