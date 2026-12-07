package com.ieltspath.assessment.infrastructure.persistence;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The QUIZ attempt type is closed, but never over attempts a learner has taken: the migration stops with a message instead. */
@Testcontainers(disabledWithoutDocker = true)
class RemoveQuizAttemptTypeMigrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");

    @Test
    void theTypeIsClosedWhenNoQuizAttemptExistsAndTheMigrationStopsWhenOneDoes() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("38").load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        insertAttempt(jdbc, "QUIZ");

        assertThatThrownBy(() -> Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("Cannot remove the QUIZ attempt type");

        jdbc.update("DELETE FROM assessment_attempts WHERE attempt_type = 'QUIZ'");
        UUID mock = insertAttempt(jdbc, "MOCK");
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM assessment_attempts WHERE id = ?", Integer.class, mock)).isEqualTo(1);
        assertThatThrownBy(() -> insertAttempt(jdbc, "QUIZ")).isInstanceOf(DataIntegrityViolationException.class);
    }

    private static UUID insertAttempt(JdbcTemplate jdbc, String type) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_attempts(id, user_id, package_version_id, attempt_type, mode, channel, status) "
                + "VALUES (?, ?, ?, ?, 'STANDARD', 'WEB', 'SUBMITTED')", id, UUID.randomUUID(), UUID.randomUUID(), type);
        return id;
    }
}
