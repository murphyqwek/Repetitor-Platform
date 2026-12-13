package tutor.assignmentservice.assignment;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tutor.assignmentservice.TestJwt;
import tutor.assignmentservice.integration.education.EducationClient;
import tutor.assignmentservice.integration.identity.IdentityClient;
import tutor.assignmentservice.security.Role;
import tutor.assignmentservice.storage.ObjectStorage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@Testcontainers
@org.springframework.test.annotation.DirtiesContext
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HomeworkTest {
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestJwt.properties(registry);
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("assignment.storage.endpoint", () -> "http://localhost:1");
        registry.add("assignment.storage.bucket", () -> "assignment-private");
        registry.add("assignment.storage.access-key", () -> "assignment");
        registry.add("assignment.storage.secret-key", () -> "assignment-test-storage");
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean IdentityClient identity;
    @MockitoBean EducationClient education;
    @MockitoBean ObjectStorage storage;
    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void startsAnExamOnceAndGradesTimedOutAnswersUsingThePublishedScale() throws Exception {
        UUID teacher = TestJwt.USER;
        UUID admin = UUID.randomUUID();
        UUID student = UUID.randomUUID();
        when(identity.user(teacher)).thenReturn(user(teacher, Role.TEACHER));
        when(identity.user(admin)).thenReturn(user(admin, Role.ADMIN));
        when(identity.user(student)).thenReturn(user(student, Role.STUDENT));
        when(identity.batch(List.of(student))).thenReturn(new IdentityClient.Batch(List.of(user(student, Role.STUDENT)), List.of()));
        when(education.resolve(teacher, Set.of(), Set.of(student))).thenReturn(new EducationClient.Snapshot(Instant.now(),
                List.of(), List.of(new EducationClient.Recipient(student, List.of(), true)), List.of(), List.of()));
        var exam = checked(201, "POST", "/exams", admin, Role.ADMIN, Map.of(
                "examTypeId", 1, "year", 2600, "structure", Map.of("durationMinutes", 12,
                        "positions", List.of(Map.of("position", 1, "maxScore", 2, "checkMode", "AUTOMATIC", "topicIds", List.of())))), null);
        String examId = exam.get("id").asString();
        String structure = exam.get("structure").get("id").asString();
        String position = exam.get("structure").get("positions").get(0).get("id").asString();
        var grading = checked(201, "POST", "/exams/" + examId + "/scales", admin, Role.ADMIN, Map.of(
                "name", "Тестовая шкала", "structureVersionId", structure, "values", List.of(
                        Map.of("primaryScore", 0, "testScore", 0), Map.of("primaryScore", 1, "testScore", 40),
                        Map.of("primaryScore", 2, "testScore", 80))), null);
        String scale = grading.get("currentVersionId").asString();
        assertThat(checked(200, "GET", "/exams/" + examId + "/structures/" + structure + "/scales",
                teacher, Role.TEACHER, null, null).get(0).get("id").asString()).isEqualTo(scale);
        var task = checked(201, "POST", "/tasks", teacher, Role.TEACHER, Map.of(
                "subjectId", 1, "statement", "Условие пробника", "answerType", "NUMBER",
                "correctAnswer", Map.of("acceptedAnswers", List.of("15")), "examPositionIds", List.of(position), "maxScore", 1), null);
        String taskVersion = task.get("versionId").asString();
        var draft = checked(201, "POST", "/assignment-templates", teacher, Role.TEACHER,
                Map.of("title", "Пробный ЕГЭ", "subjectId", 1, "examStructureVersionId", structure, "items", List.of()), null);
        assertThat(draft.get("publishable").asBoolean()).isFalse();
        String templatePath = "/assignment-templates/" + draft.get("id").asString();
        checked(422, "PUT", templatePath, teacher, Role.TEACHER, Map.of("title", "Пробный ЕГЭ", "subjectId", 1,
                "examStructureVersionId", structure, "expectedRevision", 1, "items", List.of(
                Map.of("taskVersionId", taskVersion, "examPositionId", position, "position", 1, "maxScore", 1))), null);
        var filled = checked(200, "PUT", templatePath, teacher, Role.TEACHER, Map.of("title", "Пробный ЕГЭ", "subjectId", 1,
                "examStructureVersionId", structure, "expectedRevision", 1, "items", List.of(
                Map.of("taskVersionId", taskVersion, "examPositionId", position, "position", 1, "maxScore", 2))), null);
        assertThat(filled.get("publishable").asBoolean()).isTrue();
        var publication = new java.util.HashMap<String, Object>(Map.of(
                "title", "Пробный ЕГЭ", "expectedRevision", 2, "mode", "EXAM", "scaleVersionId", scale,
                "courseIds", List.of(), "studentIds", List.of(student), "dueAt", Instant.now().plus(1, ChronoUnit.DAYS).toString()));
        publication.put("scaleVersionId", UUID.randomUUID());
        checked(422, "POST", templatePath + "/publish", teacher, Role.TEACHER, publication, "exam");
        publication.put("scaleVersionId", scale);
        var receipt = checked(201, "POST", templatePath + "/publish", teacher, Role.TEACHER, publication, "exam");
        var published = checked(200, "GET", "/assignments/" + receipt.get("id").asString(), teacher, Role.TEACHER, null, null);
        assertThat(published.get("mode").asString()).isEqualTo("EXAM");
        assertThat(published.get("durationMinutes").asInt()).isEqualTo(12);
        checked(201, "POST", "/grading-scales/" + grading.get("id").asString() + "/versions", admin, Role.ADMIN, Map.of(
                "expectedVersionId", scale, "structureVersionId", structure, "values", List.of(
                        Map.of("primaryScore", 0, "testScore", 0), Map.of("primaryScore", 1, "testScore", 55),
                        Map.of("primaryScore", 2, "testScore", 95))), null);

        var row = checked(200, "GET", "/submissions/my", student, Role.STUDENT, null, null).get("items").get(0);
        String submissionId = row.get("id").asString();
        String path = "/submissions/" + submissionId;
        var before = checked(200, "GET", path, student, Role.STUDENT, null, null);
        assertThat(before.get("taskCount").asInt()).isEqualTo(1);
        assertThat(before.get("items").size()).isZero();
        String item = published.get("items").get(0).get("id").asString();
        checked(404, "GET", path + "/items/" + item + "/images/" + UUID.randomUUID() + "/content", student, Role.STUDENT, null, null);
        checked(409, "POST", path + "/submit", student, Role.STUDENT, null, null);
        var started = checked(200, "POST", path + "/start", student, Role.STUDENT, null, null);
        assertThat(started.get("items").get(0).get("statement").asString()).isEqualTo("Условие пробника");
        var startedAt = Instant.parse(started.get("startedAt").asString());
        assertThat(Instant.parse(started.get("effectiveDeadlineAt").asString())).isEqualTo(startedAt.plus(12, ChronoUnit.MINUTES));
        assertThat(checked(200, "POST", path + "/start", student, Role.STUDENT, null, null).get("effectiveDeadlineAt"))
                .isEqualTo(started.get("effectiveDeadlineAt"));
        checked(200, "PUT", path + "/items/" + item + "/answer", student, Role.STUDENT,
                Map.of("expectedRevision", 0, "body", Map.of("value", "15")), null);

        // Move only the personal deadline to exercise expiration without waiting for the exam duration.
        jdbc.update("update submission set effective_deadline_at=started_at where id=?", UUID.fromString(submissionId));
        checked(409, "PUT", path + "/items/" + item + "/answer", student, Role.STUDENT,
                Map.of("expectedRevision", 1, "body", Map.of("value", "100")), null);
        var result = checked(200, "POST", path + "/submit", student, Role.STUDENT, null, null);
        assertThat(result.get("status").asString()).isEqualTo("REVIEWED");
        assertThat(result.get("finalScore").asInt()).isEqualTo(2);
        assertThat(result.get("testScore").asInt()).isEqualTo(80);
        assertThat(jdbc.queryForObject("""
                select (payload->'payload'->>'testScore')::integer from assignment_outbox_event
                where aggregate_id=? and payload->>'eventType'='SubmissionReviewed'
                """, Integer.class, UUID.fromString(submissionId))).isEqualTo(80);
    }

    private HttpRequest.Builder request(String path, UUID actor, Role role) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .header("Authorization", "Bearer " + TestJwt.token(List.of(role.name()), claims -> claims.subject(actor.toString()), false));
    }

    private JsonNode checked(int status, String method, String path, UUID actor, Role role, Object body, String key) throws Exception {
        var request = request(path, actor, role).method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (body != null) request.header("Content-Type", "application/json");
        if (key != null) request.header("Idempotency-Key", key);
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s: %s", method, path, response.body()).isEqualTo(status);
        return response.body().isEmpty() ? null : json.readTree(response.body());
    }

    private static IdentityClient.User user(UUID id, Role role) {
        return new IdentityClient.User(id, "Тест", null, null, Set.of(role), false, true);
    }
}
