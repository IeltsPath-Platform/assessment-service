package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.ieltspath.assessment.application.port.ModelAnswerStore;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public class JdbcModelAnswerStore implements ModelAnswerStore {
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcModelAnswerStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(UUID examinerId, String objectKey) {
        jdbc.update("""
                INSERT INTO human_review_model_answers(id,examiner_id,object_key) VALUES (:id,:examiner,:key)
                ON CONFLICT (object_key) DO NOTHING
                """, new MapSqlParameterSource("id", UUID.randomUUID()).addValue("examiner", examinerId).addValue("key", objectKey));
    }

    @Override
    public List<Expired> findExpired(Instant cutoff, int limit) {
        return jdbc.query("""
                SELECT id,examiner_id,object_key FROM human_review_model_answers
                WHERE deleted_at IS NULL AND created_at<:cutoff ORDER BY created_at,id LIMIT :limit
                """, new MapSqlParameterSource("cutoff", Timestamp.from(cutoff)).addValue("limit", limit),
                (row, index) -> new Expired(row.getObject("id", UUID.class), row.getObject("examiner_id", UUID.class),
                        row.getString("object_key")));
    }

    @Override
    public void markDeleted(UUID id, Instant deletedAt) {
        jdbc.update("UPDATE human_review_model_answers SET deleted_at=:at WHERE id=:id AND deleted_at IS NULL",
                new MapSqlParameterSource("id", id).addValue("at", Timestamp.from(deletedAt)));
    }
}
