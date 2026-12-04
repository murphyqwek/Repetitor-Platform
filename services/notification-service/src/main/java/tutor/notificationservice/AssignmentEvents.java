package tutor.notificationservice;

import java.nio.charset.CharacterCodingException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import static tutor.notificationservice.KafkaEventJson.*;

class AssignmentEvents {
    static final String SOURCE = "ASSIGNMENT";
    private static final Duration TTL = Duration.ofHours(24);
    private final ObjectMapper mapper;
    private final ObjectReader reader;

    AssignmentEvents(ObjectMapper mapper) {
        this.mapper = mapper;
        reader = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    enum Role { STUDENT, TEACHER, ADMIN }

    enum Type {
        AssignmentPublished(Role.STUDENT),
        AssignmentDeadlineChanged(Role.STUDENT),
        AssignmentDeadlineReminder(Role.STUDENT),
        AssignmentRevoked(Role.STUDENT),
        SubmissionReceived(Role.TEACHER),
        SubmissionReviewed(Role.STUDENT),
        SubmissionGradeUpdated(Role.STUDENT),
        TaskImportFailed(Role.ADMIN);

        private final Role role;

        Type(Role role) {
            this.role = role;
        }
    }

    record Recipient(Role role, UUID userId) {
        boolean accepts(UUID candidate, Collection<String> roles, boolean blocked) {
            return candidate != null && !blocked && roles.contains(role.name())
                    && (userId == null || userId.equals(candidate));
        }
    }

    record ReminderRequest(UUID submissionId, UUID studentId, long deadlineRevision) {}
    record Reminder(ReminderRequest request, int offsetHours, Instant scheduledAt) {}
    record ReminderValidity(boolean eligible, Instant effectiveDeadlineAt) {}

    record Event(UUID id, Type type, Instant occurredAt, UUID aggregateId, long aggregateSequence,
                 Recipient recipient, String title, Instant deadline, Reminder reminder) {
        Instant retryUntil() {
            Instant expires = occurredAt.plus(TTL);
            return reminder != null && deadline.isBefore(expires) ? deadline : expires;
        }

        Optional<Instant> expiresAt(Instant now, ReminderValidity validity) {
            Instant expires = retryUntil();
            if (reminder != null) {
                if (validity == null || !validity.eligible() || validity.effectiveDeadlineAt() == null) {
                    return Optional.empty();
                }
                if (validity.effectiveDeadlineAt().isBefore(expires)) expires = validity.effectiveDeadlineAt();
            }
            return now.isBefore(expires) ? Optional.of(expires) : Optional.empty();
        }
    }

    record Decoded(UUID id, Event event, String rejection) {}

    void record(EventNotificationStore store, Decoded decoded) {
        var event = decoded.event();
        if (event == null) {
            store.record(SOURCE, decoded.id(), null, decoded.rejection());
            return;
        }
        var payload = mapper.createObjectNode().put("aggregateId", event.aggregateId().toString())
                .put("aggregateSequence", event.aggregateSequence());
        if (event.recipient().userId() != null) payload.put("userId", event.recipient().userId().toString());
        if (event.title() != null) payload.put("title", event.title());
        if (event.deadline() != null) payload.put("deadline", event.deadline().toString());
        if (event.reminder() != null) {
            payload.put("deadlineRevision", event.reminder().request().deadlineRevision())
                    .put("offsetHours", event.reminder().offsetHours())
                    .put("scheduledAt", event.reminder().scheduledAt().toString());
        }
        store.record(SOURCE, event.id(), new EventNotificationStore.Event(event.id(), event.type().name(),
                event.occurredAt(), mapper.writeValueAsString(payload)), null);
    }

    Event readStored(EventNotificationStore.Event event) {
        var payload = mapper.readTree(event.payload());
        var type = Type.valueOf(event.type());
        var aggregate = uuid(text(payload, "aggregateId"));
        var user = type.role == Role.ADMIN ? null : uuid(text(payload, "userId"));
        var deadline = optionalText(payload, "deadline");
        var reminder = type == Type.AssignmentDeadlineReminder
                ? new Reminder(new ReminderRequest(aggregate, user, longAtLeast(payload, "deadlineRevision", 1)),
                    nonNegativeInt(payload, "offsetHours"), timestamp(payload, "scheduledAt")) : null;
        return new Event(event.id(), type, event.occurredAt(), aggregate, longAtLeast(payload, "aggregateSequence", 1),
                new Recipient(type.role, user), optionalText(payload, "title"), deadline == null ? null : instant(deadline), reminder);
    }

    Decoded decode(String topic, int partition, long offset, byte[] key, byte[] payload) {
        UUID id = recordId(topic, partition, offset);
        try {
            var root = object(reader, payload);
            id = uuid(text(root, "eventId"));
            var version = root.path("eventVersion");
            if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != 1) {
                return new Decoded(id, null, "UNSUPPORTED_VERSION");
            }
            Type type;
            try {
                type = Type.valueOf(text(root, "eventType"));
            } catch (IllegalArgumentException ex) {
                return new Decoded(id, null, "UNSUPPORTED_TYPE");
            }
            boolean importEvent = type == Type.TaskImportFailed;
            String aggregateType = importEvent ? "IMPORT_JOB" : "SUBMISSION";
            if (!"assignment-service".equals(text(root, "producer"))
                    || !aggregateType.equals(text(root, "aggregateType"))) throw new IllegalArgumentException();

            UUID aggregateId = uuid(text(root, "aggregateId"));
            requireKey(key, aggregateId);
            long sequence = longAtLeast(root, "aggregateSequence", 1);
            Instant occurredAt = timestamp(root, "occurredAt");
            uuid(text(root, "correlationId"));
            var data = root.path("payload");
            if (!data.isObject() || !aggregateId.equals(uuid(text(data, importEvent ? "jobId" : "submissionId")))) {
                throw new IllegalArgumentException();
            }
            var event = readEvent(id, type, occurredAt, aggregateId, sequence, data);
            return new Decoded(id, event, null);
        } catch (IllegalArgumentException | DateTimeException | CharacterCodingException | JacksonException ex) {
            return new Decoded(id, null, "INVALID_PAYLOAD");
        }
    }

