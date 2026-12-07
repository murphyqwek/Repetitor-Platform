package tutor.assignmentservice.imports;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tutor.assignmentservice.bank.TaskBank;
import tutor.assignmentservice.outbox.AssignmentOutbox;

@Service
class ImportExecution {
    private static final Duration LEASE = Duration.ofSeconds(90);
    record Claim(UUID id, UUID lease, List<JsonNode> items, String sourceCode, JsonNode math100Request) {}

    private final ImportJobRepository jobs;
    private final ImportSourceRepository sources;
    private final ImportJobErrorRepository errors;
    private final TaskBank bank;
    private final AssignmentOutbox outbox;
    private final ObjectMapper json;
    private final Clock clock;

    ImportExecution(ImportJobRepository jobs, ImportSourceRepository sources, ImportJobErrorRepository errors,
                    TaskBank bank, AssignmentOutbox outbox, ObjectMapper json, Clock clock) {
        this.jobs = jobs;
        this.sources = sources;
        this.errors = errors;
        this.bank = bank;
        this.outbox = outbox;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public void recoverExpired() {
        Instant now = clock.instant();
        for (var job : jobs.expired(now)) {
            job.finish(ImportJob.Status.FAILED, "INTERRUPTED", now);
            errors.save(new ImportJobError(job.id, null, "INTERRUPTED", "The worker lost its lease", now));
            failureEvent(job);
        }
    }

    @Transactional
    public Optional<Claim> claim() {
        var pending = jobs.nextPending();
        if (pending.isEmpty()) return Optional.empty();
        var job = pending.get();
        Instant now = clock.instant();
        var source = sources.findById(job.sourceId).orElseThrow();
        if ("FIPI".equals(source.code)) {
            fail(job, "IMPORT_SOURCE_DISABLED", "FIPI import is paused");
            return Optional.empty();
        }
        job.status = ImportJob.Status.PROCESSING;
        job.startedAt = now;
        job.leaseToken = UUID.randomUUID();
        job.leaseUntil = now.plus(LEASE);
        var snapshot = json.readTree(job.snapshot);
        boolean fetchMath100 = Math100Imports.CODE.equals(source.code) && snapshot.isObject();
        return Optional.of(new Claim(job.id, job.leaseToken, fetchMath100 ? List.of() : snapshot.valueStream().toList(),
                source.code, fetchMath100 ? snapshot : null));
    }

    @Transactional
    public boolean renew(Claim claim) {
        var held = own(claim, 0);
        held.ifPresent(job -> job.leaseUntil = clock.instant().plus(LEASE));
        return held.isPresent();
    }

    @Transactional
    public Optional<Claim> stage(Claim claim, List<ImportCandidate.Task> tasks) {
        return own(claim, 0).map(job -> {
            JsonNode snapshot = json.valueToTree(tasks);
            job.snapshot = snapshot.toString();
            job.leaseUntil = clock.instant().plus(LEASE);
            return new Claim(job.id, job.leaseToken, snapshot.valueStream().toList(), claim.sourceCode(), null);
        });
    }

    @Transactional
    public void fail(Claim claim, String code, String message) {
        own(claim, 0).ifPresent(job -> fail(job, code, message));
    }

    private void fail(ImportJob job, String code, String message) {
        Instant now = clock.instant();
        job.finish(ImportJob.Status.FAILED, code, now);
        errors.save(new ImportJobError(job.id, null, code, message, now));
        failureEvent(job);
    }

    @Transactional
    public boolean apply(Claim claim, int index, ImportCandidate.Task candidate) {
        var held = own(claim, index);
        if (held.isEmpty()) return false;
        var job = held.get();
        int sourceId = job.sourceId;
        if ("FILE".equals(claim.sourceCode()) && candidate.task().subjectId() == Math100Imports.SUBJECT
                && Math100Imports.ownsKey(candidate.externalKey())) {
            sourceId = sources.findByCode(Math100Imports.CODE).orElseThrow().id;
        }
        boolean allowUnclassified = List.of("FILE", "LARIN", Math100Imports.CODE).contains(claim.sourceCode());
        switch (bank.importTask(sourceId, candidate.externalKey(), candidate.task(), job.actorId, allowUnclassified)) {
            case CREATED -> job.createdCount++;
            case UPDATED -> job.updatedCount++;
            case SKIPPED -> job.skippedCount++;
        }
        advance(job, claim.items().size());
        return true;
    }

    @Transactional
    public boolean reject(Claim claim, int index, String externalKey, String code, String message) {
        var held = own(claim, index);
        if (held.isEmpty()) return false;
        var job = held.get();
        errors.save(new ImportJobError(job.id, externalKey, code, message, clock.instant()));
        job.failedCount++;
        advance(job, claim.items().size());
        return true;
    }

    private Optional<ImportJob> own(Claim claim, int index) {
        return jobs.lock(claim.id()).filter(job -> job.status == ImportJob.Status.PROCESSING
                && claim.lease().equals(job.leaseToken) && job.leaseUntil.isAfter(clock.instant())
                && job.processedCount == index);
    }

    private void advance(ImportJob job, int total) {
        job.processedCount++;
        Instant now = clock.instant();
        if (job.processedCount < total) {
            job.leaseUntil = now.plus(LEASE);
            return;
        }
        var status = job.failedCount == 0 ? ImportJob.Status.COMPLETED : ImportJob.Status.COMPLETED_WITH_ERRORS;
        job.finish(status, null, now);
        if (status == ImportJob.Status.COMPLETED_WITH_ERRORS) failureEvent(job);
    }

    private void failureEvent(ImportJob job) {
        var source = sources.findById(job.sourceId).orElseThrow();
        outbox.taskImportFailed(job.id, source.code, job.status.name(), job.processedCount, job.failedCount, job.finishedAt);
    }
}
