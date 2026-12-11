package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.ieltspath.assessment.application.port.*;
import com.ieltspath.assessment.application.query.GradingSearchFilter;
import com.ieltspath.assessment.application.service.ExaminerQaService.NamedExaminerQuality;
import com.ieltspath.assessment.application.exception.StaffDirectoryUnavailableException;
import com.ieltspath.search.*;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Repository
public class JdbcAssessmentSearchStore implements AssessmentSearchStore {
    private static final String REQUESTED = "COALESCE(j.requested_at,j.created_at)";
    private static final String PROGRESS = "(j.status='PROCESSING' OR (j.status='QUEUED' AND hr.draft_payload IS NOT NULL))";
    private static final String SOURCE = "COALESCE(a.attempt_type,h.source)";
    private static final String TASK = "COALESCE(i.answer_snapshot->'answerSpec'->>'task',l.prompt_snapshot->>'task',h.task)";
    private final NamedParameterJdbcTemplate jdbc;
    private final CursorCodec cursors;
    public JdbcAssessmentSearchStore(NamedParameterJdbcTemplate jdbc, CursorCodec cursors) { this.jdbc = jdbc; this.cursors = cursors; }

    @Override public QueueResult queue(UUID principal, QueueView view, SearchRequest request, GradingSearchFilter filter) {
        String scope = scope(view.name(), principal, request, filter);
        List<String> keys = cursors.decode(request.cursor(), scope);
        Instant now = keys.isEmpty() ? Instant.now() : Instant.parse(keys.getFirst());
        var args = args(principal, request).addValue("now", Timestamp.from(now));
        String where = " WHERE j.grading_mode='HUMAN'";
        if (view == QueueView.EXAMINER) {
            where += " AND j.reason IS DISTINCT FROM 'QA_SAMPLE' AND (j.requested_examiner_id=:principal OR ("
                    + SystemReviewSql.belongsToPool("j") + " AND (j.assigned_examiner_id IS NULL OR j.assigned_examiner_id=:principal"
                    + " OR (j.status IN ('QUEUED','PROCESSING') AND j.claimed_at<CAST(:now AS timestamptz)-INTERVAL '48 hours'))))";
        } else {
            where += " AND j.reason='QA_SAMPLE' AND NOT EXISTS (SELECT 1 FROM essay_grade_comparisons c"
                    + " WHERE c.submission_id=j.submission_id AND c.examiner_id=:principal)";
            where += view == QueueView.QA_MINE ? " AND j.assigned_examiner_id=:principal AND j.status IN ('QUEUED','PROCESSING')"
                    : " AND j.status='QUEUED' AND (j.assigned_examiner_id IS NULL OR j.assigned_examiner_id=:principal OR j.claimed_at<CAST(:now AS timestamptz)-INTERVAL '24 hours')";
        }
        where += " AND strpos(lower(j.id::text),:q)>0";
        if (!filter.skill().isEmpty()) { where += " AND j.skill=:skill"; args.addValue("skill", filter.skill()); }
        if (!filter.source().isEmpty()) { where += " AND " + SOURCE + "=:source"; args.addValue("source", filter.source()); }
        if (!filter.task().isEmpty()) { where += " AND " + TASK + "=:task"; args.addValue("task", filter.task()); }
        String base = " " + JdbcExaminerQueueStore.FROM + where;
        Map<String, Long> counts = Map.of();
        if (request.includeTotal()) {
            counts = jdbc.queryForObject("SELECT count(*) AS all_count, count(*) FILTER(WHERE NOT " + PROGRESS + ") AS queued,"
                    + " count(*) FILTER(WHERE " + PROGRESS + ") AS processing,"
                    + " count(*) FILTER(WHERE " + due("DUE_SOON") + ") AS due_soon,"
                    + " count(*) FILTER(WHERE " + due("OVERDUE") + ") AS overdue"
                    + base + " AND j.status IN ('QUEUED','PROCESSING')", args,
                    (rs,n) -> Map.of("ALL",rs.getLong("all_count"),"QUEUED",rs.getLong("queued"),"PROCESSING",rs.getLong("processing"),
                            "DUE_SOON",rs.getLong("due_soon"),"OVERDUE",rs.getLong("overdue")));
        }
        where += " AND j.status IN (:statuses)"; args.addValue("statuses",filter.statuses());
        if (!filter.deadline().isEmpty()) where += " AND " + due(filter.deadline());
        if (!filter.workState().isEmpty()) where += " AND " + (filter.workState().equals("QUEUED") ? "NOT " : "") + PROGRESS;
        Long total = request.includeTotal() ? jdbc.queryForObject("SELECT count(*)" + JdbcExaminerQueueStore.FROM + where,args,Long.class) : null;
        boolean attention = request.sort().equals("ATTENTION_FIRST");
        String rank = "CASE WHEN "+due("OVERDUE")+" THEN 0 WHEN "+due("DUE_SOON")+" THEN 1 WHEN "+PROGRESS
                +" THEN 2 WHEN a.id IS NULL THEN 3 ELSE 4 END";
        boolean desc = Set.of("DUE_LAST","CREATED_DESC").contains(request.sort());
        String at = request.sort().startsWith("CREATED") ? "j.created_at" : request.sort().equals("CLAIMED_ASC") ? "COALESCE(j.claimed_at,j.created_at)" : REQUESTED;
        if (!keys.isEmpty()) {
            requireKeys(keys,attention?5:4);
            int shift=attention?1:0;
            if(attention) args.addValue("lastRank",Integer.parseInt(keys.get(1)));
            args.addValue("lastAt",Timestamp.from(Instant.parse(keys.get(1+shift)))).addValue("lastCreated",Timestamp.from(Instant.parse(keys.get(2+shift))))
                    .addValue("lastId",UUID.fromString(keys.get(3+shift)));
            where += " AND ("+(attention?rank+",":"")+at+",j.created_at,j.id) " + (desc ? "<" : ">")
                    + " ("+(attention?":lastRank,":"")+":lastAt,:lastCreated,:lastId)";
        }
        String direction = desc ? " DESC" : " ASC";
        // Both display deadlines and badge predicates use the same instant retained by the cursor.
        String select = JdbcExaminerQueueStore.SELECT.replace("CURRENT_TIMESTAMP", "CAST(:now AS timestamptz)");
        var rows = jdbc.query(select + ","+at+" AS cursor_at,"+(attention?rank:"0")+" AS cursor_rank " + JdbcExaminerQueueStore.FROM + where
                + " ORDER BY "+(attention?rank+" ASC,":"")+at+direction+",j.created_at"+direction+",j.id"+direction+" LIMIT :limit",args,
                (rs,n) -> new QueueRow(JdbcExaminerQueueStore.entry(rs,n),rs.getTimestamp("cursor_at").toInstant(),rs.getInt("cursor_rank")));
        var page = CursorPage.from(rows,request.size(),total,row -> cursors.encode(scope,attention
                ? List.of(now.toString(),Integer.toString(row.rank()),row.at().toString(),row.entry().createdAt().toString(),row.entry().id().toString())
                : List.of(now.toString(),row.at().toString(),row.entry().createdAt().toString(),row.entry().id().toString()))).map(QueueRow::entry);
        return new QueueResult(page,counts);
    }
    private record QueueRow(ExaminerQueueStore.QueueEntry entry, Instant at, int rank) {}

