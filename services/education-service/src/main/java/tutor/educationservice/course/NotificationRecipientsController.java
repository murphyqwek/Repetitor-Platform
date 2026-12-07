package tutor.educationservice.course;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tutor.educationservice.common.error.ApiException;
import tutor.educationservice.common.pagination.CursorCodec;

@RestController
public class NotificationRecipientsController {
    private final CourseRepository courses;
    private final CourseStudentRepository students;
    private final CursorCodec cursors;

    public NotificationRecipientsController(CourseRepository courses, CourseStudentRepository students, CursorCodec cursors) {
        this.courses = courses;
        this.students = students;
        this.cursors = cursors;
    }

    public record Request(@NotNull UUID courseId, String cursor, Integer limit,
                          @Size(max = 100) Set<@NotNull UUID> onlyStudentIds) {}
    public record Result(List<UUID> studentIds, String nextCursor) {}

    @PostMapping("/internal/v1/notifications/education/recipients")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Result recipients(@Valid @RequestBody Request request) {
        UUID courseId = request.courseId();
        if (courses.findByIdAndDeletionState(courseId, Course.DeletionState.ACTIVE).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "COURSE_NOT_FOUND", "Course not found");
        }
        if (request.onlyStudentIds() != null) {
            if (request.cursor() != null || request.limit() != null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECIPIENT_FILTER", "Use a cursor or student IDs");
            }
            return new Result(request.onlyStudentIds().isEmpty() ? List.of()
                    : students.matchingStudentIds(courseId, request.onlyStudentIds()), null);
        }
        int limit = CursorCodec.limit(request.limit(), 100);
        String scope = "notification-roster:v1:" + courseId + ":enrolledAtDesc,studentIdDesc";
        var after = request.cursor() == null ? null : cursors.decode(request.cursor(), scope);
        var rows = students.page(courseId, after == null ? null : after.createdAt(), after == null ? null : after.id(), limit + 1);
        var items = rows.subList(0, Math.min(limit, rows.size()));
        String next = null;
        if (rows.size() > limit) {
            var last = items.get(items.size() - 1);
            next = cursors.encode(new CursorCodec.Position(last.enrolledAt(), last.id().studentId()), scope);
        }
        return new Result(items.stream().map(row -> row.id().studentId()).toList(), next);
    }
}
