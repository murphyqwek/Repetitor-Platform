package tutor.assignmentservice.submission;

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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tutor.assignmentservice.bank.AnswerType;
import tutor.assignmentservice.bank.BankDtos.Image;
import tutor.assignmentservice.bank.TaskQueries.Download;
import tutor.assignmentservice.common.pagination.CursorCodec.Position;
import tutor.assignmentservice.exam.ExamScoreConverter.Score;
import static tutor.assignmentservice.submission.SubmissionDtos.*;

@Repository
class SubmissionRepository {
    private static final String WORK = """
            select s.*,a.title,a.teacher_id,a.teacher_name,a.comment,a.due_at,a.reveal_policy,a.task_count,a.max_score,
                a.mode,a.duration_minutes,a.scale_version_id
            from submission s join assignment a on a.id=s.assignment_id
            """;
    private static final String ITEMS = """
            select i.*,v.statement,v.explanation,v.answer_type,v.answer_config,v.correct_answer,h.body,h.revision,h.updated_at,
                   h.automatic_score,h.manual_score,h.comment
            from assigned_item i join task_version v on v.id=i.task_version_id
            left join homework_answer h on h.item_id=i.id and h.submission_id=?
            where i.assignment_id=?
            """;
    private static final String ATTACHMENTS = """
            from homework_attachment l join stored_file f on f.id=l.file_id and f.state='ATTACHED'
            where l.submission_id=?
            """;
    private static final String IMAGES = """
            from assigned_item i join task_version_file l on l.task_version_id=i.task_version_id
            join stored_file f on f.id=l.file_id and f.state='ATTACHED' and f.purpose='TASK_IMAGE'
            where i.assignment_id=?
            """;

    enum Status { NOT_STARTED, IN_PROGRESS, SUBMITTED, IN_REVIEW, REVIEWED, MISSED }
    record Row(UUID id, UUID assignment, UUID student, String studentName, UUID teacher, String teacherName,
               String title, String comment, Status status, Instant due, Instant assigned, Instant started, Instant submitted,
               Instant reviewed, String reveal, int taskCount, int maxScore, Integer automatic, Integer score,
               String teacherComment, int reviewRevision, long eventSequence, String mode, Integer durationMinutes,
               Instant effectiveDeadline, UUID scaleVersion, Integer testScore, Integer schoolMark) {}
    record Task(UUID id, int position, int maximum, AnswerType type, String statement, JsonNode config, JsonNode correct,
                String explanation, Answer answer, Integer automatic, Integer manual, String comment) {
        Integer score() { return manual == null ? automatic : manual; }
    }
    record TaskImage(UUID item, Image image, boolean statement, boolean explanation) {}
    record TaskAttachment(UUID item, Attachment attachment) {}

    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private final ObjectMapper json;

    SubmissionRepository(JdbcTemplate db, NamedParameterJdbcTemplate named, ObjectMapper json) {
        this.db = db;
        this.named = named;
        this.json = json;
    }

    Optional<Row> find(UUID id, boolean lock) {
        return first(db.query(WORK + " where s.id=?" + (lock ? " for update of s" : ""), SubmissionRepository::row, id));
    }

    Optional<Row> expired(Instant now) {
        return first(db.query(WORK + """
                where s.effective_deadline_at<=? and s.status in ('NOT_STARTED','IN_PROGRESS')
                order by s.effective_deadline_at,s.id limit 1 for update of s skip locked
                """, SubmissionRepository::row, time(now)));
    }

    List<Row> reviews(UUID teacher, UUID assignment, boolean queue, Position cursor, int limit) {
        var params = new MapSqlParameterSource("teacher", teacher).addValue("assignment", assignment).addValue("limit", limit);
        String sql = WORK + """
                where s.submitted_at is not null and (:teacher::uuid is null or a.teacher_id=:teacher)
                    and (:assignment::uuid is null or s.assignment_id=:assignment)
                """;
        if (queue) sql += " and s.status in ('SUBMITTED','IN_REVIEW')";
        if (cursor != null) {
            sql += " and (s.submitted_at,s.id) " + (queue ? ">" : "<") + " (:submitted,:id)";
            params.addValue("submitted", time(cursor.createdAt())).addValue("id", cursor.id());
        }
        return named.query(sql + (queue ? " order by s.submitted_at,s.id" : " order by s.submitted_at desc,s.id desc") + " limit :limit",
                params, SubmissionRepository::row);
    }

