package tutor.educationservice;

import io.minio.BucketExistsArgs;
import io.minio.MinioClient;
import io.minio.RemoveObjectArgs;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tutor.educationservice.IdentityHttpStub.Person;
import tutor.educationservice.cleanup.*;
import tutor.educationservice.integration.storage.ObjectStorage;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CourseHttpTest {
    private static final UUID TEACHER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID STUDENT = UUID.randomUUID();
    private static final UUID MULTI = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-20T10:00:00.123456789Z");
    private static final IdentityHttpStub IDENTITY = new IdentityHttpStub();
    private static final Map<UUID, Person> PEOPLE = IDENTITY.people;
    private static final AtomicInteger LOOKUPS = IDENTITY.lookups;
    private static final AtomicInteger LOOKUP_STATUS = IDENTITY.lookupStatus;
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestJwt.properties(registry);
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("education.storage.endpoint", () -> "http://localhost:1");
        registry.add("education.storage.bucket", () -> "course-test");
        registry.add("education.storage.access-key", () -> "course-test-access");
        registry.add("education.storage.secret-key", () -> "course-test-secret");
        registry.add("education.identity.base-url", IDENTITY::baseUrl);
    }

    @MockitoBean MinioClient minio;
    @MockitoBean Clock clock;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired ObjectMapper mapper;
    @Autowired CleanupJobs cleanupJobs;
    @Autowired List<CleanupHandler> cleanupHandlers;
    @Autowired ObjectStorage storage;
    @LocalServerPort int port;

    @BeforeEach
    void reset() throws Exception {
        jdbc.update("delete from cleanup_job");
        jdbc.update("delete from pending_upload");
        jdbc.update("delete from material_reference");
        jdbc.update("delete from material_file");
        jdbc.update("delete from outbox_event");
        jdbc.update("delete from lesson_exception");
        jdbc.update("delete from lesson_series");
        jdbc.update("delete from single_lesson");
        jdbc.update("delete from course_student");
        jdbc.update("delete from course");
        jdbc.update("delete from family_chat");
        PEOPLE.clear();
        PEOPLE.put(TEACHER, new Person(TEACHER, List.of("TEACHER"), false));
        PEOPLE.put(OTHER, new Person(OTHER, List.of("TEACHER"), false));
        PEOPLE.put(ADMIN, new Person(ADMIN, List.of("ADMIN"), false));
        PEOPLE.put(STUDENT, new Person(STUDENT, List.of("STUDENT"), false));
        PEOPLE.put(MULTI, new Person(MULTI, List.of("TEACHER", "STUDENT"), false));
        LOOKUPS.set(0);
        LOOKUP_STATUS.set(200);
        IDENTITY.beforeLookup = () -> {};
        IDENTITY.firstName = "Иван";
        when(clock.instant()).thenReturn(NOW);
        when(minio.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);
    }

    @Test
    void familyChatIsPrivateAndRequiresTheLinkedParent() throws Exception {
        UUID parent = UUID.randomUUID(), stranger = UUID.randomUUID();
        PEOPLE.put(parent, new Person(parent, List.of("PARENT"), false));
        PEOPLE.put(stranger, new Person(stranger, List.of("PARENT"), false));
        PEOPLE.put(STUDENT, new Person(STUDENT, List.of("STUDENT"), false, parent));
        var root = "/api/v1/family-chats";
        var body = Map.of("studentId", STUDENT, "parentId", parent);
        assertThat(request("POST", root, TEACHER, Map.of("studentId", STUDENT)).statusCode()).isEqualTo(422);
        assertThat(request("POST", root, TEACHER, Map.of("studentId", STUDENT, "parentId", stranger)).statusCode()).isEqualTo(422);
        for (var actor : List.of(ADMIN, parent, STUDENT)) {
            assertThat(request("POST", root, actor, body).statusCode()).isEqualTo(403);
        }
        var chat = request("POST", root, TEACHER, body);
        assertThat(chat.statusCode()).as(chat.body()).isEqualTo(200);
        var id = json(chat).path("id").asString();
        assertThat(json(request("POST", root, TEACHER, body)).path("id").asString()).isEqualTo(id);
        var messages = root + "/" + id + "/messages";
        for (var actor : List.of(TEACHER, STUDENT, parent)) {
            assertThat(json(get(actor, root)).size()).isEqualTo(1);
            var message = Map.of("clientId", UUID.randomUUID(), "text", "Привет");
            for (int attempt = 0; attempt < 2; attempt++) {
                assertThat(request("POST", messages, actor, message).statusCode()).isEqualTo(204);
            }
        }
        assertThat(json(get(parent, messages)).size()).isEqualTo(3);
        for (var actor : List.of(stranger, OTHER)) {
            assertThat(json(get(actor, root)).size()).isZero();
            assertThat(get(actor, messages).statusCode()).isEqualTo(404);
            assertThat(request("POST", messages, actor, Map.of("clientId", UUID.randomUUID(), "text", "x")).statusCode()).isEqualTo(404);
        }
        assertThat(get(ADMIN, messages).statusCode()).isEqualTo(403);
    }

    @AfterAll
    static void closeIdentity() {
        IDENTITY.close();
    }

    private HttpResponse<String> uploadChatFile(String path, UUID actor, String filename, String type, String content) throws Exception {
        return uploadChatFile(path, actor, filename, type, content, "NORMAL");
    }

    private HttpResponse<String> uploadChatFile(String path, UUID actor, String filename, String type, String content, String mode) throws Exception {
        String token = TestJwt.token(PEOPLE.get(actor).roles(), claims -> claims.subject(actor.toString()), false);
        String body = "--test-boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + type + "\r\n\r\n" + content + "\r\n--test-boundary--\r\n";
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path + "/chat/attachments?mode=" + mode)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token).header("Content-Type", "multipart/form-data; boundary=test-boundary")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void chatWebSocketAcknowledgesCommittedSendsAndRevokesRemovedStudent() throws Exception {
        String course = json(create(TEACHER, Map.of("title", "Live chat"))).path("id").asString();
        String path = "/api/v1/courses/" + course;
        assertThat(request("POST", path + "/students", TEACHER, Map.of("studentId", STUDENT)).statusCode()).isEqualTo(201);
        try (var author = stomp(TEACHER); var member = stomp(STUDENT)) {
            author.subscribe("response", "/user/queue/chat.responses");
            member.subscribe("course", "/topic/courses/" + course + "/chat");
            UUID clientId = UUID.randomUUID();
            String command = mapper.writeValueAsString(Map.of("clientMessageId", clientId, "text", "Hello", "attachmentIds", List.of()));
            // Wait for the student subscription to be processed by sending a command on that connection.
            member.subscribe("response", "/user/queue/chat.responses");
            member.send(course, "{}");
            assertThat(member.event().path("code").asString()).isEqualTo("INVALID_MESSAGE");
            author.send(course, command);
            var ack = author.event();
            assertThat(ack.path("type").asString()).isEqualTo("MESSAGE_ACCEPTED");
            String id = ack.path("messageId").asString();
            assertThat(jdbc.queryForObject("select body from chat_message where id = ?", String.class, UUID.fromString(id))).isEqualTo("Hello");
            var created = member.event();
            assertThat(created.path("type").asString()).isEqualTo("MESSAGE_CREATED");
            assertThat(created.path("message").path("id").asString()).isEqualTo(id);
            assertThat(created.path("message").path("announcement").asBoolean()).isFalse();
            author.send(course, command);
            assertThat(author.event()).isEqualTo(ack);
            author.send(course, command.replace("Hello", "Changed"));
            assertThat(author.event().path("code").asString()).isEqualTo("CLIENT_MESSAGE_ID_CONFLICT");
            assertThat(jdbc.queryForObject("select count(*) from chat_message", Integer.class)).isEqualTo(1);
            assertThat(request("DELETE", path + "/students/" + STUDENT, TEACHER, null).statusCode()).isEqualTo(204);
            assertThat(member.closeStatus()).isEqualTo(1008);
        }
    }

    private TestStompClient stomp(UUID user) throws Exception {
        String token = TestJwt.token(PEOPLE.get(user).roles(), claims -> claims.subject(user.toString()), false);
        return new TestStompClient(port, token, mapper);
    }

    @Test
    void blockedStudentCannotReceiveOnAnExistingChatSession() throws Exception {
        String course = json(create(TEACHER, Map.of("title", "Blocked subscriber"))).path("id").asString();
        String path = "/api/v1/courses/" + course;
        assertThat(request("POST", path + "/students", TEACHER, Map.of("studentId", STUDENT)).statusCode()).isEqualTo(201);
        try (var author = stomp(TEACHER); var member = stomp(STUDENT)) {
            author.subscribe("response", "/user/queue/chat.responses");
            member.subscribe("course", "/topic/courses/" + course + "/chat");
            member.subscribe("response", "/user/queue/chat.responses");
            member.send(course, "{}");
            assertThat(member.event().path("code").asString()).isEqualTo("INVALID_MESSAGE");
            PEOPLE.put(STUDENT, new Person(STUDENT, List.of("STUDENT"), true));
            author.send(course, mapper.writeValueAsString(Map.of("clientMessageId", UUID.randomUUID(), "text", "Private")));
            assertThat(author.event().path("type").asString()).isEqualTo("MESSAGE_ACCEPTED");
            assertThat(member.closeStatus()).isEqualTo(1008);
        }
    }

    @Test
    void courseDeletionRetriesStorageFailureAndKeepsTheLibrary() throws Exception {
        UUID course = UUID.fromString(json(create(TEACHER, Map.of("title", "Delete"))).path("id").asString());
        String path = "/api/v1/courses/" + course;
        assertThat(request("POST", path + "/students", TEACHER, Map.of("studentId", STUDENT)).statusCode()).isEqualTo(201);
        assertThat(uploadChatFile(path, STUDENT, "note.txt", "text/plain", "hello").statusCode()).isEqualTo(201);
        var starts = OffsetDateTime.ofInstant(NOW.plusSeconds(3600), ZoneOffset.UTC);
        jdbc.update("insert into single_lesson values (?, ?, ?, ?, ?)", UUID.randomUUID(), course, starts, starts.plusMinutes(45), starts);
        UUID file = UUID.randomUUID();
        jdbc.update("""
                insert into material_file(id, teacher_id, name, object_key, mime_type, size_bytes)
                values (?, ?, 'Library', ?, 'text/plain', 1)
                """, file, TEACHER, "materials/" + file);
        jdbc.update("insert into file_course_access values (?, ?, true)", file, course);
        jdbc.update("insert into material_reference(id, file_id, consumer_service, consumer_entity_id) values (?, ?, 'ASSIGNMENT', ?)",
                UUID.randomUUID(), file, UUID.randomUUID());
        assertThat(request("DELETE", path, OTHER, null).statusCode()).isEqualTo(404);
        var deleted = request("DELETE", path, TEACHER, null);
        assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(202);
        assertThat(get(STUDENT, path + "/chat/messages").statusCode()).isEqualTo(404);
        assertThat(request("DELETE", path, TEACHER, null).body()).isEqualTo(deleted.body());
        assertThat(uploadChatFile(path, STUDENT, "note.txt", "text/plain", "hello").statusCode()).isEqualTo(404);

        UUID job = UUID.fromString(json(deleted).path("cleanupJobId").asString());
        var worker = new CleanupWorker(cleanupJobs, storage, cleanupHandlers,
                new CleanupProperties(Duration.ofMinutes(1), 10, 3, Duration.ofSeconds(1), Duration.ofMinutes(1)), new SimpleMeterRegistry());
        doThrow(new java.io.IOException("Storage unavailable")).when(minio).removeObject(any(RemoveObjectArgs.class));
        worker.poll();
        assertThat(jdbc.queryForObject("select deletion_state from course where id = ?", String.class, course)).isEqualTo("DELETING");
        assertThat(jdbc.queryForObject("select count(*) from chat_attachment where course_id = ?", Integer.class, course)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from cleanup_job where id = ?", String.class, job)).isEqualTo("PENDING");
        jdbc.update("update cleanup_job set next_attempt_at = clock_timestamp() where id = ?", job);
        doNothing().when(minio).removeObject(any(RemoveObjectArgs.class));
        worker.poll();
        assertThat(jdbc.queryForObject("select status from cleanup_job where id = ?", String.class, job)).isEqualTo("COMPLETED");
        for (String table : List.of("chat_attachment", "course_student", "single_lesson", "file_course_access")) {
            assertThat(jdbc.queryForObject("select count(*) from " + table + " where course_id = ?", Integer.class, course)).isZero();
        }
        assertThat(request("DELETE", path, TEACHER, null).statusCode()).isEqualTo(404);
        assertThat(jdbc.queryForObject("select count(*) from material_file where id = ?", Integer.class, file)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from material_reference where file_id = ?", Integer.class, file)).isEqualTo(1);
    }

    @Test
    void renameWaitingForDeleteTransitionCannotCommitAfterDeleting() throws Exception {
        UUID id = seed(TEACHER, "Исходное", "ACTIVE");
        var pool = Executors.newSingleThreadExecutor();
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement("update course set deletion_state = 'DELETING' where id = ?")) {
                statement.setObject(1, id);
                statement.executeUpdate();
            }
            var response = pool.submit(() -> request("PATCH", "/api/v1/courses/" + id, TEACHER, Map.of("title", "Не записывать")));
            await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.queryForObject("""
                    select count(*) from pg_stat_activity
                    where datname = current_database() and wait_event_type = 'Lock' and query ilike '%course%'
                    """, Integer.class) > 0);
            connection.commit();
            assertProblem(response.get(5, TimeUnit.SECONDS), 404, "NOT_FOUND");
            assertThat(jdbc.queryForObject("select title from course where id = ?", String.class, id)).isEqualTo("Исходное");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void membershipNeverGrantsManagementEvenWithTeacherRole() throws Exception {
        UUID course = seed(TEACHER, "Курс", "ACTIVE");
        assertThat(enroll(course, STUDENT, TEACHER).statusCode()).isEqualTo(201);
        assertThat(enroll(course, MULTI, TEACHER).statusCode()).isEqualTo(201);
        assertThat(get(MULTI, "/api/v1/courses/" + course).statusCode()).isEqualTo(200);
        assertProblem(request("PATCH", "/api/v1/courses/" + course, MULTI, Map.of("title", "Нельзя")), 404, "NOT_FOUND");
        for (UUID actor : List.of(STUDENT, MULTI, OTHER, ADMIN)) {
            int status = actor.equals(STUDENT) ? 403 : 404;
            String code = status == 403 ? "ACCESS_DENIED" : "NOT_FOUND";
            if (actor.equals(STUDENT)) assertProblem(get(actor, studentsPath(course)), status, code);
            else assertThat(get(actor, studentsPath(course)).statusCode()).isEqualTo(200);
            assertProblem(enroll(course, UUID.randomUUID(), actor), status, code);
            assertProblem(request("DELETE", studentsPath(course) + "/" + STUDENT, actor, null), status, code);
            assertProblem(request("PATCH", studentsPath(course) + "/" + STUDENT + "/chat-permissions", actor,
                    Map.of("canSendMessages", false)), status, code);
        }
        assertThat(get(ADMIN, studentsPath(course)).statusCode()).isEqualTo(200);
        assertThat(memberCount()).isEqualTo(2);
    }

    @Test
    void duplicateAndConcurrentEnrollmentProduceExactlyOneRow() throws Exception {
        UUID course = seed(TEACHER, "Курс", "ACTIVE");
        var pool = Executors.newFixedThreadPool(2);
        var entered = new CountDownLatch(2);
        IDENTITY.beforeLookup = () -> {
            entered.countDown();
            try { assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue(); }
            catch (InterruptedException exception) { throw new IllegalStateException(exception); }
        };
        try {
            var one = pool.submit(() -> enroll(course, STUDENT, TEACHER));
            var two = pool.submit(() -> enroll(course, STUDENT, TEACHER));
            assertThat(List.of(one.get(10, TimeUnit.SECONDS).statusCode(), two.get(10, TimeUnit.SECONDS).statusCode()))
                    .containsExactlyInAnyOrder(201, 409);
            assertThat(memberCount()).isEqualTo(1);
            IDENTITY.beforeLookup = () -> {};
            assertProblem(enroll(course, STUDENT, TEACHER), 409, "ALREADY_ENROLLED");
        } finally {
            pool.shutdownNow();
        }
    }

    private String studentsPath(UUID course) { return "/api/v1/courses/" + course + "/students"; }

    private HttpResponse<String> enroll(UUID course, UUID student, UUID actor) throws Exception {
        return request("POST", studentsPath(course), actor, Map.of("studentId", student));
    }

    private int memberCount() { return jdbc.queryForObject("select count(*) from course_student", Integer.class); }

    private UUID seed(UUID teacher, String title, String state) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into course (id,teacher_id,title,deletion_state,created_at) values (?,?,?,?,?)",
                id, teacher, title, state, OffsetDateTime.ofInstant(NOW.truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC));
        return id;
    }

    private HttpResponse<String> create(UUID actor, Map<String, ?> body) throws Exception {
        return request("POST", "/api/v1/courses", actor, body);
    }

    private HttpResponse<String> get(UUID actor, String path) throws Exception { return request("GET", path, actor, null); }

    private HttpResponse<String> request(String method, String path, UUID actor, Map<String, ?> body) throws Exception {
        var person = PEOPLE.get(actor);
        String token = TestJwt.token(person.roles(), claims -> claims.subject(actor.toString()), false);
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json");
        return HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode json(HttpResponse<String> response) { return mapper.readTree(response.body()); }

    private List<UUID> ids(JsonNode page) {
        var ids = new ArrayList<UUID>();
        for (var item : page.path("items")) ids.add(UUID.fromString(item.path("id").asString()));
        return ids;
    }

    private void assertProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
        assertThat(json(response).path("code").asString()).isEqualTo(code);
        assertThat(response.body()).doesNotContain("private-title", "private-upstream-diagnostic", "\"teacherId\":", "\"meetingUrl\":", "stackTrace");
    }
}
