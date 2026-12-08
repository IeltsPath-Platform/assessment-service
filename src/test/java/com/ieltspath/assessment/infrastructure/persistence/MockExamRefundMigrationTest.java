package com.ieltspath.assessment.infrastructure.persistence;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
class MockExamRefundMigrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:15-alpine");
    @Test void existingPartialResultsKeepTheirRefundAndNewResultsDoNotRefundByDefault() {
        var source=new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
        Flyway.configure().dataSource(source).target("45").load().migrate();
        var jdbc=new JdbcTemplate(source);
        UUID attempt=UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_attempts(id,user_id,package_version_id,attempt_type,mode,channel,status) VALUES(?,?,?,'MOCK','TIMED','WEB','SUBMITTED')",attempt,UUID.randomUUID(),UUID.randomUUID());
        jdbc.update("INSERT INTO assessment_results(attempt_id,result_version,status,partial) VALUES(?,1,'COMPLETED',true)",attempt);
        Flyway.configure().dataSource(source).load().migrate();
        assertEquals(true,jdbc.queryForObject("SELECT refundable FROM assessment_results WHERE attempt_id=?",Boolean.class,attempt));
        jdbc.update("INSERT INTO assessment_results(attempt_id,result_version,status,partial) VALUES(?,2,'COMPLETED',true)",attempt);
        assertEquals(false,jdbc.queryForObject("SELECT refundable FROM assessment_results WHERE attempt_id=? AND result_version=2",Boolean.class,attempt));
        assertEquals("YES",jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns WHERE table_name='mock_examiner_reviews' AND column_name='credit_key'",String.class));
    }
}