    List<Task> tasks(Row work) {
        return db.query(ITEMS + " order by i.position", this::task, work.id(), work.assignment());
    }

    Optional<Task> task(Row work, UUID item) {
        return first(db.query(ITEMS + " and i.id=?", this::task, work.id(), work.assignment(), item));
    }

    List<TaskImage> images(Row work) {
        return db.query("select i.id as item_id,f.*,l.used_in_statement,l.used_in_explanation " + IMAGES + " order by f.id",
                (r, n) -> {
                    UUID item = uuid(r, "item_id"), file = uuid(r, "id");
                    return new TaskImage(item, new Image(file, r.getString("original_name"), r.getString("mime_type"),
                            r.getLong("size_bytes"), itemPath(work.id(), item) + "/images/" + file + "/content"),
                            r.getBoolean("used_in_statement"), r.getBoolean("used_in_explanation"));
                }, work.assignment());
    }

    Optional<Download> image(Row work, UUID item, UUID file, boolean solutions) {
        return first(db.query("select f.* " + IMAGES + " and i.id=? and f.id=? and (l.used_in_statement or (? and l.used_in_explanation))",
                SubmissionRepository::download, work.assignment(), item, file, solutions));
    }

    List<TaskAttachment> attachments(Row work) {
        return db.query("select l.id as attachment_id,l.item_id,l.position,f.* " + ATTACHMENTS + " order by l.position",
                (r, n) -> {
                    UUID item = uuid(r, "item_id"), id = uuid(r, "attachment_id");
                    return new TaskAttachment(item, new Attachment(id, r.getString("original_name"),
                            r.getString("mime_type"), r.getLong("size_bytes"), r.getInt("position"),
                            itemPath(work.id(), item) + "/attachments/" + id + "/content"));
                }, work.id());
    }

    Optional<Download> attachment(Row work, UUID item, UUID attachment) {
        return first(db.query("select f.* " + ATTACHMENTS + " and l.item_id=? and l.id=?", SubmissionRepository::download,
                work.id(), item, attachment));
    }

    static String itemPath(UUID submission, UUID item) { return "/api/v1/submissions/" + submission + "/items/" + item; }

    void start(Row work, Instant now, Instant deadline) {
        db.update("update submission set status='IN_PROGRESS',started_at=?,effective_deadline_at=? where id=?",
                time(now), time(deadline), work.id());
    }

    void save(Row work, Task task, JsonNode body, Instant now) {
        db.update("""
                insert into homework_answer(submission_id,item_id,assignment_id,body,revision,updated_at) values (?,?,?,cast(? as jsonb),1,?)
                on conflict(submission_id,item_id) do update set body=excluded.body,revision=homework_answer.revision+1,updated_at=excluded.updated_at
                """, work.id(), task.id(), work.assignment(), body == null ? null : json.writeValueAsString(body), time(now));
    }

    void attach(Row work, UUID item, UUID id, UUID file, int position) {
        db.update("insert into homework_attachment(id,submission_id,item_id,assignment_id,file_id,position) values (?,?,?,?,?,?)",
                id, work.id(), item, work.assignment(), file, position);
    }

    Optional<UUID> detach(Row work, UUID item, UUID attachment) {
        return first(db.queryForList("""
                delete from homework_attachment where submission_id=? and item_id=? and id=? returning file_id
                """, UUID.class, work.id(), item, attachment));
    }

    void score(Row work, Task task, Integer automatic) {
        db.update("""
                insert into homework_answer(submission_id,item_id,assignment_id,automatic_score) values (?,?,?,?)
                on conflict(submission_id,item_id) do update set automatic_score=excluded.automatic_score
                """, work.id(), task.id(), work.assignment(), automatic);
    }

