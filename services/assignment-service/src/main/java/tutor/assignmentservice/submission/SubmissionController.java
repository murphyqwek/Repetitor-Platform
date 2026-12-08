package tutor.assignmentservice.submission;

import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import tutor.assignmentservice.common.error.ApiException;
import tutor.assignmentservice.exam.CatalogDtos.Page;
import tutor.assignmentservice.security.CurrentUser;
import tutor.assignmentservice.storage.FileDownload;
import static tutor.assignmentservice.submission.SubmissionDtos.*;
import static tutor.assignmentservice.submission.SubmissionRepository.itemPath;

@RestController
@RequestMapping("/api/v1")
@PreAuthorize("hasRole('STUDENT')")
public class SubmissionController {
    private final HomeworkSubmissions submissions;
    private final FileDownload files;

    SubmissionController(HomeworkSubmissions submissions, FileDownload files) {
        this.submissions = submissions;
        this.files = files;
    }

    @GetMapping("/submissions/{id}")
    public ResponseEntity<Work> detail(@PathVariable UUID id) {
        return read(submissions.studentWork(id, CurrentUser.get()));
    }

    @PostMapping("/submissions/{id}/start")
    public ResponseEntity<Work> start(@PathVariable UUID id) {
        return read(submissions.start(id, CurrentUser.get()));
    }

    @PutMapping("/submissions/{id}/items/{item}/answer")
    public ResponseEntity<Answer> save(@PathVariable UUID id, @PathVariable UUID item, @Valid @RequestBody WriteAnswer answer) {
        return read(submissions.save(id, item, CurrentUser.get(), answer));
    }

    @PostMapping(value = "/submissions/{id}/items/{item}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Attachment> attach(@PathVariable UUID id, @PathVariable UUID item, @RequestPart("file") MultipartFile file) {
        var attachment = submissions.upload(id, item, CurrentUser.get(), file);
        return ResponseEntity.created(URI.create(itemPath(id, item) + "/attachments/" + attachment.id() + "/content"))
                .cacheControl(CacheControl.noStore()).body(attachment);
    }

    @DeleteMapping("/submissions/{id}/items/{item}/attachments/{attachment}")
    public ResponseEntity<Void> detach(@PathVariable UUID id, @PathVariable UUID item, @PathVariable UUID attachment) {
        submissions.detach(id, item, attachment, CurrentUser.get());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/submissions/{id}/submit")
    public ResponseEntity<Work> submit(@PathVariable UUID id) {
        var work = submissions.submit(id, CurrentUser.get());
        if ("MISSED".equals(work.status())) throw new ApiException(HttpStatus.CONFLICT, "DEADLINE_EXPIRED", "The homework deadline has passed");
        return read(work);
    }

    @GetMapping("/submissions/{id}/items/{item}/images/{file}/content")
    @PreAuthorize("hasAnyRole('STUDENT','TEACHER','ADMIN')")
    public ResponseEntity<InputStreamResource> image(@PathVariable UUID id, @PathVariable UUID item, @PathVariable UUID file) {
        var image = submissions.image(id, item, file, CurrentUser.get());
        return files.response(image.key(), image.name(), image.mimeType(), image.size());
    }

    @GetMapping("/submissions/{id}/items/{item}/attachments/{attachment}/content")
    @PreAuthorize("hasAnyRole('STUDENT','TEACHER','ADMIN')")
    public ResponseEntity<InputStreamResource> attachment(@PathVariable UUID id, @PathVariable UUID item, @PathVariable UUID attachment) {
        var file = submissions.attachment(id, item, attachment, CurrentUser.get());
        return files.response(file.key(), file.name(), file.mimeType(), file.size());
    }

    @GetMapping({"/submissions", "/assignments/{assignment}/submissions"})
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public ResponseEntity<Page<ReviewRow>> reviews(@PathVariable(required = false) UUID assignment,
                                                    @RequestParam(required = false) Integer limit,
                                                    @RequestParam(required = false) String cursor) {
        return read(submissions.reviews(CurrentUser.get(), assignment, false, limit, cursor));
    }

    @GetMapping("/submissions/review-queue")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public ResponseEntity<Page<ReviewRow>> queue(@RequestParam(required = false) UUID assignmentId,
                                                 @RequestParam(required = false) Integer limit,
                                                 @RequestParam(required = false) String cursor) {
        return read(submissions.reviews(CurrentUser.get(), assignmentId, true, limit, cursor));
    }

    @GetMapping("/submissions/{id}/review")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public ResponseEntity<Review> review(@PathVariable UUID id) {
        return read(submissions.review(id, CurrentUser.get()));
    }

    @PostMapping("/submissions/{id}/review/start")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public ResponseEntity<Review> startReview(@PathVariable UUID id) {
        return read(submissions.startReview(id, CurrentUser.get()));
    }

    @PutMapping("/submissions/{id}/items/{item}/grade")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public ResponseEntity<Review> grade(@PathVariable UUID id, @PathVariable UUID item, @Valid @RequestBody GradeInput input) {
        return read(submissions.grade(id, item, CurrentUser.get(), input));
    }

    @PutMapping("/submissions/{id}/review/comment")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public ResponseEntity<Review> comment(@PathVariable UUID id, @Valid @RequestBody CommentInput input) {
        return read(submissions.comment(id, CurrentUser.get(), input));
    }

    @PostMapping("/submissions/{id}/review/publish")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public ResponseEntity<Review> publish(@PathVariable UUID id, @Valid @RequestBody Revision input) {
        return read(submissions.publishReview(id, CurrentUser.get(), input));
    }

    @PatchMapping("/submissions/{id}/review")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public ResponseEntity<Review> correct(@PathVariable UUID id, @Valid @RequestBody Correction input) {
        return read(submissions.correct(id, CurrentUser.get(), input));
    }

    private static <T> ResponseEntity<T> read(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
