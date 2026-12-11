package tutor.assignmentservice.assignment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import tutor.assignmentservice.common.error.ApiException;
import tutor.assignmentservice.common.pagination.CursorCodec;
import tutor.assignmentservice.common.pagination.CursorCodec.Position;
import tutor.assignmentservice.common.pagination.CursorCodec.Scope;
import tutor.assignmentservice.exam.CatalogDtos.Page;
import tutor.assignmentservice.integration.education.EducationClient;
import tutor.assignmentservice.integration.education.EducationClient.Snapshot;
import tutor.assignmentservice.integration.identity.IdentityClient;
import tutor.assignmentservice.outbox.AssignmentOutbox;
import tutor.assignmentservice.security.CurrentUser;
import tutor.assignmentservice.security.Role;
import static tutor.assignmentservice.assignment.HomeworkDtos.*;
import static tutor.assignmentservice.assignment.HomeworkRepository.*;

@Service
class Homework {
    private record Audience(Snapshot snapshot, Map<UUID, Student> students, Set<UUID> blocked, Set<UUID> ineligible) {}
    private record Publication(int revision, String title, String comment, Instant dueAt, String revealPolicy,
                               Set<UUID> courses, Set<UUID> students, boolean skipAssigned, boolean skipBlocked,
                               String mode, UUID scaleVersion, Integer minutes) {}
    private record Paging(Scope scope, Position from, int limit) {}

    private final HomeworkRepository repository;
    private final EducationClient education;
    private final IdentityClient identity;
    private final AssignmentOutbox outbox;
    private final Clock clock;
    private final ObjectMapper json;
    private final CursorCodec cursors;
    private final TransactionTemplate transaction;

    Homework(HomeworkRepository repository, EducationClient education, IdentityClient identity, AssignmentOutbox outbox,
             Clock clock, ObjectMapper json, CursorCodec cursors, PlatformTransactionManager transactions) {
        this.repository = repository;
        this.education = education;
        this.identity = identity;
        this.outbox = outbox;
        this.clock = clock;
        this.json = json;
        this.cursors = cursors;
        this.transaction = new TransactionTemplate(transactions);
    }