    private static String due(String deadline) {
        return switch (deadline) {
            case "OVERDUE" -> REQUESTED+"<=CAST(:now AS timestamptz)-INTERVAL '48 hours'";
            case "DUE_SOON" -> "("+REQUESTED+"<=CAST(:now AS timestamptz)-INTERVAL '36 hours' AND "+REQUESTED+">CAST(:now AS timestamptz)-INTERVAL '48 hours')";
            default -> REQUESTED+">CAST(:now AS timestamptz)-INTERVAL '36 hours'";
        };
    }

    @Override public CursorPage<ExaminerHistoryStore.Item> completed(UUID principal, SearchRequest request, GradingSearchFilter filter) {
        String scope=scope("completed",principal,request,filter);
        var keys=cursors.decode(request.cursor(),scope);
        var args=args(principal,request);
        String where=" FROM grading_jobs j JOIN human_review_submissions h ON h.id=j.human_review_submission_id"
                + " WHERE j.grading_mode='HUMAN' AND j.status='COMPLETED' AND COALESCE(j.reason,'')<>'QA_SAMPLE'"
                + " AND j.assigned_examiner_id=:principal AND h.band IS NOT NULL AND strpos(lower(j.id::text),:q)>0";
        if (!filter.skill().isEmpty()) { where+=" AND j.skill=:skill"; args.addValue("skill",filter.skill()); }
        if (!filter.source().isEmpty()) { where+=" AND h.source=:source"; args.addValue("source",filter.source()); }
        if (filter.from()!=null) { where+=" AND j.completed_at>=:fromAt"; args.addValue("fromAt",Timestamp.from(filter.from())); }
        if (filter.to()!=null) { where+=" AND j.completed_at<:toAt"; args.addValue("toAt",Timestamp.from(filter.to())); }
        Long total=request.includeTotal()?jdbc.queryForObject("SELECT count(*)"+where,args,Long.class):null;
        boolean desc=request.sort().equals("COMPLETED_DESC");
        String at="COALESCE(j.completed_at,'"+(desc?"-infinity":"infinity")+"'::timestamptz)";
        if (!keys.isEmpty()) {
            requireKeys(keys,2);
            args.addValue("lastAt",keys.get(0)).addValue("lastId",UUID.fromString(keys.get(1)));
            where+=" AND ("+at+",j.id) "+(desc?"<":">")+" (CAST(:lastAt AS timestamptz),:lastId)";
        }
        var rows=jdbc.query("SELECT j.id,h.source,j.skill,h.task,h.band,j.completed_at"+where
                +" ORDER BY "+at+(desc?" DESC":" ASC")+",j.id"+(desc?" DESC":" ASC")+" LIMIT :limit",args,
                (rs,n)->new ExaminerHistoryStore.Item(rs.getObject("id",UUID.class),rs.getString("source"),rs.getString("skill"),rs.getString("task"),
                        rs.getBigDecimal("band"),rs.getTimestamp("completed_at")==null?null:rs.getTimestamp("completed_at").toInstant()));
        return CursorPage.from(rows,request.size(),total,row->cursors.encode(scope,List.of(row.completedAt()==null?(desc?"-infinity":"infinity"):row.completedAt().toString(),row.jobId().toString())));
    }

