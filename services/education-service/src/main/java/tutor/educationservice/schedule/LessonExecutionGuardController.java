package tutor.educationservice.schedule;

import lombok.RequiredArgsConstructor;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/v1/lessons/execution-guards")
@RequiredArgsConstructor
class LessonExecutionGuardController {
    private final LessonExecutionGuards guards;

    @PostMapping
    ResponseEntity<LessonExecutionGuards.State> reserve(@Valid @RequestBody LessonExecutionGuards.Request request) {
        var result = guards.reserve(request);
        return ResponseEntity.status(result.created() ? 201 : 200).cacheControl(CacheControl.noStore()).body(result.state());
    }

    @GetMapping("/{attemptId}")
    ResponseEntity<LessonExecutionGuards.State> get(@PathVariable UUID attemptId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(guards.get(attemptId));
    }

    @DeleteMapping("/{attemptId}")
    ResponseEntity<Void> release(@PathVariable UUID attemptId) {
        guards.release(attemptId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
