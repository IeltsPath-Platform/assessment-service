package com.ieltspath.assessment.infrastructure.persistence;

import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import com.ieltspath.assessment.application.result.SpeakingGradeResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.infrastructure.persistence.adapter.JdbcPlacementSpeakingGradeStore;
import com.ieltspath.commonobservability.OutboxTraceContext;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

@Testcontainers(disabledWithoutDocker = true)
class PlacementSpeakingTimeoutIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:15-alpine");
    static JdbcTemplate jdbc; static PlacementSpeakingGradeStore grades;

    @BeforeAll static void setup() {
        var source=new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
        Flyway.configure().dataSource(source).load().migrate(); jdbc=new JdbcTemplate(source);
        grades=new JdbcPlacementSpeakingGradeStore(jdbc,new ObjectMapper().registerModule(new JavaTimeModule()),mock(OutboxTraceContext.class));
    }

    @Test void tenMinuteDeadlineMarksOnePendingPlacementGradeFailed() {
        UUID attempt=UUID.randomUUID(),user=UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_attempts(id,user_id,package_version_id,attempt_type,mode,channel,status) VALUES(?,?,?,'PLACEMENT','STANDARD','WEB','SUBMITTED')",
                attempt,user,UUID.randomUUID());
        Instant now=Instant.now();
        grades.enqueue(request(attempt,user,now),now.minusSeconds(1));

        assertEquals(List.of(attempt),grades.expiredPending(now,50));
        assertFalse(grades.failExpired(attempt,now.minusSeconds(60)));
        assertTrue(grades.failExpired(attempt,now));
        assertEquals("FAILED",grades.find(attempt).orElseThrow().status());
        assertEquals(List.of(),grades.expiredPending(now,50));
        assertFalse(grades.failExpired(attempt,now));
    }

    @Test void duplicateCompletionEventIsConsumedOnce() {
        UUID attempt=UUID.randomUUID(),user=UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_attempts(id,user_id,package_version_id,attempt_type,mode,channel,status) VALUES(?,?,?,'PLACEMENT','STANDARD','WEB','SUBMITTED')",
                attempt,user,UUID.randomUUID());
        Instant now=Instant.now();
        grades.enqueue(request(attempt,user,now),now.plusSeconds(600));
        UUID event=UUID.randomUUID();
        var result=new SpeakingGradeResult(attempt,user,"GRADED",new java.math.BigDecimal("6.5"),List.of(),"Nhận xét.",
                "SPEAKING",1,null);

        assertTrue(grades.complete(event,now,result));
        assertFalse(grades.complete(event,now,result));
        assertEquals("GRADED",grades.find(attempt).orElseThrow().status());
    }

    /** Learners and examiners read the stored feedback by these names. */
    @Test void theGradeIsStoredUnderTheNamesItsReadersKnow() throws Exception {
        UUID attempt=UUID.randomUUID(),user=UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_attempts(id,user_id,package_version_id,attempt_type,mode,channel,status) VALUES(?,?,?,'PLACEMENT','STANDARD','WEB','SUBMITTED')",
                attempt,user,UUID.randomUUID());
        Instant now=Instant.now();
        grades.enqueue(request(attempt,user,now),now.plusSeconds(600));
        grades.complete(UUID.randomUUID(),now,new SpeakingGradeResult(attempt,user,"GRADED",new java.math.BigDecimal("6.5"),
                List.of(new SpeakingGradeResult.Criterion("FC",new java.math.BigDecimal("6.0"),"Fluent.")),"Fair.","SPEAKING",1,null));

        var json=new ObjectMapper();
        assertEquals(json.readTree("""
                {"attempt_id":"%s","user_id":"%s","status":"GRADED","band":6.5,"criteria":[{"code":"FC","band":6.0,
                 "comment":"Fluent."}],"summary":"Fair.","rubric_code":"SPEAKING","rubric_version":1,"failure_code":null}
                """.formatted(attempt,user)),json.readTree(grades.find(attempt).orElseThrow().feedback()));
    }

    private static SpeakingGradeRequestedV1 request(UUID attempt,UUID user,Instant now) {
        return new SpeakingGradeRequestedV1(UUID.randomUUID(),SpeakingGradeRequestedV1.EVENT_TYPE,now,"assessment-service",
                new SpeakingGradeRequestedV1.Data("assessment",attempt,attempt,user,SpeakingGradeRequestedV1.PART,true,
                        List.of(new SpeakingGradeRequestedV1.Recording(1,1,"Question","speaking/"+user+"/one.wav")),null,List.of()));
    }
}
