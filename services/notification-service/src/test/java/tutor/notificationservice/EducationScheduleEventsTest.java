package tutor.notificationservice;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

class EducationScheduleEventsTest {
    private static final UUID COURSE = UUID.fromString("df838388-b978-48f1-a4c6-c1e09092005b");
    private static final UUID EVENT = UUID.fromString("da4bd1c7-51dd-4265-9ed5-d13ec63d5118");
    private static final String TOPIC = "education.schedule.v1";
    private final EducationScheduleEvents events = new EducationScheduleEvents(new ObjectMapper());

    @Test
    void rendersRescheduledLessonAndDropsPrivateReason() {
        var decoded = decode("LessonRescheduled", 1, """
                "lesson":{"kind":"SINGLE","singleLessonId":"fbdaa701-5519-45f1-bcb3-8385998c3288"},
                "oldStartsAt":"2026-12-03T11:00:00Z","oldEndsAt":"2026-12-03T12:00:00Z",
                "newStartsAt":"2026-12-04T13:00:00Z","newEndsAt":"2026-12-04T14:00:00Z",
                "reason":"Личная причина"
                """);
        assertNull(decoded.rejection());
        var event = decoded.event();
        assertEquals(COURSE, event.courseId());
        String stored = events.payload(event);
        assertFalse(stored.contains("reason"));
        assertEquals(event, events.readStored(EVENT, event.type().name(), event.occurredAt(), stored));
        var message = message(event);
        assertTrue(message.text().contains("03.12.2026 14:00 (+03:00)"));
        assertTrue(message.text().contains("04.12.2026 16:00 (+03:00)"));
        assertTrue(message.email("student@example.org").html().contains("https://platform.example.org/learn"));
        assertFalse(message.text().contains("Личная причина"));
    }

    @Test
    void rendersCancellationAndSeriesStopWithTheirOwnDates() {
        var cancellation = decode("LessonCancelled", 1, """
                "lesson":{"kind":"RECURRING","seriesId":"fbdaa701-5519-45f1-bcb3-8385998c3288","originalDate":"2026-12-05"},
                "oldStartsAt":"2026-12-05T11:00:00Z","oldEndsAt":"2026-12-05T12:00:00Z"
                """);
        var stop = decode("LessonSeriesStopped", 1, """
                "lesson":{"kind":"RECURRING","seriesId":"fbdaa701-5519-45f1-bcb3-8385998c3288","originalDate":null},
                "stopFromDate":"2026-12-05"
                """);
        assertNull(cancellation.rejection());
        assertNull(stop.rejection());
        assertTrue(message(cancellation.event()).text().contains("05.12.2026 14:00 (+03:00)"));
        assertTrue(message(stop.event()).text().contains("с 05.12.2026"));
    }

    @Test
    void rejectsUnsupportedOrMalformedRecordsWithStableDiagnosticIds() {
        assertEquals("UNSUPPORTED_VERSION", decode("LessonCancelled", 2, "\"lesson\":null").rejection());
        assertEquals("UNSUPPORTED_TYPE", decode("LessonCreated", 1, "\"lesson\":null").rejection());
        assertEquals("INVALID_PAYLOAD", decode("LessonCancelled", 1, "\"lesson\":null").rejection());
        var malformed = events.decode(TOPIC, 2, 11, bytes(COURSE.toString()), bytes("{"));
        assertEquals("INVALID_PAYLOAD", malformed.rejection());
        assertEquals(malformed.id(), events.decode(TOPIC, 2, 11, null, null).id());
        assertNotEquals(malformed.id(), events.decode(TOPIC, 2, 12, null, null).id());
    }

    private EducationScheduleEvents.Decoded decode(String type, int version, String fields) {
        String json = """
                {"eventId":"%s","schemaVersion":%d,"type":"%s","occurredAt":"2026-12-03T10:00:00Z",
                 "courseId":"%s",%s}
                """.formatted(EVENT, version, type, COURSE, fields);
        return events.decode(TOPIC, 2, 11, bytes(COURSE.toString()), bytes(json));
    }

    private static EducationMessage message(EducationScheduleEvents.Event event) {
        return EducationMessage.from(event, ZoneId.of("Europe/Moscow"), URI.create("https://platform.example.org"));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
