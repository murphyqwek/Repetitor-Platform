package tutor.educationservice;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.*;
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
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ScheduleHttpTest {
    private static final String GUARDS = "/internal/v1/lessons/execution-guards";
    private static final byte[] GUARD_KEY = new byte[32];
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
        registry.add("LESSON_EDUCATION_SIGNING_KEY", () -> Base64.getEncoder().encodeToString(GUARD_KEY));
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
        jdbc.update("delete from lesson_execution_guard");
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
    void singleLessonGuardRejectsScheduleChangesUntilReleased() throws Exception {
        UUID course = course(TEACHER);
        UUID lesson = seed(course, "2026-11-21T10:10:00Z", "2026-11-21T11:00:00Z");
        UUID attempt = UUID.randomUUID();
        var reservation = reservation(attempt, Map.of("courseId", course, "lessonType", "SINGLE", "singleLessonId", lesson));
        var path = lessons(course) + "/" + lesson;
        var move = interval("2026-11-21T12:00:00Z", "2026-11-21T13:00:00Z");

        assertThat(request("POST", GUARDS, TEACHER, reservation).statusCode()).isEqualTo(401);
        assertThat(guard("POST", GUARDS, reservation, "lessons:guard:read").statusCode()).isEqualTo(403);
        assertThat(guard("POST", GUARDS, reservation, "lessons:guard:write").statusCode()).isEqualTo(201);
        assertThat(guard("POST", GUARDS, reservation, "lessons:guard:write").statusCode()).isEqualTo(200);
        problem(request("PATCH", path, TEACHER, move), 409, "LESSON_IN_PROGRESS");
        problem(request("POST", path + "/cancel", TEACHER, Map.of()), 409, "LESSON_IN_PROGRESS");
        assertThat(jdbc.queryForObject("select count(*) from outbox_event", Integer.class)).isZero();

        assertThat(guard("DELETE", GUARDS + "/" + attempt, null, "lessons:guard:write").statusCode()).isEqualTo(204);
        assertThat(json(guard("GET", GUARDS + "/" + attempt, null, "lessons:guard:read"))
                .path("guardState").asString()).isEqualTo("RELEASED");
        problem(guard("POST", GUARDS, reservation, "lessons:guard:write"), 409, "GUARD_RELEASED");
        assertThat(request("PATCH", path, TEACHER, move).statusCode()).isEqualTo(200);
        assertThat(request("POST", path + "/cancel", TEACHER, Map.of()).statusCode()).isEqualTo(204);
    }

    @Test
    void reservationAndCancellationSerializeAndReleaseBeforeReserveCannotRelock() throws Exception {
        UUID course = course(TEACHER);
        UUID lesson = seed(course, "2026-11-21T10:10:00Z", "2026-11-21T11:00:00Z");
        UUID released = UUID.randomUUID();
        var ref = Map.of("courseId", course, "lessonType", "SINGLE", "singleLessonId", lesson);
        assertThat(guard("DELETE", GUARDS + "/" + released, null, "lessons:guard:write").statusCode()).isEqualTo(204);
        problem(guard("POST", GUARDS, reservation(released, ref), "lessons:guard:write"), 409, "GUARD_RELEASED");

        var ready = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var reserve = pool.submit(() -> {
                ready.await(5, TimeUnit.SECONDS);
                return guard("POST", GUARDS, reservation(UUID.randomUUID(), ref), "lessons:guard:write").statusCode();
            });
            var cancel = pool.submit(() -> {
                ready.await(5, TimeUnit.SECONDS);
                return request("POST", lessons(course) + "/" + lesson + "/cancel", TEACHER, Map.of()).statusCode();
            });
            assertThat(List.of(reserve.get(15, TimeUnit.SECONDS), cancel.get(15, TimeUnit.SECONDS)))
                    .isIn(List.of(201, 409), List.of(404, 204));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void currentStudentCanReadButCannotManageEvenWithTeacherRole() throws Exception {
        UUID course = course(TEACHER);
        UUID lesson = seed(course, "2026-12-01T14:00:00Z", "2026-12-01T15:00:00Z");
        member(course, STUDENT);
        member(course, MULTI);
        for (UUID actor : List.of(STUDENT, MULTI, OTHER)) {
            assertThat(ids(json(get(actor, schedule(course))))).containsExactly(lesson);
            int status = actor.equals(STUDENT) ? 403 : 404;
            String code = status == 403 ? "ACCESS_DENIED" : "NOT_FOUND";
            var body = interval("2026-12-01T14:00:00Z", "2026-12-01T15:00:00Z");
            problem(request("POST", lessons(course), actor, body), status, code);
            problem(request("PATCH", lessons(course) + "/" + lesson, actor, body), status, code);
            problem(request("POST", lessons(course) + "/" + lesson + "/cancel", actor, Map.of()), status, code);
        }
        jdbc.update("delete from course_student where course_id=? and student_id=?", course, STUDENT);
        problem(get(STUDENT, schedule(course)), 404, "NOT_FOUND");
        assertThat(ids(json(get(STUDENT, "/api/v1/me/schedule?month=2026-12")))).isEmpty();
        IDENTITY.people.put(MULTI, new Person(MULTI, List.of("TEACHER", "STUDENT"), true));
        problem(get(MULTI, schedule(course)), 403, "ACCOUNT_UNAVAILABLE");
    }

    @Test
    void calendarUsesMoscowHalfOpenMonthAndIncludesCrossingLessonsInStartOrder() throws Exception {
        UUID course = course(TEACHER);
        UUID late = seed(course, "2026-12-31T20:58:00Z", "2026-12-31T21:03:00Z");
        seed(course, "2026-12-31T21:00:00Z", "2026-12-31T21:05:00Z");
        UUID middle = seed(course, "2026-12-10T14:00:00Z", "2026-12-10T15:00:00Z");
        UUID crossing = seed(course, "2026-11-30T20:58:00Z", "2026-11-30T21:03:00Z");
        UUID boundary = seed(course, "2026-11-30T21:00:00Z", "2026-11-30T21:05:00Z");
        seed(course, "2026-11-30T20:55:00Z", "2026-11-30T21:00:00Z");
        var response = get(TEACHER, schedule(course));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var page = json(response);
        assertThat(page.path("month").asString()).isEqualTo("2026-12");
        assertThat(page.path("timeZone").asString()).isEqualTo("Europe/Moscow");
        assertThat(page.propertyStream().map(Map.Entry::getKey).toList()).containsExactlyInAnyOrder("month", "timeZone", "lessons");
        assertThat(ids(page)).containsExactly(crossing, boundary, middle, late);
        assertThat(page.path("lessons").get(0).path("startsAt").asString()).isEqualTo("2026-11-30T20:58:00Z");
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
    private Map<String, Object> interval(String start, String end) { return Map.of("startsAt", start, "endsAt", end, "confirmConflicts", true); }
    private JsonNode json(HttpResponse<String> response) { return mapper.readTree(response.body()); }
    private HttpResponse<String> get(UUID actor, String path) throws Exception { return request("GET", path, actor, null); }

    private HttpResponse<String> request(String method, String path, UUID actor, Map<String, ?> body) throws Exception {
        return request(method, path, actor, body, null);
    }

    private HttpResponse<String> request(String method, String path, UUID actor, Map<String, ?> body, String idempotencyKey) throws Exception {
        String token = TestJwt.token(IDENTITY.people.get(actor).roles(), claims -> claims.subject(actor.toString()), false);
        return send(method, path, body, token, idempotencyKey);
    }

    private static Map<String, Object> reservation(UUID attempt, Map<String, ?> ref) {
        return Map.of("attemptId", attempt, "lessonRef", ref, "teacherId", TEACHER);
    }

    private HttpResponse<String> guard(String method, String path, Map<String, ?> body, String scope) throws Exception {
        var now = Instant.now();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder()
                .issuer("rp-online-lesson").subject("online-lesson-service").audience("education-service")
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(60)))
                .claim("tokenType", "SERVICE").claim("scope", scope).build());
        jwt.sign(new MACSigner(GUARD_KEY));
        return send(method, path, body, jwt.serialize(), null);
    }

    private HttpResponse<String> send(String method, String path, Map<String, ?> body, String token, String idempotencyKey) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json");
        if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
        return HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
    }

    private List<UUID> ids(JsonNode page) {
        var result = new ArrayList<UUID>();
        for (var lesson : page.path("lessons")) result.add(UUID.fromString(lesson.path("singleLessonId").asString()));
        return result;
    }

    private void problem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
        assertThat(json(response).path("code").asString()).isEqualTo(code);
        assertThat(response.body()).doesNotContain("stackTrace", "private-upstream-diagnostic", "\"startsAt\":", "\"courseId\":");
    }
}