    void submit(Row work, Instant now, int score, boolean manual, Score converted) {
        db.update("""
                update submission set status=?,submitted_at=?,automatic_score=?,final_score=?,reviewed_at=?,test_score=?,school_mark=?,
                    event_sequence=event_sequence+1 where id=?
                """, manual ? "SUBMITTED" : "REVIEWED", time(now), score, manual ? null : score, manual ? null : time(now),
                converted.testScore(), converted.schoolMark(), work.id());
    }

    void miss(Row work) {
        db.update("update submission set status='MISSED' where id=?", work.id());
    }

    void startReview(Row work) {
        db.update("update submission set status='IN_REVIEW',review_revision=review_revision+1 where id=?", work.id());
    }

    void grade(Row work, UUID item, Integer score, String comment) {
        db.update("update homework_answer set manual_score=?,comment=? where submission_id=? and item_id=?",
                score, comment, work.id(), item);
    }

    void updateReview(Row work, String comment) {
        db.update("update submission set teacher_comment=?,review_revision=review_revision+1 where id=?", comment, work.id());
    }

    void publishReview(Row work, UUID reviewer, Instant now, int score, Score converted) {
        db.update("""
                update submission set status='REVIEWED',final_score=?,reviewed_at=?,reviewed_by=?,test_score=?,school_mark=?,
                    review_revision=review_revision+1,event_sequence=event_sequence+1 where id=?
                """, score, time(now), reviewer, converted.testScore(), converted.schoolMark(), work.id());
    }

    void correctReview(Row work, UUID reviewer, int score, String comment, Score converted) {
        db.update("""
                update submission set final_score=?,reviewed_by=?,teacher_comment=?,test_score=?,school_mark=?,
                    review_revision=review_revision+1,event_sequence=event_sequence+1 where id=?
                """, score, reviewer, comment, converted.testScore(), converted.schoolMark(), work.id());
    }

    private Task task(ResultSet r, int n) throws SQLException {
        return new Task(uuid(r, "id"), r.getInt("position"), r.getInt("max_score"), AnswerType.valueOf(r.getString("answer_type")),
                r.getString("statement"), parse(r, "answer_config"), parse(r, "correct_answer"), r.getString("explanation"),
                new Answer(parse(r, "body"), r.getInt("revision"), instant(r, "updated_at")),
                r.getObject("automatic_score", Integer.class), r.getObject("manual_score", Integer.class), r.getString("comment"));
    }

    private static Row row(ResultSet r, int n) throws SQLException {
        return new Row(uuid(r, "id"), uuid(r, "assignment_id"), uuid(r, "student_id"), r.getString("student_name"),
                uuid(r, "teacher_id"), r.getString("teacher_name"), r.getString("title"), r.getString("comment"),
                Status.valueOf(r.getString("status")), instant(r, "due_at"), instant(r, "assigned_at"), instant(r, "started_at"),
                instant(r, "submitted_at"), instant(r, "reviewed_at"), r.getString("reveal_policy"), r.getInt("task_count"),
                r.getInt("max_score"), r.getObject("automatic_score", Integer.class), r.getObject("final_score", Integer.class),
                r.getString("teacher_comment"), r.getInt("review_revision"), r.getLong("event_sequence"), r.getString("mode"),
                r.getObject("duration_minutes", Integer.class), instant(r, "effective_deadline_at"), uuid(r, "scale_version_id"),
                r.getObject("test_score", Integer.class), r.getObject("school_mark", Integer.class));
    }

    private JsonNode parse(ResultSet r, String field) throws SQLException {
        String value = r.getString(field);
        return value == null ? null : json.readTree(value);
    }
    private static Download download(ResultSet r, int n) throws SQLException {
        return new Download(r.getString("object_key"), r.getString("original_name"), r.getString("mime_type"), r.getLong("size_bytes"));
    }
    private static UUID uuid(ResultSet r, String field) throws SQLException { return r.getObject(field, UUID.class); }
    private static Instant instant(ResultSet r, String field) throws SQLException {
        var value = r.getObject(field, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
    private static OffsetDateTime time(Instant instant) { return instant.atOffset(ZoneOffset.UTC); }
    private static <T> Optional<T> first(List<T> rows) { return rows.stream().findFirst(); }
}
