package tutor.assignmentservice.submission;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tutor.assignmentservice.bank.AnswerChecker;
import tutor.assignmentservice.bank.AnswerType;
import tutor.assignmentservice.bank.TaskQueries.Download;
import tutor.assignmentservice.common.error.ApiException;
import tutor.assignmentservice.common.pagination.CursorCodec;
import tutor.assignmentservice.exam.CatalogDtos.Page;
import tutor.assignmentservice.exam.ExamScoreConverter;
import tutor.assignmentservice.exam.ExamScoreConverter.Score;
import tutor.assignmentservice.integration.identity.IdentityClient;
import tutor.assignmentservice.outbox.AssignmentOutbox;
import tutor.assignmentservice.security.CurrentUser;
import tutor.assignmentservice.security.Role;
import tutor.assignmentservice.storage.FileService;
import tutor.assignmentservice.storage.StoredFiles;
import static tutor.assignmentservice.submission.SubmissionDtos.*;
import static tutor.assignmentservice.submission.SubmissionRepository.*;
import static tutor.assignmentservice.submission.SubmissionRepository.Status.*;

@Service
class HomeworkSubmissions {
    private final SubmissionRepository db;
    private final FileService uploads;
    private final StoredFiles files;
    private final AssignmentOutbox outbox;
    private final IdentityClient identity;
    private final ExamScoreConverter scores;
    private final CursorCodec cursors;
    private final Clock clock;
    private final TransactionTemplate transaction;

