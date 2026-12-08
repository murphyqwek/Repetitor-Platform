package tutor.assignmentservice.assignment;

import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import tutor.assignmentservice.exam.CatalogDtos.Page;
import tutor.assignmentservice.security.CurrentUser;
import static tutor.assignmentservice.assignment.HomeworkDtos.*;

@RestController
@RequestMapping("/api/v1")
@PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
public class HomeworkController {
    private final Homework homework;
    HomeworkController(Homework homework) {
        this.homework = homework;
    }

    @GetMapping("/assignment-templates")
    public ResponseEntity<Page<Draft>> drafts(@RequestParam(required = false) UUID teacherId,
                                             @RequestParam(required = false) Integer subjectId,
                                             @RequestParam(required = false) String search,
                                             @RequestParam(required = false) Integer limit,
                                             @RequestParam(required = false) String cursor) {
        return read(homework.drafts(CurrentUser.get(), teacherId, subjectId, search, limit, cursor));
    }

    @PostMapping("/assignment-templates")
    @PreAuthorize("hasRole('TEACHER')")
    public ResponseEntity<Draft> create(@Valid @RequestBody DraftInput input) {
        var draft = homework.create(CurrentUser.get(), input);
        return created("/assignment-templates/", draft.id(), draft);
    }

    @GetMapping("/assignment-templates/{id}")
    public ResponseEntity<Draft> draft(@PathVariable UUID id) {
        return read(homework.draft(id, CurrentUser.get()));
    }

    @PutMapping("/assignment-templates/{id}")
    public ResponseEntity<Draft> update(@PathVariable UUID id, @Valid @RequestBody DraftInput input) {
        return read(homework.update(id, CurrentUser.get(), input));
    }

    @DeleteMapping("/assignment-templates/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        homework.delete(id, CurrentUser.get());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/assignment-templates/{id}/copy")
    @PreAuthorize("hasRole('TEACHER')")
    public ResponseEntity<Draft> copy(@PathVariable UUID id, @Valid @RequestBody CopyInput input) {
        var draft = homework.copy(id, CurrentUser.get(), input);
        return created("/assignment-templates/", draft.id(), draft);
    }

    @PostMapping("/assignment-templates/{id}/publication-preview")
    @PreAuthorize("hasRole('TEACHER')")
    public ResponseEntity<Preview> preview(@PathVariable UUID id, @Valid @RequestBody Selection input) {
        return read(homework.preview(id, CurrentUser.get(), input));
    }

    @PostMapping("/assignment-templates/{id}/publish")
    @PreAuthorize("hasRole('TEACHER')")
    public ResponseEntity<Receipt> publish(@PathVariable UUID id, @Valid @RequestBody PublishInput input,
                                           @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        var receipt = homework.publish(id, CurrentUser.get(), key, input);
        return created("/assignments/", receipt.id(), receipt);
    }

    @GetMapping("/assignments")
    public ResponseEntity<Page<Published>> published(@RequestParam(required = false) UUID teacherId,
                                                    @RequestParam(required = false) UUID templateId,
                                                    @RequestParam(required = false) UUID courseId,
                                                    @RequestParam(required = false) String search,
                                                    @RequestParam(required = false) Integer limit,
                                                    @RequestParam(required = false) String cursor) {
        return read(homework.published(CurrentUser.get(), teacherId, templateId, courseId, search, limit, cursor));
    }

    @GetMapping("/assignments/{id}")
    public ResponseEntity<Published> published(@PathVariable UUID id) {
        return read(homework.published(id, CurrentUser.get()));
    }

    @GetMapping("/submissions/my")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<Page<Submission>> submissions(@RequestParam(required = false) Integer limit,
                                                       @RequestParam(required = false) String cursor) {
        return read(homework.submissions(CurrentUser.get(), limit, cursor));
    }

    private static <T> ResponseEntity<T> created(String path, UUID id, T result) {
        return ResponseEntity.created(URI.create("/api/v1" + path + id)).cacheControl(CacheControl.noStore()).body(result);
    }

    private static <T> ResponseEntity<T> read(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
