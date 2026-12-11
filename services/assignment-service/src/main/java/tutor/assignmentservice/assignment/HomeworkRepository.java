package tutor.assignmentservice.assignment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import tutor.assignmentservice.common.pagination.CursorCodec.Position;
import tutor.assignmentservice.integration.education.EducationClient.Course;
import tutor.assignmentservice.integration.education.EducationClient.Recipient;
import static tutor.assignmentservice.assignment.HomeworkDtos.*;

@Repository
class HomeworkRepository {
    private static final String DRAFT = """
            select t.*,structure.exam_definition_id,stats.task_count,stats.max_score,
                stats.available and (structure.id is null or stats.task_count=
                    (select count(*) from exam_position where structure_version_id=structure.id)) as publishable
            from assignment_template t
            left join exam_structure_version structure on structure.id=t.exam_structure_version_id
            cross join lateral (
                select count(*) as task_count, coalesce(sum(i.max_score),0) as max_score,
                       coalesce(bool_and(b.deleted_at is null and v.publication_state='ACTIVE'),false) as available
                from template_item i join task b on b.id=i.task_id join task_version v on v.id=i.task_version_id
                where i.template_id=t.id
            ) stats where t.deleted_at is null
            """;
    private static final String SUBMISSION = """
            select s.id,s.assignment_id,s.assigned_at,s.status,s.final_score,a.title,a.teacher_id,a.teacher_name,a.comment,a.mode,a.due_at,a.task_count,a.max_score
            from submission s join assignment a on a.id=s.assignment_id
            """;

    record Candidate(UUID taskId, UUID versionId, UUID owner, int subjectId, boolean imported, boolean available, boolean manual) {}
    record ExamLayout(int subject, int minutes, List<ExamSlot> slots) {}
    record ExamSlot(UUID id, int position, int score, boolean manual) {}
    record Classification(UUID taskVersion, UUID examPosition) {}
    record ExamSettings(String mode, UUID scaleVersion, Integer minutes) {}
    record Replay(UUID templateId, String requestHash, String receipt) {}

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    HomeworkRepository(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    List<Draft> drafts(UUID teacher, Integer subject, String search, Position from, int limit) {
        return page(DRAFT + """
                and (:owner::uuid is null or t.teacher_id=:owner)
                and (:subject::integer is null or t.subject_id=:subject)
                and (:search='' or strpos(lower(t.title),lower(:search))>0)
                """,
                "t.updated_at", "t.id", from, limit,
                new MapSqlParameterSource("owner", teacher).addValue("subject", subject).addValue("search", search),
                HomeworkRepository::draftRow);
    }

    Optional<Draft> draft(UUID id, boolean lock) {
        if (lock) jdbc.queryForList("select id from assignment_template where id=? for update", UUID.class, id);
        return first(jdbc.query(DRAFT + " and t.id=?", HomeworkRepository::draftRow, id));
    }

    boolean subjectExists(int id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from subject where id=?)", Boolean.class, id));
    }

    List<Candidate> lockCandidates(List<UUID> versions) {
        if (versions.isEmpty()) return List.of();
        return named.query("""
                select t.id,v.id as version_id,t.teacher_id,t.subject_id,t.source_id is not null as imported,
                       t.deleted_at is null and v.publication_state='ACTIVE' as available,v.answer_type='FILES' as manual
                from task_version v join task t on t.id=v.task_id where v.id in (:versions) order by t.id for update of t
                """, Map.of("versions", versions), (r, n) -> new Candidate(id(r, "id"), id(r, "version_id"),
                id(r, "teacher_id"), r.getInt("subject_id"), r.getBoolean("imported"), r.getBoolean("available"), r.getBoolean("manual")));
    }

    Optional<ExamLayout> examLayout(UUID structure) {
        return first(jdbc.query("""
                select t.subject_id,v.duration_minutes from exam_structure_version v
                join exam_definition e on e.id=v.exam_definition_id join exam_type t on t.id=e.exam_type_id where v.id=?
                """, (r, n) -> new ExamLayout(r.getInt("subject_id"), r.getInt("duration_minutes"), jdbc.query("""
                        select id,position,max_score,check_mode from exam_position where structure_version_id=? order by position
                        """, (p, index) -> new ExamSlot(id(p, "id"), p.getInt("position"), p.getInt("max_score"),
                        "MANUAL".equals(p.getString("check_mode"))), structure)), structure));
    }

    Set<Classification> classifications(UUID structure, Set<UUID> versions) {
        if (versions.isEmpty()) return Set.of();
        return Set.copyOf(named.query("""
                select l.task_version_id,l.exam_position_id from task_version_exam_position l join exam_position p on p.id=l.exam_position_id
                where p.structure_version_id=:structure and l.task_version_id in (:versions)
                """, Map.of("structure", structure, "versions", versions),
                (r, n) -> new Classification(id(r, "task_version_id"), id(r, "exam_position_id"))));
    }

