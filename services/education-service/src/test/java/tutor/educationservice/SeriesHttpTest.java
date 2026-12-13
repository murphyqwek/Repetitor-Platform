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
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SeriesHttpTest {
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
    void stopIsInclusiveAndOldMovedOccurrenceSurvivesInLaterMonth() throws Exception {
        UUID course = course(TEACHER);
        UUID id = createSeries(course, "2026-12-01", List.of(2));
        assertThat(request("POST", occurrence(course, id, "2026-12-08") + "/reschedule", TEACHER,
                interval("2027-01-02T14:00:00Z", "2027-01-02T15:00:00Z")).statusCode()).isEqualTo(200);
        String stop = series(course) + "/" + id + "/stop";
        for (int i = 0; i < 2; i++) assertThat(request("POST", stop, TEACHER, Map.of("stopFromDate", "2026-12-15")).statusCode()).isEqualTo(200);
        assertThat(originalDates(items(course, TEACHER, "2026-12"))).containsExactly("2026-12-01");
        assertThat(originalDates(items(course, TEACHER, "2027-01"))).containsExactly("2026-12-08");
        problem(request("POST", occurrence(course, id, "2026-12-15") + "/cancel", TEACHER, Map.of()), 409, "SERIES_STOPPED");
        problem(request("POST", occurrence(course, id, "2026-12-22") + "/reschedule", TEACHER,
                interval("2026-12-23T14:00:00Z", "2026-12-23T15:00:00Z")), 409, "SERIES_STOPPED");
        problem(request("POST", stop, TEACHER, Map.of("stopFromDate", "2026-12-30")), 409, "SERIES_ALREADY_STOPPED");
        UUID early = createSeries(course, "2027-02-01", List.of(1));
        assertThat(request("POST", series(course) + "/" + early + "/stop", TEACHER, Map.of("stopFromDate", "2027-01-01")).statusCode()).isEqualTo(200);
        assertThat(items(course, TEACHER, "2027-02")).isEmpty();
    }

    @Test
    void onlyOwnerCanChangeRulesWhileStaffCanRead() throws Exception {
        UUID course = course(TEACHER);
        UUID id = createSeries(course, "2026-12-01", List.of(2));
        member(course, STUDENT);
        member(course, MULTI);
        for (UUID actor : List.of(STUDENT, MULTI, OTHER, ADMIN)) {
            int status = actor.equals(STUDENT) ? 403 : 404;
            String code = status == 403 ? "ACCESS_DENIED" : "NOT_FOUND";
            if (actor.equals(STUDENT)) problem(get(actor, series(course)), status, code);
            else assertThat(get(actor, series(course)).statusCode()).isEqualTo(200);
            problem(request("POST", series(course), actor, rule("2026-12-01", List.of(2), 90)), status, code);
            problem(request("POST", series(course) + "/" + id + "/stop", actor, Map.of("stopFromDate", "2026-12-20")), status, code);
            problem(request("POST", occurrence(course, id, "2026-12-15") + "/cancel", actor, Map.of()), status, code);
            problem(request("POST", occurrence(course, id, "2026-12-15") + "/reschedule", actor,
                    interval("2026-12-25T14:00:00Z", "2026-12-25T15:00:00Z")), status, code);
        }
        assertThat(get(ADMIN, series(course)).statusCode()).isEqualTo(200);
        UUID single = seed(course, "2026-12-01T13:00:00Z", "2026-12-01T14:00:00Z");
        var memberCalendar = items(course, STUDENT, "2026-12");
        assertThat(memberCalendar).hasSize(6);
        assertThat(memberCalendar.get(0).path("singleLessonId").asString()).isEqualTo(single.toString());
        assertThat(json(get(STUDENT, "/api/v1/me/schedule?month=2026-12")).path("lessons").size()).isEqualTo(6);
        assertThat(json(get(ADMIN, "/api/v1/me/schedule?month=2026-12")).path("lessons").size()).isZero();
        jdbc.update("delete from course_student where course_id=? and student_id=?", course, STUDENT);
        problem(get(STUDENT, schedule(course)), 404, "NOT_FOUND");
        assertThat(json(get(STUDENT, "/api/v1/me/schedule?month=2026-12")).path("lessons").size()).isZero();
        UUID own = course(MULTI);
        assertThat(request("POST", series(own), MULTI, rule("2026-12-01", List.of(2), 90)).statusCode()).isEqualTo(201);
        member(own, MULTI);
        assertThat(json(get(MULTI, "/api/v1/me/schedule?month=2026-12")).path("lessons").size()).isEqualTo(11);
        jdbc.update("delete from course_student where course_id=? and student_id=?", course, MULTI);
        assertThat(json(get(MULTI, "/api/v1/me/schedule?month=2026-12")).path("lessons").size()).isEqualTo(5);
        IDENTITY.people.put(MULTI, new Person(MULTI, List.of("TEACHER", "STUDENT"), true));
        problem(get(MULTI, schedule(course)), 403, "ACCOUNT_UNAVAILABLE");
    }

    @Test
    void concurrentMovesUpsertOneExceptionAndCancelRaceNeverRestoresIt() throws Exception {
        UUID course = course(TEACHER);
        UUID id = createSeries(course, "2026-12-01", List.of(2));
        var pool = Executors.newFixedThreadPool(2);
        try {
            String path = occurrence(course, id, "2026-12-15");
            var start = new CountDownLatch(1);
            var one = pool.submit(() -> { start.await(); return request("POST", path + "/reschedule", TEACHER, interval("2026-12-25T14:00:00Z", "2026-12-25T15:00:00Z")); });
            var two = pool.submit(() -> { start.await(); return request("POST", path + "/reschedule", TEACHER, interval("2026-12-26T14:00:00Z", "2026-12-26T15:00:00Z")); });
            start.countDown();
            assertThat(one.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            assertThat(two.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            assertThat(exceptionCount()).isEqualTo(1);
            var again = new CountDownLatch(1);
            var cancel = pool.submit(() -> { again.await(); return request("POST", path + "/cancel", TEACHER, Map.of()); });
            var move = pool.submit(() -> { again.await(); return request("POST", path + "/reschedule", TEACHER, interval("2026-12-27T14:00:00Z", "2026-12-27T15:00:00Z")); });
            again.countDown();
            assertThat(cancel.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(204);
            assertThat(move.get(10, TimeUnit.SECONDS).statusCode()).isIn(200, 409);
            assertThat(exceptionCount()).isEqualTo(1);
            assertThat(jdbc.queryForObject("select kind from lesson_exception", String.class)).isEqualTo("CANCELLED");
        } finally { pool.shutdownNow(); }
    }

    private String series(UUID course) { return "/api/v1/courses/" + course + "/lesson-series"; }
    private String occurrence(UUID course, UUID id, String date) { return series(course) + "/" + id + "/occurrences/" + date; }
    private Map<String, Object> rule(String startDate, List<Integer> days, int minutes) {
        return Map.of("startDate", startDate, "weekdays", days, "startTime", "17:00", "durationMinutes", minutes, "confirmConflicts", true);
    }
    private UUID createSeries(UUID course, String startDate, List<Integer> days) throws Exception {
        var response = request("POST", series(course), TEACHER, rule(startDate, days, 90));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return UUID.fromString(json(response).path("id").asString());
    }
    private int exceptionCount() { return jdbc.queryForObject("select count(*) from lesson_exception", Integer.class); }
    private List<JsonNode> items(UUID course, UUID actor, String month) throws Exception {
        var response = get(actor, "/api/v1/courses/" + course + "/schedule?month=" + month);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var result = new ArrayList<JsonNode>();
        for (var item : json(response).path("lessons")) result.add(item);
        return result;
    }
    private List<String> originalDates(List<JsonNode> items) { return items.stream().map(item -> item.path("originalDate").asString()).toList(); }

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
        assertThat(response.body()).doesNotContain("stackTrace", "private-upstream-diagnostic", "\"startsAt\":", "\"courseId\":");
    }
}