    public Page<Draft> drafts(CurrentUser actor, UUID teacher, Integer subject, String search, Integer limit, String cursor) {
        UUID owner = listOwner(actor, teacher);
        search = searchText(search);
        var paging = paging(actor, "assignment-templates", limit, cursor, owner, subject, search);
        return page(repository.drafts(owner, subject, search, paging.from(), paging.limit() + 1), paging,
                row -> new Position(row.updatedAt(), row.id()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Draft draft(UUID id, CurrentUser actor) {
        return withItems(requireDraft(id, actor, false, false));
    }

    @Transactional
    public Draft create(CurrentUser actor, DraftInput input) {
        return createDraft(actor.id(), input);
    }

    @Transactional
    public Draft update(UUID id, CurrentUser actor, DraftInput input) {
        var draft = requireDraft(id, actor, true, false);
        if (input.expectedRevision() == null) throw invalid("REVISION_REQUIRED", "Expected revision is required");
        checkRevision(draft, input.expectedRevision());
        var candidates = validateDraft(draft.teacherId(), input);
        repository.updateDraft(id, input, now());
        repository.replaceItems(id, input.items(), candidates);
        return withItems(repository.draft(id, false).orElseThrow());
    }

    @Transactional
    public Draft copy(UUID id, CurrentUser actor, CopyInput input) {
        var draft = withItems(requireDraft(id, actor, true, true));
        return createDraft(actor.id(), new DraftInput(input.title(), draft.description(), draft.subjectId(),
                draft.examStructureVersionId(), null, itemInputs(draft), draft.durationMinutes()));
    }

    @Transactional
    public void delete(UUID id, CurrentUser actor) {
        requireDraft(id, actor, true, false);
        repository.deleteDraft(id, now());
    }

    private Draft createDraft(UUID teacher, DraftInput input) {
        var candidates = validateDraft(teacher, input);
        UUID id = UUID.randomUUID();
        repository.insertDraft(id, teacher, input, now());
        repository.replaceItems(id, input.items(), candidates);
        return withItems(repository.draft(id, false).orElseThrow());
    }

    private Map<UUID, Candidate> validateDraft(UUID owner, DraftInput input) {
        text(input.title());
        text(input.description());
        if (!repository.subjectExists(input.subjectId())) throw invalid("INVALID_REQUEST", "Unknown subject");
        var candidates = candidates(owner, input.subjectId(), input.items().stream().map(ItemInput::taskVersionId).toList());
        if (input.examStructureVersionId() == null) {
            if (input.items().stream().anyMatch(item -> item.examPositionId() != null))
                throw invalid("EXAM_POSITION_MISMATCH", "Select an exam structure for these positions");
            var positions = input.items().stream().map(ItemInput::position).sorted().toList();
            for (int i = 0; i < positions.size(); i++) {
                if (positions.get(i) != i + 1) throw invalid("INVALID_TASK_POSITIONS", "Task positions must be consecutive");
            }
        } else {
            if (input.durationMinutes() != null) throw invalid("INVALID_EXAM_DURATION", "The exam structure defines the draft duration");
            validateExam(input.examStructureVersionId(), input.subjectId(), input.items(), candidates);
        }
        return candidates;
    }

    private ExamLayout validateExam(UUID structure, int subject, List<ItemInput> items, Map<UUID, Candidate> candidates) {
        var layout = repository.examLayout(structure).filter(exam -> exam.subject() == subject)
                .orElseThrow(() -> invalid("INVALID_EXAM_STRUCTURE", "Select an exam structure for this subject"));
        var slots = new HashMap<UUID, ExamSlot>();
        layout.slots().forEach(slot -> slots.put(slot.id(), slot));
        var classifications = repository.classifications(structure, candidates.keySet());
        var filled = new HashSet<UUID>();
        for (var item : items) {
            var slot = slots.get(item.examPositionId());
            if (slot == null || !filled.add(slot.id()) || item.position() != slot.position() || item.maxScore() != slot.score()
                    || candidates.get(item.taskVersionId()).manual() != slot.manual()
                    || !classifications.contains(new Classification(item.taskVersionId(), slot.id()))) {
                throw invalid("EXAM_POSITION_MISMATCH", "Each task must match its exam position and score");
            }
        }
        return layout;
    }

    private static List<ItemInput> itemInputs(Draft draft) {
        return draft.items().stream().map(item -> new ItemInput(item.taskVersionId(), item.position(), item.maxScore(), item.examPositionId())).toList();
    }

    private Map<UUID, Candidate> candidates(UUID owner, int subject, List<UUID> versions) {
        var found = new HashMap<UUID, Candidate>();
        var taskIds = new HashSet<UUID>();
        for (var candidate : repository.lockCandidates(versions)) {
            if (!candidate.available() || candidate.subjectId() != subject
                    || !(candidate.imported() || owner.equals(candidate.owner())))
                throw invalid("TASK_NOT_AVAILABLE", "A task is unavailable for this homework");
            if (!taskIds.add(candidate.taskId())) throw invalid("DUPLICATE_TASK", "Each task can be selected once");
            found.put(candidate.versionId(), candidate);
        }
        if (found.size() != versions.size()) {
            if (new HashSet<>(versions).size() != versions.size()) throw invalid("DUPLICATE_TASK", "Each task can be selected once");
            throw invalid("TASK_NOT_AVAILABLE", "A task is unavailable for this homework");
        }
        return found;
    }

    public Preview preview(UUID id, CurrentUser actor, Selection input) {
        var draft = requireDraft(id, actor, false, true);
        var audience = resolve(actor.id(), Set.copyOf(input.courseIds()), Set.copyOf(input.studentIds()));
        return preview(draft, audience, repository.assignedStudents(id, audience.students().keySet()));
    }

    public Receipt publish(UUID id, CurrentUser actor, String key, PublishInput input) {
        if (key == null || !key.matches("[!-~]{1,128}"))
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY", "A valid Idempotency-Key is required");
        var publication = publication(input);
        String hash = fingerprint(publication);
        var replay = transaction.execute(status -> {
            repository.lockPublicationKey(actor.id(), key);
            var stored = replay(actor.id(), key, id, hash);
            if (stored.isEmpty()) requireDraft(id, actor, false, true);
            return stored;
        });
        if (replay.isPresent()) return replay.get();
        ensureFuture(publication.dueAt(), now());
        var audience = resolve(actor.id(), publication.courses(), publication.students());
        return transaction.execute(status -> {
            repository.lockPublicationKey(actor.id(), key);
            return replay(actor.id(), key, id, hash).orElseGet(() -> doPublish(id, actor, key, hash, publication, audience));
        });
    }

    private Receipt doPublish(UUID id, CurrentUser actor, String key, String hash, Publication input, Audience audience) {
        var draft = withItems(requireDraft(id, actor, true, true));
        checkRevision(draft, input.revision());
        if (draft.items().isEmpty()) throw invalid("EMPTY_HOMEWORK", "Add at least one task");
        var candidates = candidates(actor.id(), draft.subjectId(), draft.items().stream().map(Item::taskVersionId).toList());
        var exam = examSettings(draft, input, candidates);
        var assigned = repository.assignedStudents(id, audience.students().keySet());
        var preview = preview(draft, audience, assigned);
        if (!preview.invalidCourseIds().isEmpty() || !preview.ineligibleStudentIds().isEmpty())
            throw invalid("INVALID_RECIPIENTS", "A course or student is unavailable");
        if ((!input.skipAssigned() && !assigned.isEmpty()) || (!input.skipBlocked() && !audience.blocked().isEmpty()))
            throw new ApiException(HttpStatus.CONFLICT, "RECIPIENT_CONFLICT", "Some students already have this homework or are blocked",
                    Map.of("preview", preview));
        var skipped = new TreeSet<>(assigned);
        skipped.addAll(audience.blocked());
        var recipients = audience.snapshot().recipients().stream().filter(r -> !skipped.contains(r.studentId())).toList();
        if (recipients.isEmpty()) throw invalid("NO_RECIPIENTS", "Select at least one eligible student");
        Instant now = now();
        ensureFuture(input.dueAt(), now);
        var receipt = new Receipt(UUID.randomUUID(), id, input.title(), "ACTIVE", recipients.size(), draft.taskCount(),
                draft.maxScore(), input.dueAt(), now, List.copyOf(skipped));
        repository.publish(draft, receipt, actor.displayName(), input.comment(), input.revealPolicy(), key, hash,
                json.writeValueAsString(receipt), exam);
        repository.insertCourses(receipt.id(), audience.snapshot().courses());
        for (var recipient : recipients) {
            UUID submission = UUID.randomUUID();
            repository.insertSubmission(submission, receipt, recipient, audience.students().get(recipient.studentId()).displayName());
            outbox.assignmentPublished(receipt.id(), submission, recipient.studentId(), actor.id(), receipt.title(), exam.mode(), receipt.dueAt(), now);
        }
        return receipt;
    }

    private ExamSettings examSettings(Draft draft, Publication input, Map<UUID, Candidate> candidates) {
        boolean timed = "EXAM".equals(input.mode());
        UUID structure = draft.examStructureVersionId();
        if (structure == null) {
            if (input.scaleVersion() != null)
                throw invalid("INVALID_EXAM_SCALE", "A grading scale requires an exam structure");
            Integer minutes = input.minutes() == null ? draft.durationMinutes() : input.minutes();
            if (timed && minutes == null)
                throw invalid("INVALID_EXAM_DURATION", "Set an exam duration between 1 and 1440 minutes");
            return new ExamSettings(input.mode(), null, timed ? minutes : null);
        }
        var layout = validateExam(structure, draft.subjectId(), itemInputs(draft), candidates);
        if (draft.items().size() != layout.slots().size())
            throw invalid("INCOMPLETE_EXAM", "Fill every exam position before publishing");
        if (input.scaleVersion() == null || !repository.matchesScale(input.scaleVersion(), structure))
            throw invalid("INVALID_EXAM_SCALE", "Choose a grading scale for this structure version");
        Integer minutes = timed ? (input.minutes() == null ? layout.minutes() : input.minutes().intValue()) : null;
        return new ExamSettings(input.mode(), input.scaleVersion(), minutes);
    }

    private Optional<Receipt> replay(UUID actor, String key, UUID template, String hash) {
        return repository.replay(actor, key).map(previous -> {
            if (!template.equals(previous.templateId()) || !hash.equals(previous.requestHash()))
                throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED", "This publication key was used for a different request");
            return json.readValue(previous.receipt(), Receipt.class);
        });
    }

    private Audience resolve(UUID teacher, Set<UUID> courses, Set<UUID> students) {
        if (courses.isEmpty() && students.isEmpty())
            return new Audience(new Snapshot(now(), List.of(), List.of(), List.of(), List.of()), Map.of(), Set.of(), Set.of());
        var snapshot = education.resolve(teacher, courses, students);
        var valid = new LinkedHashMap<UUID, Student>();
        var blocked = new TreeSet<UUID>();
        var ineligible = new TreeSet<>(snapshot.ineligibleStudentIds());
        if (!snapshot.recipients().isEmpty()) {
            var batch = identity.batch(snapshot.recipients().stream().map(EducationClient.Recipient::studentId).toList());
            ineligible.addAll(batch.missingUserIds());
            for (var user : batch.users()) {
                if (!user.roles().contains(Role.STUDENT) || !user.profileCompleted()) {
                    ineligible.add(user.id());
                } else {
                    valid.put(user.id(), new Student(user.id(), user.displayName()));
                    if (user.blocked()) blocked.add(user.id());
                }
            }
        }
        return new Audience(snapshot, valid, blocked, ineligible);
    }

    private static Preview preview(Draft draft, Audience audience, Set<UUID> assigned) {
        var excluded = new HashSet<>(assigned);
        excluded.addAll(audience.blocked());
        int eligible = audience.students().size() - excluded.size();
        var courses = audience.snapshot().invalidCourseIds();
        return new Preview(audience.snapshot().recipients().size(), eligible,
                audience.blocked().stream().map(audience.students()::get).toList(),
                assigned.stream().sorted().map(audience.students()::get).toList(), courses, List.copyOf(audience.ineligible()),
                draft.publishable() && courses.isEmpty() && audience.ineligible().isEmpty() && eligible > 0 && excluded.isEmpty());
    }

    public Page<Published> published(CurrentUser actor, UUID teacher, UUID template, UUID course, String search,
                                    Integer limit, String cursor) {
        UUID owner = listOwner(actor, teacher);
        search = searchText(search);
        var paging = paging(actor, "assignments", limit, cursor, owner, template, course, search);
        return page(repository.published(owner, template, course, search, paging.from(), paging.limit() + 1), paging,
                row -> new Position(row.publishedAt(), row.id()));
    }

    public Published published(UUID id, CurrentUser actor) {
        var row = repository.published(id).orElseThrow(Homework::missing);
        requireOwner(row.teacherId(), actor, false);
        return new Published(row.id(), row.templateId(), row.teacherId(), row.title(), row.comment(), row.mode(), row.status(),
                row.revealPolicy(), row.dueAt(), row.publishedAt(), row.taskCount(), row.maxScore(), row.recipientCount(),
                row.examStructureVersionId(), row.scaleVersionId(), row.durationMinutes(), repository.courses(id), repository.items(id, true));
    }

    public Page<Submission> submissions(CurrentUser actor, Integer limit, String cursor) {
        var paging = paging(actor, "submissions-my", limit, cursor);
        return page(repository.submissions(actor.id(), paging.from(), paging.limit() + 1), paging,
                row -> new Position(row.assignedAt(), row.id()));
    }

    private Draft requireDraft(UUID id, CurrentUser actor, boolean lock, boolean onlyOwner) {
        var draft = repository.draft(id, lock).orElseThrow(Homework::missing);
        requireOwner(draft.teacherId(), actor, onlyOwner);
        return draft;
    }

    private Draft withItems(Draft draft) {
        return new Draft(draft.id(), draft.teacherId(), draft.subjectId(), draft.title(), draft.description(), draft.revision(),
                draft.examStructureVersionId(), draft.examDefinitionId(), draft.taskCount(), draft.maxScore(), draft.publishable(),
                draft.createdAt(), draft.updatedAt(), repository.items(draft.id(), false), draft.durationMinutes());
    }

    private static UUID listOwner(CurrentUser actor, UUID teacher) {
        if (actor.roles().contains(Role.ADMIN)) return teacher;
        if (teacher != null && !teacher.equals(actor.id())) throw new AccessDeniedException("Access denied");
        return actor.id();
    }

    private static void requireOwner(UUID owner, CurrentUser actor, boolean onlyOwner) {
        if (!owner.equals(actor.id()) && (onlyOwner || !actor.roles().contains(Role.ADMIN))) throw missing();
    }

    private static void checkRevision(Draft draft, int revision) {
        if (draft.revision() != revision)
            throw new ApiException(HttpStatus.CONFLICT, "TEMPLATE_REVISION_CONFLICT", "The homework draft changed",
                    Map.of("currentRevision", draft.revision()));
    }

    private static Publication publication(PublishInput input) {
        String mode = input.mode() == null ? "HOMEWORK" : input.mode();
        if (!Set.of("HOMEWORK", "EXAM").contains(mode)) throw invalid("INVALID_ASSIGNMENT_MODE", "Unknown assignment mode");
        if (input.durationMinutes() != null && (!"EXAM".equals(mode) || input.durationMinutes() < 1 || input.durationMinutes() > 1440))
            throw invalid("INVALID_EXAM_DURATION", "An exam may last from 1 to 1440 minutes");
        String policy = input.revealPolicy() == null ? "AFTER_DEADLINE" : input.revealPolicy();
        if (!Set.of("AFTER_DEADLINE", "AFTER_REVIEW", "AFTER_SUBMISSION", "NEVER").contains(policy))
            throw invalid("INVALID_REQUEST", "Unknown answer reveal policy");
        return new Publication(input.expectedRevision(), text(input.title()).strip(), text(input.comment()),
                input.dueAt().truncatedTo(ChronoUnit.MICROS), policy, new TreeSet<>(input.courseIds()),
                new TreeSet<>(input.studentIds()), Boolean.TRUE.equals(input.skipAlreadyAssigned()), Boolean.TRUE.equals(input.skipBlockedStudents()),
                mode, input.scaleVersionId(), input.durationMinutes());
    }

    private String fingerprint(Publication publication) {
        try {
            ObjectNode request = json.valueToTree(publication);
            if ("HOMEWORK".equals(publication.mode()) && publication.scaleVersion() == null) {
                // Preserve idempotency receipts written before exam settings were added.
                request.remove(List.of("mode", "scaleVersion", "minutes"));
            }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(request).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private Paging paging(CurrentUser actor, String resource, Integer limit, String cursor, Object... filters) {
        var scope = new Scope(actor.id(), resource, "date-desc", json.writeValueAsString(filters));
        return new Paging(scope, cursor == null ? null : cursors.decode(cursor, scope), CursorCodec.limit(limit));
    }

    private <T> Page<T> page(List<T> rows, Paging paging, Function<T, Position> position) {
        boolean more = rows.size() > paging.limit();
        int count = Math.min(rows.size(), paging.limit());
        return new Page<>(rows.subList(0, count), more ? cursors.encode(position.apply(rows.get(count - 1)), paging.scope()) : null, more);
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
    private static void ensureFuture(Instant due, Instant now) {
        if (!due.isAfter(now)) throw invalid("INVALID_DEADLINE", "Deadline must be in the future");
        if (!due.isBefore(Instant.parse("+10000-01-02T00:00:00Z")))
            throw invalid("INVALID_DEADLINE", "Deadline year must have four digits");
    }
    private static String searchText(String value) {
        if (value == null) return "";
        if (value.length() > 255) throw invalid("INVALID_REQUEST", "Search is too long");
        return text(value).strip();
    }
    private static String text(String value) {
        if (value != null && value.indexOf(0) >= 0) throw invalid("INVALID_REQUEST", "Text contains an invalid character");
        return value;
    }
    private static ApiException invalid(String code, String message) { return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message); }
    private static ApiException missing() { return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Homework not found"); }
}