    boolean matchesScale(UUID scale, UUID structure) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from grading_scale_version where id=? and structure_version_id=?)
                """, Boolean.class, scale, structure));
    }

    void insertDraft(UUID id, UUID teacher, DraftInput input, Instant now) {
        jdbc.update("""
                insert into assignment_template(id,teacher_id,subject_id,title,description,revision,created_at,updated_at,exam_structure_version_id,duration_minutes)
                values (?,?,?,?,?,1,?,?,?,?)
                """, id, teacher, input.subjectId(), input.title().strip(), input.description(), time(now), time(now),
                input.examStructureVersionId(), input.durationMinutes());
    }

    void updateDraft(UUID id, DraftInput input, Instant now) {
        jdbc.update("""
                update assignment_template set subject_id=?,title=?,description=?,revision=revision+1,updated_at=?,
                    exam_structure_version_id=?,duration_minutes=? where id=?
                """, input.subjectId(), input.title().strip(), input.description(), time(now), input.examStructureVersionId(), input.durationMinutes(), id);
    }

    void replaceItems(UUID id, List<ItemInput> items, Map<UUID, Candidate> candidates) {
        jdbc.update("delete from template_item where template_id=?", id);
        jdbc.batchUpdate("insert into template_item(id,template_id,task_id,task_version_id,position,max_score,exam_position_id) values (?,?,?,?,?,?,?)",
                items.stream().map(item -> new Object[]{UUID.randomUUID(), id, candidates.get(item.taskVersionId()).taskId(),
                        item.taskVersionId(), item.position(), item.maxScore(), item.examPositionId()}).toList());
    }

    void deleteDraft(UUID id, Instant now) {
        jdbc.update("delete from template_item where template_id=?", id);
        if (Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from assignment where template_id=?)", Boolean.class, id))) {
            jdbc.update("update assignment_template set deleted_at=? where id=?", time(now), id);
        } else {
            jdbc.update("delete from assignment_template where id=?", id);
        }
    }

    List<Item> items(UUID parent, boolean published) {
        // The table and parent column are fixed by the caller's context.
        String scope = published ? "assigned_item" : "template_item";
        String key = published ? "assignment_id" : "template_id";
        return jdbc.query("""
                select i.*,v.version,v.statement,v.answer_type,t.current_version_id,t.deleted_at is not null as task_deleted
                from %s i join task_version v on v.id=i.task_version_id join task t on t.id=i.task_id
                where i.%s=? order by i.position
                """.formatted(scope, key), (r, n) -> {
            UUID version = id(r, "task_version_id");
            UUID current = id(r, "current_version_id");
            return new Item(id(r, "id"), id(r, "task_id"), version, r.getInt("version"), current,
                    r.getInt("position"), r.getInt("max_score"), id(r, "exam_position_id"), r.getString("statement"), r.getString("answer_type"),
                    r.getBoolean("task_deleted"), current != null && !current.equals(version));
        }, parent);
    }

    Set<UUID> assignedStudents(UUID template, Collection<UUID> students) {
        if (students.isEmpty()) return Set.of();
        return Set.copyOf(named.queryForList("""
                select student_id from submission where template_id=:template and student_id in (:students)
                """, Map.of("template", template, "students", students), UUID.class));
    }

    void lockPublicationKey(UUID teacher, String key) {
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?,0))", r -> {}, "homework:" + teacher + ":" + key);
    }

    Optional<Replay> replay(UUID teacher, String key) {
        return first(jdbc.query("select template_id,request_hash,receipt from assignment where teacher_id=? and idempotency_key=?",
                (r, n) -> new Replay(id(r, "template_id"), r.getString("request_hash"), r.getString("receipt")), teacher, key));
    }

    void publish(Draft draft, Receipt receipt, String teacherName, String comment, String revealPolicy,
                 String key, String hash, String receiptJson, ExamSettings exam) {
        jdbc.update("""
                insert into assignment(id,template_id,teacher_id,teacher_name,subject_id,title,comment,reveal_policy,due_at,
                    published_at,recipient_count,task_count,max_score,idempotency_key,request_hash,receipt,mode,
                    exam_structure_version_id,scale_version_id,duration_minutes)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb),?,?,?,?)
                """, receipt.id(), draft.id(), draft.teacherId(), teacherName, draft.subjectId(), receipt.title(), comment,
                revealPolicy, time(receipt.dueAt()), time(receipt.publishedAt()), receipt.recipientCount(), receipt.taskCount(),
                receipt.maxScore(), key, hash, receiptJson, exam.mode(), draft.examStructureVersionId(), exam.scaleVersion(), exam.minutes());
        jdbc.batchUpdate("insert into assigned_item(id,assignment_id,task_id,task_version_id,position,max_score,exam_position_id) values (?,?,?,?,?,?,?)",
                draft.items().stream().map(item -> new Object[]{UUID.randomUUID(), receipt.id(), item.taskId(),
                        item.taskVersionId(), item.position(), item.maxScore(), item.examPositionId()}).toList());
    }

    void insertCourses(UUID assignment, List<Course> courses) {
        jdbc.batchUpdate("insert into assignment_course(assignment_id,course_id,title) values (?,?,?)",
                courses.stream().map(course -> new Object[]{assignment, course.id(), course.title()}).toList());
    }

    void insertSubmission(UUID id, Receipt receipt, Recipient recipient, String studentName) {
        jdbc.update("""
                insert into submission(id,assignment_id,template_id,student_id,assigned_at,selected_individually,student_name,effective_deadline_at)
                values (?,?,?,?,?,?,?,?)
                """, id, receipt.id(), receipt.templateId(), recipient.studentId(), time(receipt.publishedAt()),
                recipient.selectedIndividually(), studentName, time(receipt.dueAt()));
        jdbc.batchUpdate("insert into submission_course(submission_id,assignment_id,course_id) values (?,?,?)",
                recipient.courseIds().stream().map(course -> new Object[]{id, receipt.id(), course}).toList());
    }

    List<Published> published(UUID teacher, UUID template, UUID course, String search, Position from, int limit) {
        return page("""
                select a.* from assignment a where (:owner::uuid is null or a.teacher_id=:owner)
                and (:template::uuid is null or a.template_id=:template)
                and (:course::uuid is null or exists(select 1 from assignment_course c where c.assignment_id=a.id and c.course_id=:course))
                and (:search='' or strpos(lower(a.title),lower(:search))>0)
                """, "a.published_at", "a.id", from, limit, new MapSqlParameterSource("owner", teacher)
                .addValue("template", template).addValue("course", course).addValue("search", search), HomeworkRepository::publishedRow);
    }

    Optional<Published> published(UUID id) {
        return first(jdbc.query("select * from assignment where id=?", HomeworkRepository::publishedRow, id));
    }

    List<Course> courses(UUID id) {
        return jdbc.query("select course_id,title from assignment_course where assignment_id=? order by title,course_id",
                (r,n) -> new Course(id(r, "course_id"), r.getString("title")), id);
    }

    List<Submission> submissions(UUID student, Position from, int limit) {
        return page(SUBMISSION + " where s.student_id=:student", "s.assigned_at", "s.id",
                from, limit, new MapSqlParameterSource("student", student), HomeworkRepository::submissionRow);
    }

    private <T> List<T> page(String sql, String date, String id, Position from, int limit, MapSqlParameterSource parameters, RowMapper<T> mapper) {
        if (from != null) {
            sql += " and (" + date + "," + id + ") < (:date,:id)";
            parameters.addValue("date", time(from.createdAt())).addValue("id", from.id());
        }
        return named.query(sql + " order by " + date + " desc," + id + " desc limit :limit", parameters.addValue("limit", limit), mapper);
    }

    private static Draft draftRow(ResultSet r, int n) throws SQLException {
        return new Draft(id(r, "id"), id(r, "teacher_id"), r.getInt("subject_id"), r.getString("title"),
                r.getString("description"), r.getInt("revision"), id(r, "exam_structure_version_id"), id(r, "exam_definition_id"),
                r.getInt("task_count"), r.getInt("max_score"),
                r.getBoolean("publishable"), instant(r, "created_at"), instant(r, "updated_at"), null,
                r.getObject("duration_minutes", Integer.class));
    }

    private static Published publishedRow(ResultSet r, int n) throws SQLException {
        return new Published(id(r, "id"), id(r, "template_id"), id(r, "teacher_id"), r.getString("title"),
                r.getString("comment"), r.getString("mode"), "ACTIVE", r.getString("reveal_policy"), instant(r, "due_at"),
                instant(r, "published_at"), r.getInt("task_count"), r.getInt("max_score"), r.getInt("recipient_count"),
                id(r, "exam_structure_version_id"), id(r, "scale_version_id"), r.getObject("duration_minutes", Integer.class), null, null);
    }

    private static Submission submissionRow(ResultSet r, int n) throws SQLException {
        return new Submission(id(r, "id"), id(r, "assignment_id"), r.getString("title"),
                new Teacher(id(r, "teacher_id"), r.getString("teacher_name")), r.getString("comment"), r.getString("mode"),
                instant(r, "due_at"), instant(r, "assigned_at"), r.getInt("task_count"), r.getInt("max_score"),
                r.getString("status"), r.getObject("final_score", Integer.class));
    }

    private static <T> Optional<T> first(List<T> rows) { return rows.stream().findFirst(); }
    private static UUID id(ResultSet r, String field) throws SQLException { return r.getObject(field, UUID.class); }
    private static Instant instant(ResultSet r, String field) throws SQLException { return r.getObject(field, OffsetDateTime.class).toInstant(); }
    private static OffsetDateTime time(Instant instant) { return instant.atOffset(ZoneOffset.UTC); }
}