    @Override public CursorPage<NamedExaminerQuality> quality(UUID principal, SearchRequest request) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM examiner_qa_reviews q LEFT JOIN staff_directory d ON d.user_id=q.examiner_id WHERE d.user_id IS NULL)",Map.of(),Boolean.class)))
            throw new StaffDirectoryUnavailableException();
        String scope=SearchScope.of("examiner-quality",principal.toString(),request,Map.of("permission","CONTENT_AUTHOR"));
        var keys=cursors.decode(request.cursor(),scope);
        var args=args(principal,request).addValue("q",SearchText.fold(request.q()));
        String aggregate="""
                WITH quality AS (
                  SELECT examiner_id,count(*) AS reviewed_essays,round(avg(abs(examiner_band-reviewer_band)),2) AS difference,
                    round(avg(CASE WHEN abs(examiner_band-reviewer_band)>1 THEN 1.0 ELSE 0.0 END),4) AS rate
                  FROM examiner_qa_reviews GROUP BY examiner_id
                ), named AS (
                  SELECT q.*,CASE WHEN du.user_id IS NULL THEN d.display_name END AS display_name,CASE WHEN du.user_id IS NULL THEN COALESCE(d.folded_name,'') ELSE '' END AS name FROM quality q
                  LEFT JOIN staff_directory d ON d.user_id=q.examiner_id
                  LEFT JOIN deleted_users du ON du.user_id=q.examiner_id
                )
                """;
        String where=" FROM named WHERE (strpos(name,:q)>0 OR strpos(examiner_id::text,:q)>0)";
        Long total=request.includeTotal()?jdbc.queryForObject(aggregate+"SELECT count(*)"+where,args,Long.class):null;
        String column=switch(request.sort()) { case "COUNT_DESC" -> "reviewed_essays"; case "RATE_DESC" -> "rate"; case "NAME_ASC" -> "name"; default -> "difference"; };
        boolean asc=request.sort().equals("NAME_ASC");
        if (!keys.isEmpty()) {
            requireKeys(keys,2);
            args.addValue("last",asc?keys.get(0):new BigDecimal(keys.get(0))).addValue("lastId",UUID.fromString(keys.get(1)));
            where+=" AND ("+column+",examiner_id) "+(asc?">":"<")+" (:last,:lastId)";
        }
        String direction=asc?" ASC":" DESC";
        var rows=jdbc.query(aggregate+"SELECT *,"+column+"::text AS cursor_value"+where+" ORDER BY "+column+direction+",examiner_id"+direction+" LIMIT :limit",args,
                (rs,n)->new QualityRow(new NamedExaminerQuality(rs.getObject("examiner_id",UUID.class),rs.getString("display_name"),rs.getLong("reviewed_essays"),rs.getBigDecimal("difference"),rs.getBigDecimal("rate")),rs.getString("cursor_value")));
        return CursorPage.from(rows,request.size(),total,row->cursors.encode(scope,List.of(row.key(),row.item().examinerId().toString()))).map(QualityRow::item);
    }
    private record QualityRow(NamedExaminerQuality item,String key) {}
    private static MapSqlParameterSource args(UUID principal,SearchRequest request) {
        return new MapSqlParameterSource("principal",principal).addValue("q",SearchText.fold(request.q()).replaceFirst("^#", "")).addValue("limit",request.size()+1);
    }
    private static String scope(String resource,UUID principal,SearchRequest request,GradingSearchFilter filter) {
        Map<String,Object> filters=new HashMap<>();
        filters.put("permission",resource.startsWith("QA")?"CONTENT_AUTHOR":"EXAMINER");
        filters.put("skill",filter.skill()); filters.put("statuses",filter.statuses()); filters.put("source",filter.source());
        filters.put("deadline",filter.deadline()); filters.put("workState",filter.workState()); filters.put("task",filter.task());
        filters.put("from",filter.from()); filters.put("to",filter.to());
        return SearchScope.of(resource,principal.toString(),request,filters);
    }
    private static void requireKeys(List<String> keys,int size) {
        if(keys.size()!=size) throw new InvalidSearchException("INVALID_CURSOR","Mốc tải thêm không hợp lệ. Vui lòng tải lại danh sách.");
    }
}