    HomeworkSubmissions(SubmissionRepository db, FileService uploads, StoredFiles files, AssignmentOutbox outbox,
                        IdentityClient identity, ExamScoreConverter scores, CursorCodec cursors, Clock clock,
                        PlatformTransactionManager transactions) {
        this.db = db;
        this.uploads = uploads;
        this.files = files;
        this.outbox = outbox;
        this.identity = identity;
        this.scores = scores;
        this.cursors = cursors;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Work studentWork(UUID id, CurrentUser student) {
        return work(student(id, student, false));
    }

    @Transactional
    public Work start(UUID id, CurrentUser student) {
        var row = student(id, student, true);
        if (row.status() == NOT_STARTED) {
            Instant now = now();
            requireTime(row, now);
            Instant deadline = row.due();
            if (row.durationMinutes() != null) {
                Instant individual = now.plus(row.durationMinutes(), ChronoUnit.MINUTES);
                if (individual.isBefore(deadline)) deadline = individual;
            }
            db.start(row, now, deadline);
            row = current(row.id());
        }
        return work(row);
    }

    @Transactional
    public Answer save(UUID id, UUID item, CurrentUser student, WriteAnswer input) {
        var row = student(id, student, true);
        Instant now = now();
        editable(row, now);
        var task = task(row, item);
        int revision = task.answer().revision();
        if (revision != input.expectedRevision())
            throw new ApiException(HttpStatus.CONFLICT, "ANSWER_REVISION_CONFLICT", "The saved answer changed", Map.of("currentRevision", revision));
        JsonNode body = input.body() == null || input.body().isNull() ? null : input.body();
        if (body != null) AnswerChecker.validate(task.type(), task.config(), body, true);
        if (Objects.equals(task.answer().body(), body)) return task.answer();
        db.save(row, task, body, now);
        return new Answer(body, revision + 1, now);
    }

    public Attachment upload(UUID id, UUID item, CurrentUser student, MultipartFile part) {
        var before = student(id, student, false);
        editable(before, now());
        task(before, item);
        checkAttachmentLimits(before, item, part.getSize());
        var ready = uploads.uploadAnswer(part, student);
        try {
            return transaction.execute(transactionStatus -> {
                var row = student(id, student, true);
                editable(row, now());
                task(row, item);
                int position = checkAttachmentLimits(row, item, ready.sizeBytes());
                files.attachAnswer(ready.id(), student);
                requireTime(row, now());
                UUID attachment = UUID.randomUUID();
                db.attach(row, item, attachment, ready.id(), position);
                return new Attachment(attachment, ready.fileName(), ready.mimeType(), ready.sizeBytes(), position,
                        itemPath(id, item) + "/attachments/" + attachment + "/content");
            });
        } catch (RuntimeException failure) {
            try { files.discardAnswer(ready.id(), student); }
            catch (RuntimeException cleanupFailure) { failure.addSuppressed(cleanupFailure); }
            throw failure;
        }
    }

    @Transactional
    public void detach(UUID id, UUID item, UUID attachment, CurrentUser student) {
        var row = student(id, student, true);
        editable(row, now());
        var file = db.detach(row, item, attachment);
        file.ifPresent(value -> files.discardAnswer(value, student));
    }

    public Download attachment(UUID id, UUID item, UUID attachment, CurrentUser actor) {
        var row = current(id);
        if (!isStudent(row, actor)) requireReviewer(row, actor);
        else if (!tasksVisible(row)) throw missing();
        return db.attachment(row, item, attachment).orElseThrow(HomeworkSubmissions::missing);
    }

    public Download image(UUID id, UUID item, UUID file, CurrentUser actor) {
        var row = current(id);
        boolean reviewing = isReviewer(row, actor) && row.submitted() != null;
        if (!reviewing && (!isStudent(row, actor) || !tasksVisible(row))) throw missing();
        return db.image(row, item, file, reviewing || reveal(row, now())).orElseThrow(HomeworkSubmissions::missing);
    }

    @Transactional
    public Work submit(UUID id, CurrentUser student) {
        var row = student(id, student, true);
        if (row.submitted() != null || row.status() == MISSED) return work(row);
        Instant now = now();
        if (!row.effectiveDeadline().isAfter(now)) {
            expire(row, now);
        } else {
            editable(row, now);
            submit(row, db.tasks(row), now);
        }
        return work(current(id));
    }

    @Transactional
    public boolean expireOne() {
        var row = db.expired(now()).orElse(null);
        if (row == null) return false;
        expire(row, now());
        return true;
    }

    private void expire(Row row, Instant now) {
        var tasks = db.tasks(row);
        boolean hasAnswer = tasks.stream().anyMatch(task -> task.answer().body() != null) || !db.attachments(row).isEmpty();
        if (hasAnswer) submit(row, tasks, now);
        else db.miss(row);
    }

    private void submit(Row row, List<Task> tasks, Instant now) {
        int score = 0;
        int manualCount = 0;
        for (var task : tasks) {
            Integer automatic = null;
            if (task.type() == AnswerType.FILES) {
                manualCount++;
            } else {
                automatic = task.answer().body() == null ? 0
                        : AnswerChecker.score(task.type(), task.config(), task.correct(), task.answer().body(), task.maximum());
                score += automatic;
            }
            db.score(row, task, automatic);
        }
        boolean manual = manualCount > 0;
        var converted = manual ? new Score(null, null) : convert(row, score);
        db.submit(row, now, score, manual, converted);
        if (manual) {
            outbox.submissionReceived(row.assignment(), row.id(), row.student(), row.teacher(), row.title(), manualCount,
                    row.eventSequence() + 1, now);
        } else {
            reviewedEvent(row, score, converted, now);
        }
    }

    public Page<ReviewRow> reviews(CurrentUser actor, UUID assignment, boolean queue, Integer requested, String cursor) {
        UUID teacher = actor.roles().contains(Role.ADMIN) ? null : actor.id();
        var scope = new CursorCodec.Scope(actor.id(), queue ? "review-queue" : "review-history", queue ? "submitted-asc" : "submitted-desc",
                String.valueOf(teacher) + ":" + assignment);
        int limit = CursorCodec.limit(requested);
        var from = cursor == null ? null : cursors.decode(cursor, scope);
        var rows = db.reviews(teacher, assignment, queue, from, limit + 1);
        boolean more = rows.size() > limit;
        var visible = rows.subList(0, Math.min(limit, rows.size()));
        var names = lookupNames(visible);
        var items = visible.stream().map(row -> new ReviewRow(row.id(), row.assignment(), row.title(), person(row, names),
                row.status().name(), row.mode(), row.submitted(), row.maxScore(), row.score())).toList();
        var last = more ? visible.get(visible.size() - 1) : null;
        return new Page<>(items, more ? cursors.encode(new CursorCodec.Position(last.submitted(), last.id()), scope) : null, more);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Review review(UUID id, CurrentUser actor) {
        var row = reviewRow(id, actor, false);
        return review(row, person(row, lookupNames(List.of(row))));
    }

    @Transactional
    public Review startReview(UUID id, CurrentUser actor) {
        var row = reviewRow(id, actor, true);
        if (row.status() == SUBMITTED) db.startReview(row);
        return changedReview(id);
    }

    @Transactional
    public Review grade(UUID id, UUID item, CurrentUser actor, GradeInput input) {
        var row = reviewRow(id, actor, true);
        requireDraftReview(row, input.expectedReviewRevision());
        var task = task(row, item);
        checkGrade(task, input.manualScore(), input.comment(), false);
        db.grade(row, item, input.manualScore(), input.comment());
        db.updateReview(row, row.teacherComment());
        return changedReview(id);
    }

    @Transactional
    public Review comment(UUID id, CurrentUser actor, CommentInput input) {
        var row = reviewRow(id, actor, true);
        requireDraftReview(row, input.expectedReviewRevision());
        db.updateReview(row, commentText(input.comment()));
        return changedReview(id);
    }

    @Transactional
    public Review publishReview(UUID id, CurrentUser actor, Revision input) {
        var row = reviewRow(id, actor, true);
        if (row.status() == REVIEWED) return changedReview(id);
        requireDraftReview(row, input.expectedReviewRevision());
        var tasks = db.tasks(row);
        var ungraded = tasks.stream().filter(task -> task.score() == null).map(Task::id).toList();
        if (!ungraded.isEmpty()) throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "UNGRADED_ITEMS",
                "Grade all manual tasks before publishing", Map.of("ungradedItemIds", ungraded));
        int score = total(tasks);
        Instant now = now();
        var converted = convert(row, score);
        db.publishReview(row, actor.id(), now, score, converted);
        reviewedEvent(row, score, converted, now);
        return changedReview(id);
    }

    @Transactional
    public Review correct(UUID id, CurrentUser actor, Correction input) {
        var row = reviewRow(id, actor, true);
        if (row.status() != REVIEWED) throw conflict("REVIEW_NOT_PUBLISHED", "The review has not been published");
        requireRevision(row, input.expectedReviewRevision());
        var tasks = db.tasks(row).stream().collect(Collectors.toMap(Task::id, task -> task));
        var changed = new HashSet<UUID>();
        String comment = commentText(input.teacherComment());
        boolean updated = !Objects.equals(comment, row.teacherComment());
        for (var change : input.grades()) {
            var task = tasks.get(change.itemId());
            if (task == null) throw missing();
            if (!changed.add(task.id())) throw invalid("INVALID_REQUEST", "An item can only be graded once");
            checkGrade(task, change.manualScore(), change.comment(), true);
            if (!Objects.equals(task.manual(), change.manualScore()) || !Objects.equals(task.comment(), change.comment())) {
                db.grade(row, task.id(), change.manualScore(), change.comment());
                updated = true;
            }
        }
        if (updated) {
            int score = total(db.tasks(row));
            var converted = convert(row, score);
            db.correctReview(row, actor.id(), score, comment, converted);
            outbox.submissionGradeUpdated(row.assignment(), id, row.student(), row.title(), row.score(), score, row.maxScore(),
                    converted, row.reviewRevision() + 1, row.eventSequence() + 1, now());
        }
        return changedReview(id);
    }

    private Score convert(Row row, int score) {
        return row.scaleVersion() == null ? new Score(null, null) : scores.convert(row.scaleVersion(), score);
    }

    private void reviewedEvent(Row row, int score, Score converted, Instant now) {
        outbox.submissionReviewed(row.assignment(), row.id(), row.student(), row.title(), score, row.maxScore(), converted,
                row.eventSequence() + 1, now);
    }

    private Work work(Row row) {
        Instant now = now();
        boolean active = row.effectiveDeadline().isAfter(now);
        boolean editable = active && row.status() == IN_PROGRESS;
        var tasks = tasksVisible(row) ? items(row, db.tasks(row), row.status() == REVIEWED, reveal(row, now)) : List.<Item>of();
        return new Work(row.id(), row.assignment(), row.title(), new Person(row.teacher(), row.teacherName()), row.comment(), row.mode(),
                row.status().name(), row.due(), row.assigned(), row.started(), row.submitted(), row.reviewed(), row.effectiveDeadline(), now,
                row.durationMinutes(), row.taskCount(), row.maxScore(), row.automatic(), row.score(),
                row.status() == REVIEWED ? row.teacherComment() : null, row.testScore(), row.schoolMark(),
                active && row.status() == NOT_STARTED, editable, editable, tasks);
    }

    private Review changedReview(UUID id) {
        var row = current(id);
        return review(row, person(row, Map.of()));
    }

    private Review review(Row row, Person student) {
        var tasks = db.tasks(row);
        return new Review(row.id(), row.assignment(), row.title(), student, row.status().name(), row.mode(), row.submitted(), row.maxScore(),
                row.automatic(), row.score(), total(tasks), row.teacherComment(), row.testScore(), row.schoolMark(), row.reviewRevision(),
                row.status() == IN_REVIEW && tasks.stream().allMatch(task -> task.score() != null), items(row, tasks, true, true));
    }

    private List<Item> items(Row row, List<Task> tasks, boolean showManual, boolean showSolutions) {
        var images = db.images(row).stream().filter(image -> image.statement() || (showSolutions && image.explanation()))
                .collect(Collectors.groupingBy(TaskImage::item, Collectors.mapping(TaskImage::image, Collectors.toList())));
        var attachments = db.attachments(row).stream()
                .collect(Collectors.groupingBy(TaskAttachment::item, Collectors.mapping(TaskAttachment::attachment, Collectors.toList())));
        return tasks.stream().map(task -> new Item(task.id(), task.position(), task.statement(), task.type(), task.config(), task.maximum(),
                task.answer(), attachments.getOrDefault(task.id(), List.of()), images.getOrDefault(task.id(), List.of()),
                row.submitted() == null ? null : new Grade(task.automatic(), showManual ? task.manual() : null,
                        showManual ? task.score() : task.automatic(), showManual ? task.comment() : null,
                        showSolutions ? task.correct() : null, showSolutions ? task.explanation() : null))).toList();
    }

    private Map<UUID, String> lookupNames(List<Row> rows) {
        var ids = rows.stream().filter(row -> row.studentName() == null).map(Row::student).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        return identity.batch(ids).users().stream().collect(Collectors.toMap(IdentityClient.User::id, IdentityClient.User::displayName));
    }

    private static Person person(Row row, Map<UUID, String> names) {
        return new Person(row.student(), row.studentName() == null ? names.getOrDefault(row.student(), "") : row.studentName());
    }

    private int checkAttachmentLimits(Row row, UUID item, long size) {
        if (size > 20_000_000) throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "File exceeds 20 MB");
        var all = db.attachments(row);
        var same = all.stream().filter(file -> file.item().equals(item)).map(TaskAttachment::attachment).toList();
        if (same.size() >= 10 || same.stream().mapToLong(Attachment::sizeBytes).sum() + size > 50_000_000
                || all.stream().mapToLong(file -> file.attachment().sizeBytes()).sum() + size > 200_000_000)
            throw invalid("ATTACHMENT_LIMIT", "Attachment limit exceeded");
        var used = same.stream().map(Attachment::position).collect(Collectors.toSet());
        int slots = 1;
        while (used.contains(slots)) slots++;
        return slots;
    }

