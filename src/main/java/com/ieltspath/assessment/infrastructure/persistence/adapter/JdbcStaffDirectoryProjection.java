package com.ieltspath.assessment.infrastructure.persistence.adapter;
import com.ieltspath.assessment.application.port.StaffDirectoryProjection;
import com.ieltspath.events.user.StaffDirectoryChangedV1;
import com.ieltspath.search.SearchText;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Repository
public class JdbcStaffDirectoryProjection implements StaffDirectoryProjection {
    private static final int BATCH_SIZE=50;
    private static final String UPSERT="""
            INSERT INTO staff_directory(user_id,display_name,folded_name,deleted,revision,event_id,occurred_at)
            VALUES(:id,CASE WHEN :deleted OR EXISTS(SELECT 1 FROM deleted_users WHERE user_id=:id) THEN NULL ELSE :name END,
              CASE WHEN :deleted OR EXISTS(SELECT 1 FROM deleted_users WHERE user_id=:id) THEN '' ELSE :folded END,
              :deleted OR EXISTS(SELECT 1 FROM deleted_users WHERE user_id=:id),:revision,:event,:at)
            ON CONFLICT(user_id) DO UPDATE SET display_name=CASE WHEN staff_directory.deleted AND (staff_directory.revision>0 OR staff_directory.event_id IS NOT NULL) THEN NULL ELSE EXCLUDED.display_name END,
              folded_name=CASE WHEN staff_directory.deleted AND (staff_directory.revision>0 OR staff_directory.event_id IS NOT NULL) THEN '' ELSE EXCLUDED.folded_name END,
              deleted=(staff_directory.deleted AND (staff_directory.revision>0 OR staff_directory.event_id IS NOT NULL)) OR EXCLUDED.deleted,revision=EXCLUDED.revision,event_id=EXCLUDED.event_id,
              occurred_at=EXCLUDED.occurred_at,reconciled_at=CURRENT_TIMESTAMP
            WHERE EXCLUDED.revision>staff_directory.revision
            """;
    private final NamedParameterJdbcTemplate jdbc;
    public JdbcStaffDirectoryProjection(NamedParameterJdbcTemplate jdbc) { this.jdbc=jdbc; }
    @Override @Transactional
    public void apply(StaffDirectoryChangedV1 event) {
        jdbc.update(UPSERT,parameters(new Entry(event.userId(),event.displayName(),event.deleted(),event.revision()),event.eventId(),event.occurredAt()));
    }
    private MapSqlParameterSource parameters(Entry item,UUID eventId,Instant occurredAt) {
        return new MapSqlParameterSource("id",item.userId()).addValue("name",item.displayName()).addValue("folded",SearchText.fold(item.displayName()))
                .addValue("deleted",item.deleted()).addValue("revision",item.revision()).addValue("event",eventId).addValue("at",Timestamp.from(occurredAt));
    }
    @Override @Transactional
    public List<UUID> claim(UUID token) {
        jdbc.update("DELETE FROM staff_directory_sync s USING deleted_users d WHERE s.user_id=d.user_id",Map.of());
        jdbc.update("""
                INSERT INTO staff_directory_sync(user_id)
                SELECT DISTINCT q.examiner_id FROM examiner_qa_reviews q
                WHERE NOT EXISTS (SELECT 1 FROM staff_directory_sync s WHERE s.user_id=q.examiner_id)
                  AND NOT EXISTS (SELECT 1 FROM deleted_users d WHERE d.user_id=q.examiner_id)
                ORDER BY q.examiner_id LIMIT 50
                ON CONFLICT(user_id) DO NOTHING
                """,Map.of());
        return jdbc.query("""
                WITH due AS (SELECT user_id FROM staff_directory_sync WHERE next_attempt_at<=CURRENT_TIMESTAMP
                  AND (lease_until IS NULL OR lease_until<CURRENT_TIMESTAMP) ORDER BY next_attempt_at,user_id
                  FOR UPDATE SKIP LOCKED LIMIT 50)
                UPDATE staff_directory_sync s SET lease_until=CURRENT_TIMESTAMP+INTERVAL '2 minutes',lease_token=:token
                FROM due WHERE s.user_id=due.user_id RETURNING s.user_id
                """,Map.of("token",token),(rs,n)->rs.getObject("user_id",UUID.class));
    }
    @Override @Transactional
    public void reconcile(UUID token,List<UUID> ids,List<Entry> entries,Instant now) {
        if(ids.size()>BATCH_SIZE||entries.size()>BATCH_SIZE)
            throw new IllegalArgumentException("Lô tên nhân viên không được vượt quá 50 người.");
        if(ids.isEmpty()||entries.isEmpty()) return;
        var held=new HashSet<>(jdbc.queryForList("""
                SELECT user_id FROM staff_directory_sync
                WHERE user_id IN (:ids) AND lease_token=:token AND lease_until>CURRENT_TIMESTAMP
                ORDER BY user_id FOR UPDATE
                """,Map.of("ids",ids,"token",token),UUID.class));
        var accepted=entries.stream().filter(item->held.contains(item.userId()))
                .sorted(Comparator.comparing(Entry::userId)).toList();
        if(accepted.isEmpty()) return;
        jdbc.batchUpdate(UPSERT,accepted.stream().map(item->parameters(item,null,now)).toArray(MapSqlParameterSource[]::new));
        // Missing response IDs keep their lease and become eligible again when it expires.
        jdbc.update("""
                UPDATE staff_directory_sync SET lease_token=NULL,lease_until=NULL,
                  next_attempt_at=CURRENT_TIMESTAMP+INTERVAL '1 hour'
                WHERE user_id IN (:ids) AND lease_token=:token
                """,Map.of("ids",accepted.stream().map(Entry::userId).toList(),"token",token));
    }
}
