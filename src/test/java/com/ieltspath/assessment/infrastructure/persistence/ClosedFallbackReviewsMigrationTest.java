package com.ieltspath.assessment.infrastructure.persistence;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
class ClosedFallbackReviewsMigrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void upgradesWithOrWithoutTheLegacySourceConstraint(boolean missingConstraint) throws Exception {
        String schema = missingConstraint ? "without_constraint" : "with_constraint";
        var configuration = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .schemas(schema).locations("classpath:db/migration");
        configuration.target("48").load().migrate();
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            if (missingConstraint) statement.execute("ALTER TABLE " + schema
                    + ".human_review_submissions DROP CONSTRAINT human_review_submissions_source_submission_id_key");
            var flyway = configuration.target("latest").load();
            flyway.migrate();
            assertEquals("49", flyway.info().current().getVersion().getVersion());
            try (var rows = statement.executeQuery("SELECT indexdef FROM pg_indexes WHERE schemaname='" + schema
                    + "' AND indexname='uq_human_review_active_source'")) {
                assertTrue(rows.next());
                assertTrue(rows.getString(1).contains("WHERE (NOT fallback_closed)"));
            }
        }
    }
}