    private Row student(UUID id, CurrentUser actor, boolean lock) {
        var row = db.find(id, lock).orElseThrow(HomeworkSubmissions::missing);
        if (!isStudent(row, actor)) throw missing();
        return row;
    }
    private Row reviewRow(UUID id, CurrentUser actor, boolean lock) {
        var row = db.find(id, lock).orElseThrow(HomeworkSubmissions::missing);
        requireReviewer(row, actor);
        return row;
    }
    private static void requireReviewer(Row row, CurrentUser actor) {
        if (!isReviewer(row, actor) || row.submitted() == null) throw missing();
    }
    private static boolean isReviewer(Row row, CurrentUser actor) {
        return actor.roles().contains(Role.ADMIN) || (actor.roles().contains(Role.TEACHER) && row.teacher().equals(actor.id()));
    }
    private static boolean isStudent(Row row, CurrentUser actor) {
        return actor.roles().contains(Role.STUDENT) && row.student().equals(actor.id());
    }
    private Row current(UUID id) { return db.find(id, false).orElseThrow(HomeworkSubmissions::missing); }
    private Task task(Row row, UUID item) { return db.task(row, item).orElseThrow(HomeworkSubmissions::missing); }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
    private static int total(List<Task> tasks) { return tasks.stream().map(Task::score).filter(Objects::nonNull).mapToInt(Integer::intValue).sum(); }
    private static String commentText(String value) {
        if (value != null && value.indexOf(0) >= 0) throw invalid("INVALID_REQUEST", "Invalid comment");
        return value;
    }
    private static void checkGrade(Task task, Integer score, String comment, boolean published) {
        commentText(comment);
        if ((score != null && score > task.maximum()) || (published && score == null && task.type() == AnswerType.FILES))
            throw invalid("INVALID_GRADE", "Grade is outside the task's score range");
    }
    private static void requireDraftReview(Row row, int revision) {
        if (row.status() != IN_REVIEW) throw conflict("REVIEW_NOT_STARTED", "Start the review before grading");
        requireRevision(row, revision);
    }
    private static void requireRevision(Row row, int revision) {
        if (row.reviewRevision() != revision)
            throw new ApiException(HttpStatus.CONFLICT, "REVIEW_REVISION_CONFLICT", "The review changed",
                    Map.of("currentRevision", row.reviewRevision()));
    }
    private static void requireTime(Row row, Instant now) {
        if (!row.effectiveDeadline().isAfter(now)) throw conflict("DEADLINE_EXPIRED", "The submission deadline has passed");
    }
    private static void editable(Row row, Instant now) {
        requireTime(row, now);
        if (row.status() != IN_PROGRESS) throw conflict("HOMEWORK_NOT_EDITABLE", "The homework is not editable");
    }
    private static boolean reveal(Row row, Instant now) {
        return row.submitted() != null && switch (row.reveal()) {
            case "AFTER_SUBMISSION" -> true;
            case "AFTER_REVIEW" -> row.status() == REVIEWED;
            case "AFTER_DEADLINE" -> !row.due().isAfter(now);
            default -> false;
        };
    }
    private static boolean tasksVisible(Row row) { return !"EXAM".equals(row.mode()) || row.started() != null; }
    private static ApiException conflict(String code, String message) { return new ApiException(HttpStatus.CONFLICT, code, message); }
    private static ApiException invalid(String code, String message) { return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message); }
    private static ApiException missing() { return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Homework submission or item not found"); }
}
