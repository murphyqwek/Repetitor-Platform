package tutor.onlinelessonservice.room;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
class LessonRooms {
    private static final Logger LOG = LoggerFactory.getLogger(LessonRooms.class);
    private static final Set<String> SHAPES = Set.of("rectangle", "diamond", "ellipse", "text", "line", "arrow", "freedraw", "frame");
    private static final Set<String> STROKES = Set.of("line", "arrow", "freedraw");

    @Document("lesson_rooms")
    record Room(@Id String id, LessonAccess.Ref ref, String teacherId, Instant startedAt, Instant deadline,
                Instant scheduledStart, Instant scheduledEnd, boolean active, boolean closeMedia,
                long revision, String elements, String guardId) {
        String mediaName() { return "lesson-" + id; }
    }

    record View(String id, String courseTitle, String meetingUrl, Instant startsAt, Instant endsAt, String status,
                boolean canStart, boolean canFinish, boolean videoConfigured) {}
    record Board(long revision, JsonNode elements) {}

    private final MongoTemplate store;
    private final LessonAccess access;
    private final LessonMedia media;
    private final ObjectMapper json;

    LessonRooms(MongoTemplate store, LessonAccess access, LessonMedia media, ObjectMapper json) {
        this.store = store;
        this.access = access;
        this.media = media;
        this.json = json;
    }

    @PostConstruct
    void indexRooms() {
        store.indexOps(Room.class).createIndex(new Index().on("teacherId", Sort.Direction.ASC).unique()
                .partial(PartialIndexFilter.of(Criteria.where("active").is(true))));
    }

    View resolve(LessonAccess.Ref ref, String credential) {
        var context = access.require(ref, credential);
        return view(context, store.findById(id(ref), Room.class));
    }

    View start(LessonAccess.Ref ref, String credential) {
        var context = access.require(ref, credential);
        if (!context.owner()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Начать занятие может преподаватель курса.");
        var now = Instant.now();
        expire(Query.query(Criteria.where("teacherId").is(context.teacherId().toString()).and("deadline").lte(now)));
        var room = store.findById(id(ref), Room.class);
        if (room != null && room.startedAt() != null) {
            requireActive(room, context);
            return view(context, room);
        }
        if (!canStart(context, now)) throw conflict("Занятие можно начать за 15 минут до его начала и до окончания по расписанию.");
        access.requireGuardConfigured();
        room = claimStart(ref, context, room, now);
        if (room.startedAt() != null) {
            requireActive(room, context);
            return view(context, room);
        }
        if (!room.active()) throw conflict("Предыдущая попытка запуска ещё закрывается. Попробуйте снова.");

        LessonAccess.Guard guard;
        try {
            guard = access.reserve(ref, room.guardId(), context.teacherId());
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().is4xxClientError()) abandonStart(room);
            throw failure;
        }
        now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if (!now.isBefore(guard.endsAt())) {
            abandonStart(room);
            throw conflict("Время для запуска занятия истекло.");
        }
        var claim = startClaim(room);
        claim.addCriteria(Criteria.where("deadline").gt(now));
        store.updateFirst(claim, new Update().set("startedAt", now).set("deadline", now.plus(Duration.ofHours(6)))
                .set("scheduledStart", guard.startsAt()).set("scheduledEnd", guard.endsAt()), Room.class);
        var started = room(room.id());
        var current = context.withSchedule(guard);
        requireActive(started, current);
        return view(current, started);
    }

    private Room claimStart(LessonAccess.Ref ref, LessonAccess.Context context, Room prior, Instant now) {
        if (prior != null) {
            if (prior.active()) return prior;
            releaseGuard(prior);
            store.remove(Query.query(Criteria.where("_id").is(prior.id()).and("active").is(false)
                    .and("startedAt").is(null).and("guardId").is(null)), Room.class);
        }
        try {
            return store.insert(new Room(id(ref), ref, context.teacherId().toString(), null, now.plusSeconds(300),
                    null, null, true, false, 0, "[]", UUID.randomUUID().toString()));
        } catch (DuplicateKeyException exception) {
            var claimed = store.findById(id(ref), Room.class);
            if (claimed == null) throw conflict("У преподавателя уже идёт другое онлайн-занятие.");
            return claimed;
        }
    }

    private static Query startClaim(Room room) {
        return Query.query(Criteria.where("_id").is(room.id()).and("guardId").is(room.guardId())
                .and("active").is(true).and("startedAt").is(null));
    }

    private void abandonStart(Room room) {
        if (store.updateFirst(startClaim(room), new Update().set("active", false), Room.class).getModifiedCount() > 0) {
            releaseGuard(room);
        }
    }

    View get(String id, String credential) {
        LessonAccess.requireBearer(credential);
        var room = room(id);
        return view(access.require(room.ref(), credential), room);
    }

    View finish(String id, String credential) {
        LessonAccess.requireBearer(credential);
        var room = room(id);
        var context = access.require(room.ref(), credential);
        if (!context.owner() && !context.administrator()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Завершить занятие может преподаватель или администратор.");
        }
        if (room.startedAt() == null) throw conflict("Занятие ещё не началось.");
        expire(byId(id));
        var finished = room(id);
        releaseGuard(finished);
        return view(context, finished);
    }

    synchronized LessonMedia.Grant video(String id, String credential) {
        LessonAccess.requireBearer(credential);
        var room = room(id);
        var context = access.require(room.ref(), credential);
        requireActive(room, context);
        var grant = media.grant(room.mediaName(), context);
        requireActive(room(id), context);
        return grant;
    }

