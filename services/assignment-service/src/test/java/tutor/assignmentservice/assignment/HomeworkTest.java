package tutor.assignmentservice.assignment;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@Testcontainers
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
    void adminPublishesCustomTimedExamWithoutTemplateOrScale() throws Exception {
        UUID admin = UUID.randomUUID(), student = UUID.randomUUID(), course = UUID.randomUUID();
        when(identity.user(admin)).thenReturn(user(admin, Role.ADMIN));
        when(identity.user(student)).thenReturn(user(student, Role.STUDENT));
        when(identity.batch(List.of(student))).thenReturn(new IdentityClient.Batch(List.of(user(student, Role.STUDENT)), List.of()));
        when(education.resolve(admin, Set.of(course), Set.of())).thenReturn(new EducationClient.Snapshot(Instant.now(),
                List.of(new EducationClient.Course(course, "Математика")),
                List.of(new EducationClient.Recipient(student, List.of(course), false)), List.of(), List.of()));
        var task = checked(201, "POST", "/tasks", admin, Role.ADMIN, Map.of(
                "subjectId", 1, "statement", "2 + 2", "answerType", "NUMBER",
                "correctAnswer", Map.of("acceptedAnswers", List.of("4")), "maxScore", 1), null);
        var draft = checked(201, "POST", "/assignment-templates", admin, Role.ADMIN, Map.of(
                "title", "Экзамен", "subjectId", 1, "durationMinutes", 45,
                "items", List.of(Map.of("taskVersionId", task.get("versionId").asString(), "position", 1, "maxScore", 1))), null);
        assertThat(draft.path("durationMinutes").asInt()).isEqualTo(45);
        String path = "/assignment-templates/" + draft.get("id").asString() + "/publish";
        var publication = new java.util.HashMap<String, Object>(Map.of(
                "title", "Экзамен", "expectedRevision", 1, "mode", "EXAM", "courseIds", List.of(course), "studentIds", List.of()));
        publication.put("dueAt", "+202222-12-12T19:40:00Z");
        checked(422, "POST", path, admin, Role.ADMIN, publication, "too-far");
        publication.put("dueAt", Instant.now().plus(3, ChronoUnit.DAYS).toString());
        var receipt = checked(201, "POST", path, admin, Role.ADMIN, publication, "custom-exam");
        assertThat(receipt.path("recipientCount").asInt()).isOne();
        var published = checked(200, "GET", "/assignments/" + receipt.get("id").asString(), admin, Role.ADMIN, null, null);
        assertThat(published.path("mode").asString()).isEqualTo("EXAM");
        assertThat(published.path("durationMinutes").asInt()).isEqualTo(45);
        assertThat(published.path("scaleVersionId").isNull()).isTrue();
    }

    @Test
    void createsPublishesAndRetainsPinnedHomeworkForOnlyItsRecipients() throws Exception {
        UUID teacher = TestJwt.USER;
        UUID student = UUID.randomUUID();
        UUID outsider = UUID.randomUUID();
        UUID course = UUID.randomUUID();
        when(identity.user(teacher)).thenReturn(user(teacher, Role.TEACHER));
        when(identity.user(student)).thenReturn(user(student, Role.STUDENT));
        when(identity.user(outsider)).thenReturn(user(outsider, Role.STUDENT));
        when(identity.batch(List.of(student))).thenReturn(new IdentityClient.Batch(List.of(user(student, Role.STUDENT)), List.of()));
        when(education.resolve(teacher, Set.of(course), Set.of(student))).thenReturn(new EducationClient.Snapshot(Instant.now(),
                List.of(new EducationClient.Course(course, "Математика")),
                List.of(new EducationClient.Recipient(student, List.of(course), true)), List.of(), List.of()));

        var task = checked(201, "POST", "/tasks", teacher, Role.TEACHER, Map.of(
                "subjectId", 1, "statement", "Старая версия", "answerType", "NUMBER",
                "correctAnswer", Map.of("acceptedAnswers", List.of("42")), "maxScore", 1), null);
        String taskPath = "/tasks/" + task.get("id").asString();
        var item = Map.of("taskVersionId", task.get("versionId").asString(), "position", 1, "maxScore", 3);
        var baseDraft = Map.of("title", "Уравнения", "subjectId", 1, "items", List.of(item));
        var created = checked(201, "POST", "/assignment-templates", teacher, Role.TEACHER, baseDraft, null);
        String template = created.get("id").asString();
        String draftPath = "/assignment-templates/" + template;
        assertThat(checked(200, "GET", "/assignment-templates?search=" + URLEncoder.encode("уравнения", StandardCharsets.UTF_8),
                teacher, Role.TEACHER, null, null)
                .get("items").get(0).get("id").asString()).isEqualTo(template);
        checked(200, "PUT", draftPath, teacher, Role.TEACHER,
                Map.of("title", "Уравнения", "subjectId", 1, "items", List.of(item), "expectedRevision", 1), null);
        checked(409, "PUT", draftPath, teacher, Role.TEACHER,
                Map.of("title", "Уравнения", "subjectId", 1, "items", List.of(item), "expectedRevision", 1), null);
        checked(403, "POST", "/assignment-templates", student, Role.STUDENT, baseDraft, null);

        checked(201, "PUT", taskPath, teacher, Role.TEACHER, Map.of("subjectId", 1, "statement", "Новая версия",
                "answerType", "NUMBER", "correctAnswer", Map.of("acceptedAnswers", List.of("43")), "maxScore", 1,
                "expectedVersionId", task.get("versionId").asString()), null);
        assertThat(checked(200, "GET", draftPath, teacher, Role.TEACHER, null, null)
                .get("items").get(0).get("newerVersionAvailable").asBoolean()).isTrue();
        var preview = checked(200, "POST", draftPath + "/publication-preview", teacher, Role.TEACHER,
                Map.of("courseIds", List.of(course), "studentIds", List.of(student)), null);
        assertThat(preview.get("eligibleCount").asInt()).isEqualTo(1);
        var publication = Map.of("title", "Уравнения", "expectedRevision", 2, "mode", "HOMEWORK", "courseIds", List.of(course),
                "studentIds", List.of(student), "dueAt", Instant.now().plus(3, ChronoUnit.DAYS).toString());
        var receipt = checked(201, "POST", draftPath + "/publish", teacher, Role.TEACHER, publication, "first");
        assertThat(receipt.get("recipientCount").asInt()).isEqualTo(1);
        assertThat(receipt.get("maxScore").asInt()).isEqualTo(3);
        assertThat(checked(201, "POST", draftPath + "/publish", teacher, Role.TEACHER, publication, "first")).isEqualTo(receipt);
        checked(409, "POST", draftPath + "/publish", teacher, Role.TEACHER, publication, "different");
        var assignment = UUID.fromString(receipt.get("id").asString());
        assertThat(jdbc.queryForObject("select count(*) from submission_course where assignment_id=?", Integer.class, assignment)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                select count(*) from assignment_outbox_event
                where payload->>'eventType'='AssignmentPublished' and payload->'payload'->>'assignmentId'=?
                """, Integer.class, assignment.toString())).isEqualTo(1);
        assertThat(checked(200, "GET", "/assignments?courseId=" + course, teacher, Role.TEACHER, null, null)
                .get("items").get(0).get("id").asString()).isEqualTo(assignment.toString());

        checked(202, "DELETE", taskPath, teacher, Role.TEACHER, null, null);
        checked(204, "DELETE", draftPath, teacher, Role.TEACHER, null, null);
        assertThat(checked(201, "POST", draftPath + "/publish", teacher, Role.TEACHER, publication, "first")).isEqualTo(receipt);
        var submission = checked(200, "GET", "/submissions/my", student, Role.STUDENT, null, null).get("items").get(0);
        String submissionPath = "/submissions/" + submission.get("id").asString();
        assertThat(checked(200, "GET", "/submissions/my", outsider, Role.STUDENT, null, null).get("items").size()).isZero();
        checked(404, "GET", submissionPath, outsider, Role.STUDENT, null, null);
        var work = checked(200, "GET", submissionPath, student, Role.STUDENT, null, null);
        var pinned = work.get("items").get(0);
        assertThat(pinned.get("statement").asString()).isEqualTo("Старая версия");
        assertThat(pinned.has("correctAnswer")).isFalse();
        checked(200, "POST", submissionPath + "/start", student, Role.STUDENT, null, null);
        checked(200, "PUT", submissionPath + "/items/" + pinned.get("id").asString() + "/answer", student, Role.STUDENT,
                Map.of("expectedRevision", 0, "body", Map.of("value", "42")), null);
        var automatic = checked(200, "POST", submissionPath + "/submit", student, Role.STUDENT, null, null);
        assertThat(automatic.get("status").asString()).isEqualTo("REVIEWED");
        assertThat(automatic.get("finalScore").asInt()).isEqualTo(3);
    }

    @Test
    void submitsTrackedAnswersAndFilesAndPublishesOnlyTheFinalReview() throws Exception {
        UUID teacher = TestJwt.USER;
        UUID student = UUID.randomUUID();
        UUID otherTeacher = UUID.randomUUID();
        when(identity.user(teacher)).thenReturn(user(teacher, Role.TEACHER));
        when(identity.user(student)).thenReturn(user(student, Role.STUDENT));
        when(identity.user(otherTeacher)).thenReturn(user(otherTeacher, Role.TEACHER));
        when(identity.batch(List.of(student))).thenReturn(new IdentityClient.Batch(List.of(user(student, Role.STUDENT)), List.of()));
        when(education.resolve(teacher, Set.of(), Set.of(student))).thenReturn(new EducationClient.Snapshot(Instant.now(),
                List.of(), List.of(new EducationClient.Recipient(student, List.of(), true)), List.of(), List.of()));

        var auto = checked(201, "POST", "/tasks", teacher, Role.TEACHER, Map.of(
                "subjectId", 1, "statement", "Вычислите", "answerType", "NUMBER",
                "correctAnswer", Map.of("acceptedAnswers", List.of("2")), "maxScore", 1), null);
        var manual = checked(201, "POST", "/tasks", teacher, Role.TEACHER, Map.of(
                "subjectId", 1, "statement", "Докажите", "answerType", "FILES", "maxScore", 4), null);
        var draft = checked(201, "POST", "/assignment-templates", teacher, Role.TEACHER, Map.of(
                "title", "Комбинированная работа", "subjectId", 1, "items", List.of(
                Map.of("taskVersionId", auto.get("versionId").asString(), "position", 1, "maxScore", 1),
                Map.of("taskVersionId", manual.get("versionId").asString(), "position", 2, "maxScore", 4))), null);
        var receipt = checked(201, "POST", "/assignment-templates/" + draft.get("id").asString() + "/publish", teacher, Role.TEACHER,
                Map.of("title", "Комбинированная работа", "expectedRevision", 1, "revealPolicy", "AFTER_REVIEW",
                        "courseIds", List.of(), "studentIds", List.of(student), "dueAt", Instant.now().plus(1, ChronoUnit.DAYS).toString()),
                "mixed-work");
        var submission = checked(200, "GET", "/submissions/my", student, Role.STUDENT, null, null).get("items").get(0);
        String id = submission.get("id").asString();
        String path = "/submissions/" + id;
        var started = checked(200, "POST", path + "/start", student, Role.STUDENT, null, null);
        String first = path + "/items/" + started.get("items").get(0).get("id").asString();
        String second = path + "/items/" + started.get("items").get(1).get("id").asString();
        var answer = Map.of("expectedRevision", 0, "body", Map.of("value", "2"));
        checked(200, "PUT", first + "/answer", student, Role.STUDENT, answer, null);
        checked(409, "PUT", first + "/answer", student, Role.STUDENT, answer, null);
        byte[] pdf = "%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII);
        when(storage.head(anyString())).thenReturn(new ObjectStorage.Metadata(pdf.length, "application/pdf"));
        when(storage.get(anyString())).thenAnswer(invocation -> new ByteArrayInputStream(pdf));
        var file = upload(second + "/attachments", student, pdf);
        String content = second + "/attachments/" + file.get("id").asString() + "/content";
        checked(404, "GET", content, teacher, Role.TEACHER, null, null);

        var submitted = checked(200, "POST", path + "/submit", student, Role.STUDENT, null, null);
        assertThat(submitted.get("status").asString()).isEqualTo("SUBMITTED");
        assertThat(submitted.get("automaticScore").asInt()).isEqualTo(1);
        assertThat(submitted.get("items").get(0).get("result").get("correctAnswer").isNull()).isTrue();
        assertThat(checked(200, "POST", path + "/submit", student, Role.STUDENT, null, null).get("submittedAt"))
                .isEqualTo(submitted.get("submittedAt"));
        checked(409, "PUT", first + "/answer", student, Role.STUDENT, Map.of("expectedRevision", 1), null);
        checked(404, "GET", path + "/review", otherTeacher, Role.TEACHER, null, null);
        assertThat(checked(200, "GET", "/submissions/review-queue", teacher, Role.TEACHER, null, null)
                .get("items").get(0).get("id").asString()).isEqualTo(id);
        assertThat(checked(200, "GET", "/assignments/" + receipt.get("id").asString() + "/submissions",
                teacher, Role.TEACHER, null, null).get("items").size()).isEqualTo(1);
        var download = http.send(request(content, teacher, Role.TEACHER).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).isEqualTo(pdf);

        var review = checked(200, "POST", path + "/review/start", teacher, Role.TEACHER, null, null);
        var rev = review.get("reviewRevision").asInt();
        checked(422, "POST", path + "/review/publish", teacher, Role.TEACHER, Map.of("expectedReviewRevision", rev), null);
        checked(422, "PUT", second + "/grade", teacher, Role.TEACHER, Map.of("expectedReviewRevision", rev, "manualScore", 5), null);
        var grade = checked(200, "PUT", second + "/grade", teacher, Role.TEACHER,
                Map.of("expectedReviewRevision", rev, "manualScore", 3, "comment", "Хорошее доказательство"), null);
        assertThat(grade.get("draftScore").asInt()).isEqualTo(4);
        checked(409, "PUT", second + "/grade", teacher, Role.TEACHER, Map.of("expectedReviewRevision", rev, "manualScore", 4), null);
        var privateDraft = checked(200, "GET", path, student, Role.STUDENT, null, null);
        assertThat(privateDraft.get("items").get(1).get("result").get("manualScore").isNull()).isTrue();
        assertThat(privateDraft.get("items").get(1).get("result").get("comment").isNull()).isTrue();
        var commented = checked(200, "PUT", path + "/review/comment", teacher, Role.TEACHER,
                Map.of("expectedReviewRevision", grade.get("reviewRevision").asInt(), "comment", "Хорошая работа"), null);
        var published = checked(200, "POST", path + "/review/publish", teacher, Role.TEACHER,
                Map.of("expectedReviewRevision", commented.get("reviewRevision").asInt()), null);
        assertThat(published.get("finalScore").asInt()).isEqualTo(4);
        var visible = checked(200, "GET", path, student, Role.STUDENT, null, null);
        assertThat(visible.get("teacherComment").asString()).isEqualTo("Хорошая работа");
        assertThat(visible.get("items").get(0).get("result").get("correctAnswer").get("acceptedAnswers").get(0).asString()).isEqualTo("2");
        assertThat(visible.get("items").get(1).get("result").get("manualScore").asInt()).isEqualTo(3);
        var fixed = checked(200, "PATCH", path + "/review", teacher, Role.TEACHER,
                Map.of("expectedReviewRevision", published.get("reviewRevision").asInt(), "teacherComment", "Исправлено",
                        "grades", List.of(Map.of("itemId", started.get("items").get(1).get("id").asString(), "manualScore", 4))), null);
        assertThat(fixed.get("finalScore").asInt()).isEqualTo(5);
        assertThat(jdbc.queryForList("""
                select payload->>'eventType' from assignment_outbox_event where aggregate_id=?
                order by aggregate_sequence
                """, String.class, UUID.fromString(id)))
                .containsExactly("AssignmentPublished", "SubmissionReceived", "SubmissionReviewed", "SubmissionGradeUpdated");
    }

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

    private JsonNode upload(String path, UUID actor, byte[] pdf) throws Exception {
        String boundary = "submission-test";
        var start = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"proof.pdf\"\r\n"
                + "Content-Type: application/pdf\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        var end = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        var response = http.send(request(path, actor, Role.STUDENT).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArrays(List.of(start, pdf, end))).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s", response.body()).isEqualTo(201);
        return json.readTree(response.body());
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
