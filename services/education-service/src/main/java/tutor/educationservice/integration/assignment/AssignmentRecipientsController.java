package tutor.educationservice.integration.assignment;

import lombok.RequiredArgsConstructor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import tutor.educationservice.course.CourseRepository;
import tutor.educationservice.course.CourseStudentRepository;
import static tutor.educationservice.course.Course.DeletionState.ACTIVE;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tutor.educationservice.common.error.ApiException;

@RestController
@RequestMapping("/internal/v1")
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
@RequiredArgsConstructor
public class AssignmentRecipientsController {
    private final CourseRepository courses;
    private final CourseStudentRepository students;
    private final Clock clock;

    public record Selection(@NotNull UUID teacherId, @NotNull Set<@NotNull UUID> courseIds, @NotNull Set<@NotNull UUID> studentIds) {}
    public record Recipient(UUID studentId, Set<UUID> courseIds, boolean selectedIndividually) {}
    public record Snapshot(Instant resolvedAt, List<CourseRepository.Summary> courses, List<Recipient> recipients,
                           Set<UUID> invalidCourseIds, Set<UUID> ineligibleStudentIds) {}
    public record Membership(boolean enrolled) {}

    @GetMapping("/teachers/{teacherId}/students/{studentId}/membership")
    public Membership membership(@PathVariable UUID teacherId, @PathVariable UUID studentId) {
        return new Membership(!students.enrolledWith(teacherId, Set.of(studentId)).isEmpty());
    }

    @PostMapping("/assignment-recipients/resolve")
    public Snapshot resolve(@Valid @RequestBody Selection request) {
        if (request.courseIds().size() > 20 || request.studentIds().size() > 500) throw limit();
        var selected = courses.findByTeacherIdAndDeletionStateAndIdInOrderById(request.teacherId(), ACTIVE, request.courseIds());
        var invalid = new LinkedHashSet<>(request.courseIds());
        selected.forEach(c -> invalid.remove(c.id()));
        var origins = new LinkedHashMap<UUID, Set<UUID>>();
        if (!selected.isEmpty()) {
            try (var rows = students.memberships(selected.stream().map(CourseRepository.Summary::id).toList())) {
                rows.forEach(row -> {
                    origins.computeIfAbsent(row.studentId(), id -> new LinkedHashSet<>()).add(row.courseId());
                    if (origins.size() > 500) throw limit();
                });
            }
        }
        var ineligible = new LinkedHashSet<>(request.studentIds());
        if (!ineligible.isEmpty()) {
            var enrolled = students.enrolledWith(request.teacherId(), request.studentIds());
            ineligible.removeAll(enrolled);
            enrolled.forEach(id -> origins.putIfAbsent(id, Set.of()));
        }
        if (origins.size() > 500) throw limit();
        var recipients = origins.entrySet().stream().map(e -> new Recipient(e.getKey(), e.getValue(),
                request.studentIds().contains(e.getKey()))).toList();
        return new Snapshot(clock.instant(), selected, recipients, invalid, ineligible);
    }

    private static ApiException limit() {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "RECIPIENT_LIMIT", "Recipient selection exceeds limit");
    }
}
