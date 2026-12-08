package tutor.assignmentservice.imports;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;
import tutor.assignmentservice.ProviderStub;
import tutor.assignmentservice.TestJwt;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"assignment.imports.worker-enabled=false", "assignment.storage.endpoint=http://127.0.0.1:1",
                "assignment.storage.bucket=assignment-test", "assignment.storage.access-key=test-access",
                "assignment.storage.secret-key=test-secret"})
class Math100RunTest {
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
    private static final ProviderStub identity = new ProviderStub();

    @AfterAll
    static void stopIdentity() { identity.close(); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestJwt.properties(registry);
        registry.add("assignment.identity.url", identity::url);
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Value("${local.server.port}") int port;
    @Autowired ObjectMapper json;
    @Autowired ImportExecution execution;

    @Test
    void queuesTheFullCatalogueWithoutAConfigAndReturnsTheSameJobOnReplay() throws Exception {
        identity.respond(200, """
                {"id":"%s","roles":["ADMIN"],"firstName":"Test","surname":"Admin","patronymic":null,"blocked":false,"profileCompleted":true}
                """.formatted(TestJwt.USER));
        var client = HttpClient.newHttpClient();
        var first = run(client, "first");
        assertThat(first.statusCode()).as(first.body()).isEqualTo(202);
        String jobId = json.readTree(first.body()).path("jobId").asString();
        assertThat(first.headers().firstValue("Location")).contains("/api/v1/import-jobs/" + jobId);

        var replay = run(client, "first");
        assertThat(replay.statusCode()).as(replay.body()).isEqualTo(202);
        assertThat(json.readTree(replay.body()).path("jobId").asString()).isEqualTo(jobId);

        var second = run(client, "second");
        assertThat(second.statusCode()).as(second.body()).isEqualTo(409);
        assertThat(json.readTree(second.body()).path("code").asString()).isEqualTo("IMPORT_ALREADY_RUNNING");

        var detail = client.send(request("/api/v1/import-jobs/" + jobId).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(detail.statusCode()).as(detail.body()).isEqualTo(200);
        assertThat(json.readTree(detail.body()).path("configId").isNull()).isTrue();
        var claim = execution.claim().orElseThrow();
        assertThat(claim.id().toString()).isEqualTo(jobId);
        assertThat(claim.sourceCode()).isEqualTo(Math100Imports.CODE);
        assertThat(claim.math100Request().isObject()).isTrue();
        assertThat(claim.math100Request().path("math100Topic").isMissingNode()).isTrue();
    }

    private HttpResponse<String> run(HttpClient client, String key) throws Exception {
        return client.send(request("/api/v1/import-sources/math100/run").header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + TestJwt.token(List.of("ADMIN")));
    }
}
