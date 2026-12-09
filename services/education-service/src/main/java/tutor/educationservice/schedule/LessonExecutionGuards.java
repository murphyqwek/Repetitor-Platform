package tutor.educationservice.schedule;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tutor.educationservice.common.error.ApiException;
import tutor.educationservice.course.Course;
import tutor.educationservice.course.CourseRepository;

@Service
class LessonExecutionGuards {
    record Ref(@NotNull UUID courseId, @NotNull String lessonType, UUID singleLessonId, UUID seriesId, LocalDate originalDate) {
        UUID occurrenceId() {
            if ("SINGLE".equals(lessonType) && singleLessonId != null && seriesId == null && originalDate == null) {
                return singleLessonId;
            }
            if ("RECURRING".equals(lessonType) && singleLessonId == null && seriesId != null && originalDate != null) {
                return seriesId;
            }
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid lesson reference");
        }
    }

    record Request(@NotNull UUID attemptId, @Valid @NotNull Ref lessonRef, @NotNull UUID teacherId) {}
    record State(UUID attemptId, String guardState, Ref lessonRef, UUID teacherId, Instant startsAt, Instant endsAt) {}
    record Reservation(State state, boolean created) {}

    private final JdbcTemplate jdbc;
    private final CourseRepository courses;
    private final CalendarService calendar;
    private final Clock clock;

    LessonExecutionGuards(JdbcTemplate jdbc, CourseRepository courses, CalendarService calendar, Clock clock) {
        this.jdbc = jdbc;
        this.courses = courses;
        this.calendar = calendar;
        this.clock = clock;
    }

    @Transactional
    public Reservation reserve(Request request) {
        var ref = request.lessonRef();
        UUID lessonId = ref.occurrenceId();
        lockAttempt(request.attemptId());
        var existing = find(request.attemptId());
        if (existing != null) {
            if ("RELEASED".equals(existing.guardState())) throw conflict("GUARD_RELEASED", "Reservation was released");
            if (!ref.equals(existing.lessonRef()) || !request.teacherId().equals(existing.teacherId())) {
                throw conflict("GUARD_ATTEMPT_CONFLICT", "Reservation belongs to a different request");
            }
        }
        // Schedule edits already lock this course row before checking the guard.
        var course = courses.findForUpdate(ref.courseId(), Course.DeletionState.ACTIVE)
                .filter(row -> row.teacherId().equals(request.teacherId()))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Course not found"));
        if (existing != null) return new Reservation(existing, false);

        var lesson = calendar.occurrence(ref.courseId(), lessonId, ref.originalDate());
        var now = clock.instant();
        if (now.isBefore(lesson.startsAt().minusSeconds(900)) || !now.isBefore(lesson.endsAt())) {
            throw conflict("LESSON_OUTSIDE_START_WINDOW", "Lesson is outside the start window");
        }
        if (isReserved(ref.courseId(), lessonId, ref.originalDate())) {
            throw conflict("LESSON_ALREADY_RESERVED", "Lesson already has a reservation");
        }
        jdbc.update("""
                INSERT INTO lesson_execution_guard (attempt_id, course_id, lesson_id, original_date, teacher_id, starts_at, ends_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, request.attemptId(), ref.courseId(), lessonId, ref.originalDate(), course.teacherId(),
                lesson.startsAt().atOffset(ZoneOffset.UTC), lesson.endsAt().atOffset(ZoneOffset.UTC));
        return new Reservation(new State(request.attemptId(), "ACTIVE", ref, course.teacherId(), lesson.startsAt(), lesson.endsAt()), true);
    }

    @Transactional(readOnly = true)
    public State get(UUID attemptId) {
        var state = find(attemptId);
        if (state == null) throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Reservation not found");
        return state;
    }

    @Transactional
    public void release(UUID attemptId) {
        lockAttempt(attemptId);
        jdbc.update("""
                INSERT INTO lesson_execution_guard (attempt_id, released_at) VALUES (?, now())
                ON CONFLICT (attempt_id) DO UPDATE SET released_at = now()
                WHERE lesson_execution_guard.released_at IS NULL
                """, attemptId);
    }

    void requireEditable(UUID courseId, UUID lessonId, LocalDate originalDate) {
        if (isReserved(courseId, lessonId, originalDate)) throw lessonInProgress();
    }

    void requireStoppable(UUID courseId, UUID seriesId, LocalDate date) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM lesson_execution_guard
                    WHERE course_id = ? AND lesson_id = ? AND original_date >= ? AND released_at IS NULL)
                """, Boolean.class, courseId, seriesId, date))) throw lessonInProgress();
    }

    private boolean isReserved(UUID courseId, UUID lessonId, LocalDate originalDate) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM lesson_execution_guard
                    WHERE course_id = ? AND lesson_id = ? AND original_date IS NOT DISTINCT FROM CAST(? AS date)
                        AND released_at IS NULL)
                """, Boolean.class, courseId, lessonId, originalDate));
    }

    private void lockAttempt(UUID attemptId) {
        jdbc.query("SELECT pg_advisory_xact_lock(?)", rows -> { return null; },
                attemptId.getMostSignificantBits() ^ attemptId.getLeastSignificantBits());
    }

    private State find(UUID attemptId) {
        return jdbc.query("SELECT * FROM lesson_execution_guard WHERE attempt_id = ?", (rows, index) -> {
            UUID courseId = rows.getObject("course_id", UUID.class);
            UUID lessonId = rows.getObject("lesson_id", UUID.class);
            var originalDate = rows.getObject("original_date", LocalDate.class);
            var ref = courseId == null ? null : originalDate == null ? new Ref(courseId, "SINGLE", lessonId, null, null)
                    : new Ref(courseId, "RECURRING", null, lessonId, originalDate);
            return new State(attemptId, rows.getObject("released_at") == null ? "ACTIVE" : "RELEASED", ref,
                    rows.getObject("teacher_id", UUID.class),
                    instant(rows.getObject("starts_at", OffsetDateTime.class)),
                    instant(rows.getObject("ends_at", OffsetDateTime.class)));
        }, attemptId).stream().findFirst().orElse(null);
    }

    private static Instant instant(OffsetDateTime value) { return value == null ? null : value.toInstant(); }

    private static ApiException lessonInProgress() {
        return conflict("LESSON_IN_PROGRESS", "Сначала завершите онлайн-занятие.");
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }
}
