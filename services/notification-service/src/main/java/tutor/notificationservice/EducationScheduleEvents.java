package tutor.notificationservice;

import java.nio.charset.CharacterCodingException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import static tutor.notificationservice.KafkaEventJson.*;

@Component
class EducationScheduleEvents {
    static final String SOURCE = "EDUCATION";
    private final ObjectMapper json;
    private final ObjectReader eventReader;

    EducationScheduleEvents(ObjectMapper json) {
        this.json = json;
        this.eventReader = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    enum Type { LessonRescheduled, LessonCancelled, LessonSeriesStopped }

    record Event(UUID id, Type type, Instant occurredAt, UUID courseId, Instant oldStartsAt,
                 Instant newStartsAt, LocalDate stopFromDate) {}
    record Decoded(UUID id, Event event, String rejection) {}

    Decoded decode(String topic, int partition, long offset, byte[] key, byte[] payload) {
        UUID id = recordId(topic, partition, offset);
        try {
            JsonNode root = object(eventReader, payload);
            id = uuid(text(root, "eventId"));
            var version = root.path("schemaVersion");
            if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != 1) {
                return new Decoded(id, null, "UNSUPPORTED_VERSION");
            }
            Type type;
            try {
                type = Type.valueOf(text(root, "type"));
            } catch (IllegalArgumentException ex) {
                return new Decoded(id, null, "UNSUPPORTED_TYPE");
            }
            UUID course = uuid(text(root, "courseId"));
            requireKey(key, course);
            Instant occurredAt = instant(text(root, "occurredAt"));
            Instant oldStart = optionalInstant(root, "oldStartsAt");
            Instant oldEnd = optionalInstant(root, "oldEndsAt");
            Instant newStart = optionalInstant(root, "newStartsAt");
            Instant newEnd = optionalInstant(root, "newEndsAt");
            String stop = optionalText(root, "stopFromDate");
            LocalDate stopDate = stop == null ? null : localDate(stop);
            validateTimes(type, oldStart, oldEnd, newStart, newEnd, stopDate);
            validateLesson(root.path("lesson"), type);
            return new Decoded(id, new Event(id, type, occurredAt, course, oldStart, newStart, stopDate), null);
        } catch (IllegalArgumentException | DateTimeException | CharacterCodingException | JacksonException ex) {
            return new Decoded(id, null, "INVALID_PAYLOAD");
        }
    }

    String payload(Event event) {
        var data = json.createObjectNode().put("courseId", event.courseId().toString());
        if (event.oldStartsAt() != null) data.put("oldStartsAt", event.oldStartsAt().toString());
        if (event.newStartsAt() != null) data.put("newStartsAt", event.newStartsAt().toString());
        if (event.stopFromDate() != null) data.put("stopFromDate", event.stopFromDate().toString());
        return json.writeValueAsString(data);
    }

    void record(EventNotificationStore store, Decoded decoded) {
        var event = decoded.event();
        store.record(SOURCE, decoded.id(), event == null ? null : new EventNotificationStore.Event(event.id(),
                event.type().name(), event.occurredAt(), payload(event)), decoded.rejection());
    }

    Event readStored(EventNotificationStore.Event event) {
        return readStored(event.id(), event.type(), event.occurredAt(), event.payload());
    }

    Event readStored(UUID id, String type, Instant occurredAt, String payload) {
        var root = json.readTree(payload);
        String stop = optionalText(root, "stopFromDate");
        return new Event(id, Type.valueOf(type), occurredAt, uuid(text(root, "courseId")),
                optionalInstant(root, "oldStartsAt"), optionalInstant(root, "newStartsAt"),
                stop == null ? null : localDate(stop));
    }

    private static void validateLesson(JsonNode lesson, Type type) {
        if (!lesson.isObject()) throw new IllegalArgumentException();
        String single = optionalText(lesson, "singleLessonId");
        String series = optionalText(lesson, "seriesId");
        String date = optionalText(lesson, "originalDate");
        String kind = text(lesson, "kind");
        if ("SINGLE".equals(kind) && type != Type.LessonSeriesStopped && single != null && series == null && date == null) {
            uuid(single);
        } else if ("RECURRING".equals(kind) && single == null && series != null && (date == null) == (type == Type.LessonSeriesStopped)) {
            uuid(series);
            if (date != null) localDate(date);
        } else {
            throw new IllegalArgumentException();
        }
    }

    private static void validateTimes(Type type, Instant oldStart, Instant oldEnd,
                                      Instant newStart, Instant newEnd, LocalDate stop) {
        boolean valid = switch (type) {
            case LessonRescheduled -> interval(oldStart, oldEnd) && interval(newStart, newEnd) && stop == null;
            case LessonCancelled -> interval(oldStart, oldEnd) && newStart == null && newEnd == null && stop == null;
            case LessonSeriesStopped -> oldStart == null && oldEnd == null && newStart == null && newEnd == null && stop != null;
        };
        if (!valid) throw new IllegalArgumentException();
    }

    private static boolean interval(Instant start, Instant end) {
        return start != null && end != null && start.isBefore(end);
    }

    private static Instant optionalInstant(JsonNode root, String field) {
        String value = optionalText(root, field);
        return value == null ? null : instant(value);
    }

    private static LocalDate localDate(String value) {
        if (value.length() != 10) throw new IllegalArgumentException();
        return LocalDate.parse(value);
    }

}