    private static Event readEvent(UUID id, Type type, Instant occurredAt, UUID aggregateId, long sequence, JsonNode data) {
        UUID userId = switch (type.role) {
            case STUDENT -> uuid(text(data, "studentId"));
            case TEACHER -> uuid(text(data, "teacherId"));
            case ADMIN -> null;
        };
        String title = type.role == Role.ADMIN ? null : nonBlank(data, "title");
        if (type != Type.TaskImportFailed && type != Type.SubmissionGradeUpdated) uuid(text(data, "assignmentId"));
        Instant deadline = null;
        Reminder reminder = null;
        switch (type) {
            case AssignmentPublished -> {
                uuid(text(data, "teacherId"));
                String mode = text(data, "mode");
                if (!"HOMEWORK".equals(mode) && !"EXAM".equals(mode)) throw new IllegalArgumentException();
                deadline = timestamp(data, "dueAt");
            }
            case AssignmentDeadlineChanged -> {
                timestamp(data, "oldDueAt");
                timestamp(data, "newDueAt");
                deadline = timestamp(data, "effectiveDeadlineAt");
                longAtLeast(data, "deadlineRevision", 1);
            }
            case AssignmentDeadlineReminder -> {
                deadline = timestamp(data, "dueAt");
                int offset = nonNegativeInt(data, "offsetHours");
                if (offset != 72 && offset != 24 && offset != 1) throw new IllegalArgumentException();
                Instant scheduledAt = timestamp(data, "scheduledAt");
                var request = new ReminderRequest(aggregateId, userId, longAtLeast(data, "deadlineRevision", 1));
                reminder = new Reminder(request, offset, scheduledAt);
            }
            case AssignmentRevoked -> optionalText(data, "reason");
            case SubmissionReceived -> {
                timestamp(data, "submittedAt");
                if (nonNegativeInt(data, "manualTaskCount") == 0) throw new IllegalArgumentException();
            }
            case SubmissionReviewed -> {
                checkScores(data, "finalScore");
                timestamp(data, "reviewedAt");
            }
            case SubmissionGradeUpdated -> {
                checkScores(data, "oldFinalScore", "newFinalScore");
                longAtLeast(data, "reviewRevision", 0);
            }
            case TaskImportFailed -> {
                nonBlank(data, "sourceCode");
                String status = text(data, "status");
                if (!"FAILED".equals(status) && !"COMPLETED_WITH_ERRORS".equals(status)) {
                    throw new IllegalArgumentException();
                }
                nonNegativeInt(data, "processedCount");
                nonNegativeInt(data, "failedCount");
                timestamp(data, "finishedAt");
            }
        }
        return new Event(id, type, occurredAt, aggregateId, sequence, new Recipient(type.role, userId), title,
                deadline, reminder);
    }

    private static void checkScores(JsonNode data, String... fields) {
        int max = nonNegativeInt(data, "maxScore");
        if (max == 0) throw new IllegalArgumentException();
        for (String field : fields) {
            if (nonNegativeInt(data, field) > max) throw new IllegalArgumentException();
        }
        if (data.hasNonNull("testScore") && data.hasNonNull("schoolMark")) throw new IllegalArgumentException();
        if (data.hasNonNull("testScore")) nonNegativeInt(data, "testScore");
        if (data.hasNonNull("schoolMark")) nonNegativeInt(data, "schoolMark");
    }

    private static Instant timestamp(JsonNode data, String field) {
        return instant(text(data, field));
    }

    private static String nonBlank(JsonNode data, String field) {
        String value = text(data, field);
        if (value.isBlank()) throw new IllegalArgumentException();
        return value;
    }

    private static long longAtLeast(JsonNode data, String field, long minimum) {
        var node = data.path(field);
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < minimum) {
            throw new IllegalArgumentException();
        }
        return node.longValue();
    }

    private static int nonNegativeInt(JsonNode data, String field) {
        var node = data.path(field);
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 0) {
            throw new IllegalArgumentException();
        }
        return node.intValue();
    }
}
