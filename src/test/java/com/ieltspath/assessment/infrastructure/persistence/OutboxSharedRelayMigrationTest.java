package com.ieltspath.assessment.infrastructure.persistence;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The columns the shared relay needs are added; rows the old relay had parked after twenty attempts become failed rows. */
@Testcontainers(disabledWithoutDocker = true)
class OutboxSharedRelayMigrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");

    @Test
    void parkedRowsBecomeFailedAndWaitingOrPublishedRowsAreUntouched() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("37").load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        UUID waiting = row(jdbc, 3, false);
        UUID parked = row(jdbc, 20, false);
        UUID published = row(jdbc, 20, true);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(failedAt(jdbc, parked)).isTrue();
        assertThat(failedAt(jdbc, waiting)).isFalse();
        assertThat(failedAt(jdbc, published)).isFalse();
    }

    private static UUID row(JdbcTemplate jdbc, int retries, boolean published) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, retry_count, published_at) "
                        + "VALUES (?, 'AssessmentResult', ?, 'AssessmentCompleted.v2', '{}'::jsonb, ?, "
                        + (published ? "now()" : "NULL") + ")", id, id.toString(), retries);
        return id;
    }

    private static boolean failedAt(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForObject("SELECT failed_at IS NOT NULL FROM outbox_events WHERE id = ?", Boolean.class, id);
    }
}
