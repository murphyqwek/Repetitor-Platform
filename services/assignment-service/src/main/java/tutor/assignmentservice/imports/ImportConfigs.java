package tutor.assignmentservice.imports;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import tutor.assignmentservice.common.error.ApiException;
import tutor.assignmentservice.common.pagination.CursorCodec;
import tutor.assignmentservice.common.pagination.CursorCodec.Position;
import tutor.assignmentservice.exam.CatalogDtos.Page;
import tutor.assignmentservice.security.CurrentUser;

@Service
class ImportConfigs {
    private static final int MAX_PAYLOAD_LENGTH = 2_000_000;
    private final ImportSourceRepository sources;
    private final ImportConfigRepository configs;
    private final ImportPages pages;
    private final ObjectMapper json;
    private final Clock clock;

    ImportConfigs(ImportSourceRepository sources, ImportConfigRepository configs,
                  ImportPages pages, ObjectMapper json, Clock clock) {
        this.sources = sources;
        this.configs = configs;
        this.pages = pages;
        this.json = json;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<ImportDtos.Source> sources() {
        return sources.findAllByOrderById().stream().filter(row -> !"DEMO".equals(row.code) && !"FIPI".equals(row.code))
                .map(ImportConfigs::sourceView).toList();
    }

    @Transactional
    public ImportDtos.Source toggle(int id, boolean enabled) {
        var row = lockSource(id);
        if (enabled && "FIPI".equals(row.code)) throw conflict("IMPORT_SOURCE_DISABLED", "FIPI import is paused");
        if (!enabled && ("FILE".equals(row.code) || Math100Imports.CODE.equals(row.code))) {
            throw conflict("IMPORT_SOURCE_ALWAYS_ENABLED", "File and Math100 imports are always enabled");
        }
        row.enabled = enabled;
        return sourceView(row);
    }

    @Transactional(readOnly = true)
    public Page<ImportDtos.ConfigSummary> list(Integer sourceId, Boolean enabled, Integer requested, String cursor) {
        var scope = pages.scope("import-configs", sourceId + ":" + enabled);
        var position = pages.start(cursor, scope);
        int limit = CursorCodec.limit(requested);
        var rows = configs.list(sourceId, enabled, position.createdAt(), position.id(), PageRequest.of(0, limit + 1));
        return pages.page(rows, limit, row -> new ImportDtos.ConfigSummary(row.id, row.sourceId, row.subjectId, row.name,
                        row.cronExpression, row.enabled, row.nextRunAt, row.createdAt, row.updatedAt),
                row -> new Position(row.createdAt, row.id), scope);
    }

    @Transactional(readOnly = true)
    public ImportDtos.Config get(UUID id) {
        return configView(configs.findById(id).filter(row -> row.deletedAt == null).orElseThrow(ImportConfigs::missing));
    }

    @Transactional
    public ImportDtos.Config create(ImportDtos.ConfigInput input) {
        var source = lockSource(input.sourceId());
        var row = new ImportConfig();
        row.id = UUID.randomUUID();
        row.sourceId = input.sourceId();
        row.createdAt = now();
        revise(row, input, source.code);
        return configView(configs.save(row));
    }

    @Transactional
    public ImportDtos.Config update(UUID id, ImportDtos.ConfigInput input) {
        var row = lockConfig(id);
        if (row.sourceId != input.sourceId()) throw bad("Import source cannot change");
        revise(row, input, sources.findById(row.sourceId).orElseThrow().code);
        return configView(row);
    }

    @Transactional
    public void delete(UUID id) {
        var row = lockConfig(id);
        row.deletedAt = now();
        row.updatedAt = row.deletedAt;
        row.enabled = false;
        row.nextRunAt = null;
    }

    ImportSource lockSource(int id) {
        return sources.lock(id).filter(row -> !"DEMO".equals(row.code)).orElseThrow(ImportConfigs::missing);
    }

    ImportSource source(String code) {
        return sources.findByCode(code).orElseThrow(ImportConfigs::missing);
    }

    ImportConfig lockConfig(UUID id) {
        return configs.findByIdAndDeletedAtIsNull(id).orElseThrow(ImportConfigs::missing);
    }

    private void revise(ImportConfig row, ImportDtos.ConfigInput input, String sourceCode) {
        if (input.subjectId() > Short.MAX_VALUE || !sources.subjectExists(input.subjectId())) throw bad("Unknown subject");
        String payload = configPayload(sourceCode, input);
        String cron = input.cronExpression() == null || input.cronExpression().isBlank()
                ? null : input.cronExpression().strip();
        if (input.enabled() && cron == null) throw bad("An enabled schedule requires a cron expression");
        Instant now = now();
        Instant nextRun = cron == null ? null : nextRun(cron, now);
        row.name = input.name().strip();
        row.subjectId = input.subjectId().shortValue();
        row.actorId = CurrentUser.get().id();
        row.payload = payload;
        row.cronExpression = cron;
        row.enabled = input.enabled();
        row.nextRunAt = row.enabled ? nextRun : null;
        row.updatedAt = now;
    }

    private String configPayload(String sourceCode, ImportDtos.ConfigInput input) {
        if ("FIPI".equals(sourceCode)) throw conflict("IMPORT_SOURCE_DISABLED", "FIPI import is paused");
        var settings = input.config();
        if (Math100Imports.CODE.equals(sourceCode)) {
            if (input.subjectId() != Math100Imports.SUBJECT || (settings.tasks() != null && !settings.tasks().isEmpty()))
                throw bad("Math100 imports mathematics directly from its catalogue");
            return json.createObjectNode().put("math100Topic", settings.math100Topic()).toString();
        }
        if (settings.math100Topic() != null || settings.tasks() == null || settings.tasks().isEmpty())
            throw bad("Provide a non-empty task list for this source");
        var tasks = settings.tasks().stream().map(node -> {
            if (node instanceof ObjectNode item && item.path("task") instanceof ObjectNode task) {
                var previous = task.get("subjectId");
                if (previous != null && (!previous.isIntegralNumber() || previous.asInt() != input.subjectId())) {
                    throw bad("Task subject differs from the selected subject");
                }
                var copy = item.deepCopy();
                ((ObjectNode) copy.get("task")).put("subjectId", input.subjectId());
                return copy;
            }
            return node;
        }).toList();
        String payload = json.writeValueAsString(tasks);
        if (payload.length() > MAX_PAYLOAD_LENGTH) throw bad("Import data exceeds the size limit");
        return payload;
    }

    static Instant nextRun(String cron, Instant now) {
        try {
            var next = CronExpression.parse(cron).next(now.atOffset(ZoneOffset.UTC));
            if (next == null) throw bad("Schedule has no next run");
            return next.toInstant();
        } catch (IllegalArgumentException ex) {
            throw bad("Invalid Spring cron expression");
        }
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

    private ImportDtos.Config configView(ImportConfig row) {
        var payload = json.readTree(row.payload);
        var topic = payload.path("math100Topic");
        var config = payload.isArray()
                ? new ImportDtos.ConfigData(payload.valueStream().toList())
                : new ImportDtos.ConfigData(null, topic.isString() ? topic.asString() : null);
        return new ImportDtos.Config(row.id, row.sourceId, row.subjectId, row.name, config,
                row.cronExpression, row.enabled, row.nextRunAt, row.createdAt, row.updatedAt);
    }

    private static ImportDtos.Source sourceView(ImportSource row) {
        return new ImportDtos.Source(row.id, row.code, row.name, row.enabled);
    }

    static ApiException bad(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", detail);
    }

    static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "IMPORT_NOT_FOUND", "Import resource not found");
    }

    static ApiException conflict(String code, String detail) {
        return new ApiException(HttpStatus.CONFLICT, code, detail);
    }
}
