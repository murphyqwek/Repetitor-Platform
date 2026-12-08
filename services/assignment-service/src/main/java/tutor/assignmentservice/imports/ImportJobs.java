package tutor.assignmentservice.imports;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tutor.assignmentservice.common.pagination.CursorCodec;
import tutor.assignmentservice.common.pagination.CursorCodec.CatalogPosition;
import tutor.assignmentservice.common.pagination.CursorCodec.Position;
import tutor.assignmentservice.exam.CatalogDtos.Page;
import tutor.assignmentservice.security.CurrentUser;

@Service
class ImportJobs {
    private static final List<ImportJob.Status> ACTIVE = List.of(ImportJob.Status.PENDING, ImportJob.Status.PROCESSING);
    private final ImportJobRepository jobs;
    private final ImportJobErrorRepository errors;
    private final ImportConfigRepository configRows;
    private final ImportConfigs configs;
    private final ImportPages pages;
    private final CursorCodec cursors;
    private final Clock clock;

    ImportJobs(ImportJobRepository jobs, ImportJobErrorRepository errors, ImportConfigRepository configRows,
               ImportConfigs configs, ImportPages pages, CursorCodec cursors, Clock clock) {
        this.jobs = jobs;
        this.errors = errors;
        this.configRows = configRows;
        this.configs = configs;
        this.pages = pages;
        this.cursors = cursors;
        this.clock = clock;
    }

    @Transactional
    public ImportDtos.JobReceipt run(UUID configId, String key) {
        String command = command("run:" + configId, key);
        var existing = jobs.findByCommandKey(command);
        if (existing.isPresent()) return receipt(existing.get());
        var config = configs.lockConfig(configId);
        return enqueue(config.sourceId, config.id, config.payload, command, null, CurrentUser.get().id());
    }

    @Transactional
    public ImportDtos.JobReceipt runMath100(String key) {
        String command = command("run-math100", key);
        var source = configs.source(Math100Imports.CODE);
        return enqueue(source.id, null, "{}", command, null, CurrentUser.get().id());
    }

    @Transactional
    public ImportDtos.JobReceipt retry(UUID jobId, String key) {
        String command = command("retry:" + jobId, key);
        var existing = jobs.findByCommandKey(command);
        if (existing.isPresent()) return receipt(existing.get());
        var old = get(jobId);
        if (old.status != ImportJob.Status.FAILED && old.status != ImportJob.Status.COMPLETED_WITH_ERRORS)
            throw ImportConfigs.conflict("IMPORT_RETRY_UNAVAILABLE", "Only failed imports may be retried");
        return enqueue(old.sourceId, old.configId, old.snapshot, command, old.id, CurrentUser.get().id());
    }

    private ImportDtos.JobReceipt enqueue(int sourceId, UUID configId, String payload,
                                           String command, UUID retryOf, UUID actor) {
        var source = configs.lockSource(sourceId);
        var existing = jobs.findByCommandKey(command);
        if (existing.isPresent()) return receipt(existing.get());
        if (!source.enabled) throw ImportConfigs.conflict("IMPORT_SOURCE_DISABLED", "Import source is disabled");
        if (jobs.existsBySourceIdAndStatusIn(sourceId, ACTIVE))
            throw ImportConfigs.conflict("IMPORT_ALREADY_RUNNING", "An import is already queued for this source");
        return receipt(create(sourceId, configId, payload, command, retryOf, actor, ImportJob.Trigger.MANUAL, now()));
    }

    @Transactional
    public boolean scheduleOne() {
        Instant now = now();
        var due = configRows.nextDue(now);
        if (due.isEmpty()) return false;
        var config = due.get();
        var source = configs.lockSource(config.sourceId);
        try {
            config.nextRunAt = ImportConfigs.nextRun(config.cronExpression, now);
        } catch (tutor.assignmentservice.common.error.ApiException invalidSchedule) {
            config.nextRunAt = null;
            config.enabled = false;
            return true;
        }
        if (source.enabled && !jobs.existsBySourceIdAndStatusIn(source.id, ACTIVE)) {
            create(source.id, config.id, config.payload, null, null, config.actorId, ImportJob.Trigger.SCHEDULED, now);
        }
        return true;
    }

    private ImportJob create(int sourceId, UUID configId, String payload, String command, UUID retryOf, UUID actor,
                             ImportJob.Trigger trigger, Instant now) {
        var job = new ImportJob();
        job.id = UUID.randomUUID();
        job.sourceId = sourceId;
        job.configId = configId;
        job.actorId = actor;
        job.triggerType = trigger;
        job.snapshot = payload;
        job.status = ImportJob.Status.PENDING;
        job.commandKey = command;
        job.retryOfJobId = retryOf;
        job.createdAt = now;
        return jobs.save(job);
    }

    @Transactional(readOnly = true)
    public Page<ImportDtos.Job> history(ImportDtos.JobFilter filter, Integer requested, String cursor) {
        Instant from = filter.from() == null ? Instant.parse("0001-01-01T00:00:00Z") : filter.from();
        Instant to = filter.to() == null ? Instant.parse("9999-12-31T23:59:59Z") : filter.to();
        if (!from.isBefore(to)) throw ImportConfigs.bad("Invalid import history date range");
        var scope = pages.scope("import-jobs", filter.toString());
        var position = pages.start(cursor, scope);
        int limit = CursorCodec.limit(requested);
        var rows = jobs.history(filter.sourceId(), filter.configId(), filter.status(), filter.triggerType(), from, to,
                position.createdAt(), position.id(), PageRequest.of(0, limit + 1));
        return pages.page(rows, limit, ImportJobs::view, row -> new Position(row.createdAt, row.id), scope);
    }

    @Transactional(readOnly = true)
    public ImportDtos.Job detail(UUID id) { return view(get(id)); }

    @Transactional(readOnly = true)
    public Page<ImportDtos.Error> errors(UUID id, Integer requested, String cursor) {
        get(id);
        var scope = pages.scope("import-errors", id.toString());
        int limit = CursorCodec.limit(requested);
        long after = cursor == null ? 0 : Long.parseLong(cursors.decodeCatalog(cursor, scope).sortKey());
        var rows = errors.findByJobIdAndIdGreaterThanOrderById(id, after, PageRequest.of(0, limit + 1));
        boolean more = rows.size() > limit;
        String next = more ? cursors.encodeCatalog(new CatalogPosition(rows.get(limit - 1).id.toString(), id.toString()), scope) : null;
        return new Page<>(rows.stream().limit(limit)
                .map(row -> new ImportDtos.Error(row.id, row.externalKey, row.errorCode, row.message, row.createdAt)).toList(), next, more);
    }

    private ImportJob get(UUID id) { return jobs.findById(id).orElseThrow(ImportConfigs::missing); }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

    private static String command(String scope, String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,100}")) throw ImportConfigs.bad("Invalid Idempotency-Key");
        return scope + ":" + key;
    }

    private static ImportDtos.JobReceipt receipt(ImportJob job) {
        return new ImportDtos.JobReceipt(job.id, ImportJob.Status.PENDING, job.createdAt);
    }

    private static ImportDtos.Job view(ImportJob job) {
        return new ImportDtos.Job(job.id, job.sourceId, job.configId, job.triggerType, job.status,
                job.processedCount, job.createdCount, job.updatedCount, job.skippedCount, job.failedCount,
                job.startedAt, job.finishedAt, job.createdAt, job.retryOfJobId, job.errorCode);
    }
}
