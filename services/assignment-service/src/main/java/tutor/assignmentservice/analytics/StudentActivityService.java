package tutor.assignmentservice.analytics;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tutor.assignmentservice.bank.TaskQueries;
import tutor.assignmentservice.security.CurrentUser;

@Service
class StudentActivityService {
    private final StudentActivityRepository students;
    private final StudentActivityDayRepository days;
    private final StudentTaskActivityRepository taskActivity;
    private final TaskQueries tasks;
    private final Clock clock;

    StudentActivityService(StudentActivityRepository students, StudentActivityDayRepository days,
                           StudentTaskActivityRepository taskActivity, TaskQueries tasks, Clock clock) {
        this.students = students;
        this.days = days;
        this.taskActivity = taskActivity;
        this.tasks = tasks;
        this.clock = clock;
    }

    @Transactional
    public void observe(UUID studentId, int elapsedMillis) {
        students.ensureExists(studentId);
        var student = students.findByStudentId(studentId).orElseThrow();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant previous = student.lastSeenAt;
        if (previous != null && !now.isAfter(previous)) return;

        student.lastSeenAt = now;
        boolean visit = ActivityWindow.newVisit(previous, now);
        long activeMillis = ActivityWindow.activeMillis(previous, now, elapsedMillis);
        if (!visit && activeMillis == 0) return;

        var key = new StudentActivityDay.Key(studentId, now.atOffset(ZoneOffset.UTC).toLocalDate());
        var day = days.findById(key).orElseGet(() -> new StudentActivityDay(key));
        if (visit) day.visits++;
        day.activeMillis += activeMillis;
        days.save(day);
    }

    @Transactional
    public void observeTask(UUID taskId, UUID versionId, CurrentUser student, int elapsedMillis) {
        tasks.requireCurrentVersion(taskId, versionId, student);
        var key = new StudentTaskActivity.Key(student.id(), taskId);
        if (taskActivity.insertIfAbsent(student.id(), taskId, versionId, clock.instant().truncatedTo(ChronoUnit.MICROS)) == 1) {
            return;
        }
        var row = taskActivity.lockById(key).orElseThrow();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!now.isAfter(row.lastSeenAt)) return;
        row.activeMillis += ActivityWindow.activeMillis(row.lastSeenAt, now, elapsedMillis);
        row.lastSeenAt = now;
        row.taskVersionId = versionId;
    }
}
