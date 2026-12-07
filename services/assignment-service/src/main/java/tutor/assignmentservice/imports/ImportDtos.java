package tutor.assignmentservice.imports;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import tools.jackson.databind.JsonNode;

final class ImportDtos {
    private ImportDtos() {}

    record Source(int id, String code, String name, boolean enabled) {}
    record Enable(@NotNull Boolean enabled) {}
    record ConfigData(@Size(max = 100) List<@NotNull JsonNode> tasks,
                      @Size(max = 16) @Pattern(regexp = Math100Imports.TOPIC_CODE) String math100Topic) {
        ConfigData(List<JsonNode> tasks) { this(tasks, null); }
    }
    record ConfigInput(@NotNull @Positive Integer sourceId, @NotNull @Positive Integer subjectId,
                       @NotBlank @Size(max = 120) String name,
                       @NotNull @jakarta.validation.Valid ConfigData config, @Size(max = 120) String cronExpression,
                       @NotNull Boolean enabled) {}
    record Config(UUID id, int sourceId, Short subjectId, String name, ConfigData config, String cronExpression, boolean enabled,
                  Instant nextRunAt, Instant createdAt, Instant updatedAt) {}
    record ConfigSummary(UUID id, int sourceId, Short subjectId, String name, String cronExpression, boolean enabled,
                         Instant nextRunAt, Instant createdAt, Instant updatedAt) {}
    record JobReceipt(UUID jobId, ImportJob.Status status, Instant createdAt) {}
    record Job(UUID id, int sourceId, UUID configId, ImportJob.Trigger triggerType, ImportJob.Status status,
               int processedCount, int createdCount, int updatedCount, int skippedCount, int failedCount,
               Instant startedAt, Instant finishedAt, Instant createdAt, UUID retryOfJobId, String errorCode) {}
    record JobFilter(Integer sourceId, UUID configId, ImportJob.Status status, ImportJob.Trigger triggerType,
                     @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                     @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {}
    record Error(long id, String externalKey, String errorCode, String message, Instant createdAt) {}
}
