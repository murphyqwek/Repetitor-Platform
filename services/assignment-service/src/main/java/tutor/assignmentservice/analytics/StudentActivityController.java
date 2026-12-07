package tutor.assignmentservice.analytics;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tutor.assignmentservice.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/activity/me")
@PreAuthorize("hasRole('STUDENT')")
class StudentActivityController {
    record Pulse(@PositiveOrZero @Max(ActivityWindow.MAX_SAMPLE_MILLIS) int elapsedMillis) {}
    record TaskPulse(@NotNull UUID versionId, @PositiveOrZero @Max(ActivityWindow.MAX_SAMPLE_MILLIS) int elapsedMillis) {}

    private final StudentActivityService activity;

    StudentActivityController(StudentActivityService activity) {
        this.activity = activity;
    }

    @PostMapping("/heartbeat")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void heartbeat(@Valid @RequestBody Pulse pulse) {
        activity.observe(CurrentUser.get().id(), pulse.elapsedMillis());
    }

    @PostMapping("/tasks/{taskId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void taskHeartbeat(@PathVariable UUID taskId, @Valid @RequestBody TaskPulse pulse) {
        activity.observeTask(taskId, pulse.versionId(), CurrentUser.get(), pulse.elapsedMillis());
    }
}
