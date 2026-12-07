package tutor.assignmentservice.outbox;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class AssignmentOutbox {
    private final AssignmentOutboxRepository events;
    private final ObjectMapper json;

    AssignmentOutbox(AssignmentOutboxRepository events, ObjectMapper json) {
        this.events = events;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void taskImportFailed(UUID jobId, String sourceCode, String status, int processed, int failed, Instant finishedAt) {
        var row = new AssignmentOutboxEvent();
        row.id = UUID.randomUUID();
        row.aggregateId = jobId;
        row.availableAt = finishedAt;
        row.payload = json.writeValueAsString(Map.of(
                "eventId", row.id, "eventType", "TaskImportFailed", "eventVersion", 1,
                "producer", "assignment-service", "aggregateType", "IMPORT_JOB", "aggregateId", jobId,
                "aggregateSequence", 1, "occurredAt", finishedAt.toString(), "correlationId", jobId,
                "payload", Map.of("jobId", jobId, "sourceCode", sourceCode, "status", status,
                        "processedCount", processed, "failedCount", failed, "finishedAt", finishedAt.toString())));
        events.save(row);
    }
}