    Board board(String id, String credential, Long knownRevision) {
        var room = active(id, credential);
        if (knownRevision != null && knownRevision == room.revision()) return null;
        return new Board(room.revision(), json.readTree(room.elements()));
    }

    long saveBoard(String id, String credential, HttpServletRequest request) throws IOException {
        active(id, credential);
        final int maxBytes = 2 * 1024 * 1024;
        var bytes = request.getInputStream().readNBytes(maxBytes + 1);
        if (bytes.length > maxBytes) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Доска достигла предельного размера.");
        }
        var body = json.readTree(bytes);
        var revision = body == null ? null : body.get("revision");
        var elements = body == null ? null : body.get("elements");
        if (revision == null || !revision.isIntegralNumber() || !revision.canConvertToLong()
                || elements == null || !elements.isArray() || elements.size() > 5000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Некорректное состояние доски.");
        }
        var seen = new HashSet<String>();
        for (var element : elements) {
            String elementId = element.path("id").asString("");
            String type = element.path("type").asString("");
            String link = element.path("link").asString("");
            if (!elementId.matches("[A-Za-z0-9_-]{1,128}") || !seen.add(elementId)
                    || !SHAPES.contains(type) || !element.path("version").isIntegralNumber()
                    || !element.path("versionNonce").isIntegralNumber() || !element.path("isDeleted").isBoolean()
                    || (STROKES.contains(type) && !element.path("points").isArray())
                    || ("text".equals(type) && !element.path("text").isString())
                    || (!link.isEmpty() && !link.matches("(?i)https?://[^\\s]+"))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Объект не поддерживается на общей доске.");
            }
        }
        active(id, credential);
        var criteria = Criteria.where("_id").is(id).and("active").is(true).and("deadline").gt(Instant.now())
                .and("revision").is(revision.asLong());
        var result = store.updateFirst(Query.query(criteria),
                new Update().set("elements", elements.toString()).inc("revision", 1), Room.class);
        if (result.getModifiedCount() == 0) throw conflict("Доска изменилась. Загружаем свежую версию.");
        return revision.asLong() + 1;
    }

    @Scheduled(fixedDelay = 15000)
    void cleanup() {
        expire(Query.query(Criteria.where("deadline").lte(Instant.now())));
        var releases = Query.query(Criteria.where("active").is(false).and("guardId").ne(null)).limit(10);
        for (var room : store.find(releases, Room.class)) releaseGuard(room);
        if (!media.configured()) return;
        var pending = Query.query(Criteria.where("closeMedia").is(true)).limit(10);
        for (var room : store.find(pending, Room.class)) closeMedia(room);
    }

    private synchronized void closeMedia(Room room) {
        if (media.close(room.mediaName())) {
            store.updateFirst(byId(room.id()), new Update().set("closeMedia", false), Room.class);
        }
    }

    private void releaseGuard(Room room) {
        if (room.guardId() == null) return;
        try {
            access.release(room.guardId());
            store.updateFirst(Query.query(Criteria.where("_id").is(room.id()).and("active").is(false)
                    .and("guardId").is(room.guardId())), new Update().unset("guardId"), Room.class);
        } catch (ResponseStatusException failure) {
            LOG.warn("Could not release schedule reservation {} for lesson {}. Will retry.", room.guardId(), room.id());
        }
    }

    private void expire(Query rooms) {
        var starting = Query.of(rooms).addCriteria(Criteria.where("active").is(true).and("startedAt").is(null));
        store.updateMulti(starting, new Update().set("active", false), Room.class);
        var started = Query.of(rooms).addCriteria(Criteria.where("active").is(true).and("startedAt").ne(null));
        store.updateMulti(started, new Update().set("active", false).set("closeMedia", media.configured())
                .set("elements", "[]"), Room.class);
    }

    private Room active(String id, String credential) {
        LessonAccess.requireBearer(credential);
        var room = room(id);
        requireActive(room, access.require(room.ref(), credential));
        return room;
    }

    private Room room(String id) {
        var room = store.findById(id, Room.class);
        if (room == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Комната недоступна.");
        return room;
    }

    private void requireActive(Room room, LessonAccess.Context context) {
        if (!isActive(room, context, Instant.now())) throw conflict("Занятие завершено или было перенесено.");
    }

    private boolean isActive(Room room, LessonAccess.Context context, Instant now) {
        // Mongo stores instants at millisecond precision.
        return room.active() && room.startedAt() != null && now.isBefore(room.deadline())
                && room.scheduledStart().toEpochMilli() == context.startsAt().toEpochMilli()
                && room.scheduledEnd().toEpochMilli() == context.endsAt().toEpochMilli();
    }

    private View view(LessonAccess.Context context, Room room) {
        var now = Instant.now();
        boolean scheduled = room == null || room.startedAt() == null;
        boolean active = !scheduled && isActive(room, context, now);
        return new View(scheduled ? null : room.id(), context.courseTitle(), active ? context.meetingUrl() : null,
                context.startsAt(), context.endsAt(), scheduled ? "SCHEDULED" : active ? "ACTIVE" : "COMPLETED",
                scheduled && canStart(context, now), active && (context.owner() || context.administrator()),
                active && media.configured());
    }

    private static boolean canStart(LessonAccess.Context context, Instant now) {
        return context.owner() && !now.isBefore(context.startsAt().minusSeconds(900)) && now.isBefore(context.endsAt());
    }

    private static Query byId(String id) { return Query.query(Criteria.where("_id").is(id)); }

    private static String id(LessonAccess.Ref ref) {
        return UUID.nameUUIDFromBytes((ref.courseId() + "/" + ref.lessonType() + "/" + ref.occurrenceId() + "/"
                + ref.originalDate()).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }
}
