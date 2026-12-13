package tutor.assignmentservice.practice;

import lombok.RequiredArgsConstructor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tutor.assignmentservice.bank.TaskQueries;
import tutor.assignmentservice.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/tasks/{id}/solve")
@PreAuthorize("hasRole('STUDENT')")
@RequiredArgsConstructor
class TaskPracticeController {
    record Submission(@NotNull UUID versionId, @NotNull JsonNode answer) {}

    private final TaskPractice practice;

    @PostMapping
    ResponseEntity<TaskQueries.Grade> submit(@PathVariable UUID id, @Valid @RequestBody Submission input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(practice.submit(id, input.versionId(), input.answer(), CurrentUser.get()));
    }
}
