package tutor.assignmentservice.outbox;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tutor.assignmentservice.exam.ExamScoreConverter.Score;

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
        append("TaskImportFailed", "IMPORT_JOB", jobId, jobId, 1, finishedAt,
                Map.of("jobId", jobId, "sourceCode", sourceCode, "status", status,
                        "processedCount", processed, "failedCount", failed, "finishedAt", finishedAt.toString()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void assignmentPublished(UUID assignment, UUID submission, UUID student, UUID teacher,
                                    String title, String mode, Instant dueAt, Instant publishedAt) {
        append("AssignmentPublished", "SUBMISSION", submission, assignment, 1, publishedAt,
                Map.of("assignmentId", assignment, "submissionId", submission, "studentId", student, "teacherId", teacher,
                        "title", title, "mode", mode, "dueAt", dueAt.toString()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void submissionReceived(UUID assignment, UUID submission, UUID student, UUID teacher,
                                   String title, int manualTaskCount, long sequence, Instant now) {
        append("SubmissionReceived", "SUBMISSION", submission, assignment, sequence, now,
                Map.of("assignmentId", assignment, "submissionId", submission, "studentId", student, "teacherId", teacher,
                        "title", title, "manualTaskCount", manualTaskCount, "submittedAt", now.toString()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void submissionReviewed(UUID assignment, UUID submission, UUID student, String title, int score,
                                   int maximum, Score converted, long sequence, Instant now) {
        var payload = new LinkedHashMap<String, Object>(Map.of("assignmentId", assignment, "submissionId", submission,
                "studentId", student, "title", title, "finalScore", score, "maxScore", maximum, "reviewedAt", now.toString()));
        payload.put("testScore", converted.testScore());
        payload.put("schoolMark", converted.schoolMark());
        append("SubmissionReviewed", "SUBMISSION", submission, assignment, sequence, now, payload);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void submissionGradeUpdated(UUID assignment, UUID submission, UUID student, String title, int oldScore, int score,
                                       int maximum, Score converted, int revision, long sequence, Instant now) {
        var payload = new LinkedHashMap<String, Object>(Map.of("submissionId", submission, "studentId", student, "title", title,
                "oldFinalScore", oldScore, "newFinalScore", score, "maxScore", maximum, "reviewRevision", revision));
        payload.put("testScore", converted.testScore());
        payload.put("schoolMark", converted.schoolMark());
        append("SubmissionGradeUpdated", "SUBMISSION", submission, assignment, sequence, now, payload);
    }

    private void append(String type, String aggregateType, UUID aggregate, UUID correlation, long sequence,
                        Instant now, Map<String, Object> payload) {
        var row = new AssignmentOutboxEvent();
        row.id = UUID.randomUUID();
        row.aggregateId = aggregate;
        row.aggregateSequence = sequence;
        row.availableAt = now;
        row.payload = json.writeValueAsString(Map.of(
                "eventId", row.id, "eventType", type, "eventVersion", 1,
                "producer", "assignment-service", "aggregateType", aggregateType, "aggregateId", aggregate,
                "aggregateSequence", sequence, "occurredAt", now.toString(), "correlationId", correlation, "payload", payload));
        events.save(row);
    }
}
