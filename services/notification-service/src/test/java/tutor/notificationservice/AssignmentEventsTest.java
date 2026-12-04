package tutor.notificationservice;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static tutor.notificationservice.AssignmentEvents.Role;
import static tutor.notificationservice.AssignmentEvents.Type;

class AssignmentEventsTest {
    private static final String TOPIC = "assignment.events.v1";
    private static final UUID STUDENT = UUID.fromString("00000000-0000-4000-8000-000000000301");
    private static final UUID TEACHER = UUID.fromString("00000000-0000-4000-8000-000000000401");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-4000-8000-000000000601");
    private final ObjectMapper json = new ObjectMapper();
    private final AssignmentEvents events = new AssignmentEvents(json);

    @ParameterizedTest
    @EnumSource(Type.class)
    void acceptsContractFixtureAndRoutesToTheExpectedRole(Type type) throws IOException {
        var fixture = fixture(type);
        var decoded = decode(fixture);
        assertNull(decoded.rejection());
        var event = decoded.event();
        assertEquals(type, event.type());
        assertEquals(UUID.fromString(fixture.path("eventId").asString()), event.id());
        assertEquals(UUID.fromString(fixture.path("aggregateId").asString()), event.aggregateId());
        assertEquals(fixture.path("aggregateSequence").asLong(), event.aggregateSequence());
        var recipient = event.recipient();
        switch (type) {
            case SubmissionReceived -> {
                assertEquals(Role.TEACHER, recipient.role());
                assertEquals(TEACHER, recipient.userId());
                assertTrue(recipient.accepts(TEACHER, Set.of("TEACHER"), false));
                assertFalse(recipient.accepts(STUDENT, Set.of("TEACHER"), false));
            }
            case TaskImportFailed -> {
                assertEquals(Role.ADMIN, recipient.role());
                assertNull(recipient.userId());
                assertTrue(recipient.accepts(ADMIN, Set.of("ADMIN"), false));
                assertFalse(recipient.accepts(ADMIN, Set.of("ADMIN"), true));
                assertFalse(recipient.accepts(ADMIN, Set.of("TEACHER"), false));
            }
            default -> {
                assertEquals(Role.STUDENT, recipient.role());
                assertEquals(STUDENT, recipient.userId());
                assertTrue(recipient.accepts(STUDENT, Set.of("STUDENT"), false));
                assertFalse(recipient.accepts(STUDENT, Set.of("PARENT"), false));
                assertFalse(recipient.accepts(STUDENT, Set.of("STUDENT"), true));
            }
        }
    }

    @Test
    void expiresReminderAtFirstDeadlineAndRequiresAnEligibleCurrentRevision() throws IOException {
        var decoded = decode(fixture(Type.AssignmentDeadlineReminder));
        assertNull(decoded.rejection());
        var event = decoded.event();
        var reminder = event.reminder();
        assertEquals(new AssignmentEvents.ReminderRequest(event.aggregateId(), STUDENT, 2), reminder.request());
        assertEquals(72, reminder.offsetHours());
        Instant now = event.occurredAt();
        Instant examDeadline = now.plus(Duration.ofHours(2));
        var valid = new AssignmentEvents.ReminderValidity(true, examDeadline);
        assertEquals(examDeadline, event.expiresAt(now, valid).orElseThrow());
        assertTrue(event.expiresAt(examDeadline, valid).isEmpty());
        assertTrue(event.expiresAt(now, new AssignmentEvents.ReminderValidity(false, examDeadline)).isEmpty());
        assertTrue(event.expiresAt(now, null).isEmpty());
        assertTrue(event.expiresAt(now, new AssignmentEvents.ReminderValidity(true, null)).isEmpty());

        var lateDeadline = new AssignmentEvents.ReminderValidity(true, event.deadline());
        Instant eventTtl = now.plus(Duration.ofHours(24));
        assertEquals(eventTtl, event.expiresAt(now, lateDeadline).orElseThrow());
        assertTrue(event.expiresAt(eventTtl, lateDeadline).isEmpty());

        var shortReminder = fixture(Type.AssignmentDeadlineReminder);
        var data = (ObjectNode) shortReminder.path("payload");
        data.put("offsetHours", 1).put("dueAt", "2026-12-03T18:00:00Z");
        var shortEvent = decode(shortReminder).event();
        assertEquals(shortEvent.deadline(), shortEvent.expiresAt(now, valid).orElseThrow());
        assertTrue(shortEvent.expiresAt(shortEvent.deadline(), valid).isEmpty());
    }

    @Test
    void rejectsUnsupportedFormatsWithoutLosingTheOriginalEventId() throws IOException {
        var fixture = fixture(Type.AssignmentPublished);
        var eventId = UUID.fromString(fixture.path("eventId").asString());
        fixture.put("eventVersion", 2);
        var unknownVersion = decode(fixture);
        assertEquals("UNSUPPORTED_VERSION", unknownVersion.rejection());
        assertEquals(eventId, unknownVersion.id());
        assertNull(unknownVersion.event());

        fixture.put("eventVersion", 1).put("eventType", "TaskDraftSaved");
        assertEquals("UNSUPPORTED_TYPE", decode(fixture).rejection());

        var malformed = events.decode(TOPIC, 2, 8, null, "{".getBytes(StandardCharsets.UTF_8));
        assertEquals("INVALID_PAYLOAD", malformed.rejection());
        assertEquals(malformed.id(), events.decode(TOPIC, 2, 8, null, null).id());
        assertNotEquals(malformed.id(), events.decode(TOPIC, 2, 9, null, null).id());
    }

    @Test
    void rejectsWrongKafkaKeyAggregateAndReminderOffset() throws IOException {
        var fixture = fixture(Type.AssignmentDeadlineReminder);
        var badKey = events.decode(TOPIC, 2, 8, STUDENT.toString().getBytes(StandardCharsets.UTF_8),
                json.writeValueAsBytes(fixture));
        assertEquals("INVALID_PAYLOAD", badKey.rejection());

        ((ObjectNode) fixture.path("payload")).put("submissionId", STUDENT.toString());
        assertEquals("INVALID_PAYLOAD", decode(fixture).rejection());
        fixture = fixture(Type.AssignmentDeadlineReminder);
        ((ObjectNode) fixture.path("payload")).put("offsetHours", 2);
        assertEquals("INVALID_PAYLOAD", decode(fixture).rejection());
    }

    private AssignmentEvents.Decoded decode(JsonNode root) {
        var key = root.path("aggregateId").asString().getBytes(StandardCharsets.UTF_8);
        return events.decode(TOPIC, 0, 0, key, json.writeValueAsBytes(root));
    }

    private ObjectNode fixture(Type type) throws IOException {
        try (var input = getClass().getResourceAsStream("/kafka/assignment-v1.json")) {
            assertNotNull(input);
            for (var value : json.readTree(input)) {
                if (type.name().equals(value.path("eventType").asString())) return (ObjectNode) value;
            }
        }
        throw new AssertionError("Missing Kafka fixture: " + type);
    }
}
