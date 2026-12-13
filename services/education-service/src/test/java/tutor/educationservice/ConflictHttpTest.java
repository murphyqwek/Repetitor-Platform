package tutor.educationservice;

import io.minio.BucketExistsArgs;
import io.minio.MinioClient;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.*;
import tutor.educationservice.IdentityHttpStub.Person;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConflictHttpTest {
    private static final UUID TEACHER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final UUID STUDENT = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID MULTI = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-21T10:00:00.123456Z");
    private static final IdentityHttpStub IDENTITY = new IdentityHttpStub();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestJwt.properties(registry);
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("education.storage.endpoint", () -> "http://localhost:1");
        registry.add("education.storage.bucket", () -> "schedule-test");
        registry.add("education.storage.access-key", () -> "schedule-test-access");
        registry.add("education.storage.secret-key", () -> "schedule-test-secret");
        registry.add("education.identity.base-url", IDENTITY::baseUrl);
    }

    @MockitoBean MinioClient minio;
    @MockitoBean Clock clock;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired ObjectMapper mapper;
    @LocalServerPort int port;

    @BeforeEach
    void reset() throws Exception {
        jdbc.update("delete from outbox_event");
        jdbc.update("delete from lesson_exception");
        jdbc.update("delete from lesson_series");
        jdbc.update("delete from single_lesson");
        jdbc.update("delete from course_student");
        jdbc.update("delete from course");
        IDENTITY.people.clear();
        IDENTITY.people.put(TEACHER, new Person(TEACHER, List.of("TEACHER"), false));
        IDENTITY.people.put(OTHER, new Person(OTHER, List.of("TEACHER"), false));
        IDENTITY.people.put(STUDENT, new Person(STUDENT, List.of("STUDENT"), false));
        IDENTITY.people.put(ADMIN, new Person(ADMIN, List.of("ADMIN"), false));
        IDENTITY.people.put(MULTI, new Person(MULTI, List.of("TEACHER", "STUDENT"), false));
        when(clock.instant()).thenReturn(NOW);
        when(minio.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);
    }

    @AfterAll
    static void closeIdentity() { IDENTITY.close(); }

    @Test
    void teacherConflictIsPrivateAndRequiresConfirmationWithoutWritingLessonOrOutbox() throws Exception {
        UUID target = course(TEACHER);
        UUID other = course(TEACHER);
        jdbc.update("update course set title='private-other-title' where id=?", other);
        UUID privateLesson = seed(other, "2026-12-01T14:00:00Z", "2026-12-01T15:00:00Z");
        var body = interval("2026-12-01T14:30:00Z", "2026-12-01T15:30:00Z");
        var response = request("POST", lessons(target), TEACHER, body);
        conflict(response, "TEACHER", TEACHER);
        assertThat(response.body()).doesNotContain(other.toString(), privateLesson.toString(), "private-other-title");
        assertThat(json(response).path("conflicts").get(0).path("startsAt").asString()).isEqualTo("2026-12-01T14:30:00Z");
        assertThat(json(response).path("conflicts").get(0).path("endsAt").asString()).isEqualTo("2026-12-01T15:00:00Z");
        assertThat(lessonCount()).isEqualTo(1);
        assertThat(outboxCount()).isZero();
        var confirmed = new HashMap<>(body);
        confirmed.put("confirmConflicts", true);
        seed(other, "2026-12-01T15:00:00Z", "2026-12-01T16:00:00Z");
        assertThat(request("POST", lessons(target), TEACHER, confirmed).statusCode()).isEqualTo(201);
        assertThat(lessonCount()).isEqualTo(3);
        assertThat(outboxCount()).isZero();
    }

    @Test
    void enrollmentChecksFarFutureWeeklyPatternsBeyondThirtyDays() throws Exception {
        UUID target = course(TEACHER);
        UUID other = course(OTHER);
        member(other, STUDENT);
        seedSeries(target, "2099-01-01", "{2}");
        seedSeries(other, "2098-01-01", "{2}");
        var response = request("POST", students(target), TEACHER, Map.of("studentId", STUDENT));
        conflict(response, "STUDENT", STUDENT);
        assertThat(response.body()).contains("2099-");
        assertThat(jdbc.queryForObject("select count(*) from course_student where course_id=?", Integer.class, target)).isZero();
        assertThat(outboxCount()).isZero();
        assertThat(request("POST", students(target), TEACHER, Map.of("studentId", STUDENT, "confirmConflicts", true)).statusCode()).isEqualTo(201);
        assertThat(jdbc.queryForObject("select count(*) from course_student", Integer.class)).isEqualTo(2);
    }

    @Test
    void failedOutboxInsertRollsBackLessonUpdate() throws Exception {
        UUID target = course(TEACHER);
        UUID id = seed(target, "2026-12-01T14:00:00Z", "2026-12-01T15:00:00Z");
        jdbc.execute("create function stage7_reject_event() returns trigger language plpgsql as $$ begin raise exception 'test rollback'; end $$");
        jdbc.execute("create trigger stage7_reject_event before insert on outbox_event for each row execute function stage7_reject_event()");
        try {
            problem(request("PATCH", lessons(target) + "/" + id, TEACHER, interval("2026-12-02T14:00:00Z", "2026-12-02T15:00:00Z")), 500, "INTERNAL_ERROR");
            assertThat(jdbc.queryForObject("select starts_at from single_lesson where id=?", OffsetDateTime.class, id).toInstant())
                    .isEqualTo(Instant.parse("2026-12-01T14:00:00Z"));
            assertThat(outboxCount()).isZero();
        } finally {
            jdbc.execute("drop trigger stage7_reject_event on outbox_event");
            jdbc.execute("drop function stage7_reject_event()");
        }
    }

    private String series(UUID course) { return "/api/v1/courses/" + course + "/lesson-series"; }
    private String students(UUID course) { return "/api/v1/courses/" + course + "/students"; }
    private UUID seedSeries(UUID course, String start, String days) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into lesson_series(id,course_id,start_date,weekdays,start_time,duration_minutes,created_at) values (?,?,cast(? as date),cast(? as smallint[]),'17:00',90,?)",
                id, course, start, days, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
        return id;
    }
    private int outboxCount() { return jdbc.queryForObject("select count(*) from outbox_event", Integer.class); }
    private void conflict(HttpResponse<String> response, String type, UUID id) {
        problem(response, 409, "SCHEDULE_CONFLICTS");
        var items = json(response).path("conflicts");
        assertThat(items.size()).isPositive();
        for (var item : items) {
            assertThat(item.propertyStream().map(Map.Entry::getKey).toList()).containsExactlyInAnyOrder("subjectType", "subjectId", "startsAt", "endsAt");
            assertThat(item.path("subjectType").asString()).isEqualTo(type);
            assertThat(item.path("subjectId").asString()).isEqualTo(id.toString());
        }
    }

    private UUID course(UUID owner) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into course(id,teacher_id,title,created_at) values (?,?,'Курс',?)", id, owner, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
        return id;
    }

    private void member(UUID course, UUID student) {
        jdbc.update("insert into course_student(course_id,student_id,enrolled_at) values (?,?,?)", course, student, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
    }

    private UUID seed(UUID course, String start, String end) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into single_lesson values (?,?,?,?,?)", id, course, OffsetDateTime.parse(start), OffsetDateTime.parse(end), OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
        return id;
    }

    private String lessons(UUID course) { return "/api/v1/courses/" + course + "/lessons"; }
    private String schedule(UUID course) { return "/api/v1/courses/" + course + "/schedule?month=2026-12"; }
    private int lessonCount() { return jdbc.queryForObject("select count(*) from single_lesson", Integer.class); }
    private Map<String, Object> interval(String start, String end) { return Map.of("startsAt", start, "endsAt", end); }
    private JsonNode json(HttpResponse<String> response) { return mapper.readTree(response.body()); }
    private HttpResponse<String> get(UUID actor, String path) throws Exception { return request("GET", path, actor, null); }

    private HttpResponse<String> request(String method, String path, UUID actor, Map<String, ?> body) throws Exception {
        return request(method, path, actor, body, null);
    }

    private HttpResponse<String> request(String method, String path, UUID actor, Map<String, ?> body, String idempotencyKey) throws Exception {
        String token = TestJwt.token(IDENTITY.people.get(actor).roles(), claims -> claims.subject(actor.toString()), false);
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json");
        if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
        return HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
    }

    private void problem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
        assertThat(json(response).path("code").asString()).isEqualTo(code);
        assertThat(response.body()).doesNotContain("stackTrace", "private-upstream-diagnostic", "\"courseId\":");
        assertThat(json(response).has("startsAt")).isFalse();
    }
}
