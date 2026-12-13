package tutor.educationservice;

import com.sun.net.httpserver.HttpServer;
import io.minio.BucketExistsArgs;
import io.minio.MinioClient;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.*;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tutor.educationservice.security.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.servlet.multipart.max-file-size=128B", "spring.servlet.multipart.max-request-size=1KB"})
@Import(SecurityHttpTest.TestRoutes.class)
class SecurityHttpTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    private static final AtomicReference<Reply> REPLY = new AtomicReference<>();
    private static final AtomicReference<String> COOKIE = new AtomicReference<>();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(task -> {
        var thread = new Thread(task, "identity-test-server");
        thread.setDaemon(true);
        return thread;
    });
    private static final HttpServer IDENTITY = identityServer();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    private record Reply(int status, String body, long delayMillis) {}

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestJwt.properties(registry);
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("education.storage.endpoint", () -> "http://localhost:1");
        registry.add("education.storage.bucket", () -> "security-test");
        registry.add("education.storage.access-key", () -> "security-test-access");
        registry.add("education.storage.secret-key", () -> "security-test-secret");
        registry.add("education.identity.base-url", () -> "http://127.0.0.1:" + IDENTITY.getAddress().getPort());
        registry.add("education.identity.read-timeout", () -> "500ms");
    }

    @MockitoBean MinioClient minio;
    @Autowired ObjectMapper mapper;
    @LocalServerPort int port;

    @BeforeEach
    void resetIdentity() throws Exception {
        REPLY.set(new Reply(200, profile(TestJwt.USER, List.of("TEACHER", "STUDENT"), false, true), 0));
        CALLS.set(0);
        COOKIE.set(null);
        when(minio.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);
    }

    @AfterAll
    static void closeServer() {
        IDENTITY.stop(0);
        EXECUTOR.shutdownNow();
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "expired", "signature"})
    void invalidTokensReturn401WithoutCallingIdentity(String scenario) throws Exception {
        String token = switch (scenario) {
            case "issuer" -> TestJwt.token(List.of("TEACHER"), claims -> claims.issuer("other-issuer"), false);
            case "expired" -> TestJwt.token(List.of("TEACHER"), claims -> claims
                    .issuedAt(Instant.now().minusSeconds(600)).expiresAt(Instant.now().minusSeconds(120)), false);
            case "signature" -> TestJwt.token(List.of("TEACHER"), claims -> {}, true);
            default -> throw new IllegalArgumentException(scenario);
        };
        var response = request("GET", "/api/v1/_test/current", token, null, null);
        assertProblem(response, 401, "UNAUTHORIZED");
        assertThat(response.body()).doesNotContain(token);
        assertThat(CALLS.get()).isZero();
    }

    @Test
    void identityCannotAddUnsignedRolesAndRevokedRolesStopWorking() throws Exception {
        String token = TestJwt.token(List.of("STUDENT"));
        REPLY.set(new Reply(200, profile(TestJwt.USER, List.of("STUDENT", "ADMIN"), false, true), 0));
        assertProblem(request("GET", "/api/v1/_test/admin", token, null, null), 403, "ACCESS_DENIED");
        REPLY.set(new Reply(200, profile(TestJwt.USER, List.of("STUDENT"), false, true), 0));
        assertProblem(request("GET", "/api/v1/_test/teacher", TestJwt.token(List.of("TEACHER", "STUDENT")), null, null), 403, "ACCESS_DENIED");
    }

    @Test
    void timeoutsAndMalformedOrMismatchedProfilesFailClosed() throws Exception {
        String token = TestJwt.token(List.of("TEACHER"));
        REPLY.set(new Reply(200, profile(TestJwt.USER, List.of("TEACHER"), false, true), 1500));
        assertProblem(request("GET", "/api/v1/_test/current", token, null, null), 503, "IDENTITY_UNAVAILABLE");
        for (String body : new String[]{"{broken", "{}", profile(UUID.randomUUID(), List.of("TEACHER"), false, true),
                profile(TestJwt.USER, List.of("TEACHER"), false, true).replace("\"blocked\":false,", "")}) {
            REPLY.set(new Reply(200, body, 0));
            assertProblem(request("GET", "/api/v1/_test/current", token, null, null), 503, "IDENTITY_UNAVAILABLE");
        }
    }

    private HttpResponse<String> request(String method, String path, String token, String body, String contentType) throws Exception {
        var request = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(5));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (contentType != null) request.header("Content-Type", contentType);
        return HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) { return URI.create("http://localhost:" + port + path); }

    private void assertProblem(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");
        JsonNode body = mapper.readTree(response.body());
        assertThat(body.path("status").asInt()).isEqualTo(status);
        assertThat(body.path("code").asString()).isEqualTo(code);
        assertThat(response.body()).doesNotContain("private-upstream-diagnostic", "private-internal-detail", "stackTrace");
    }

    private static String profile(UUID id, List<String> roles, boolean blocked, boolean nameRequested) {
        return "{\"id\":\"" + id + "\",\"firstName\":\"Иван\",\"surname\":\"Иванов\",\"roles\":[\""
                + String.join("\",\"", roles) + "\"],\"blocked\":" + blocked + ",\"nameRequested\":" + nameRequested + "}";
    }

    private static HttpServer identityServer() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(EXECUTOR);
            server.createContext("/api/v1/users/me", exchange -> {
                CALLS.incrementAndGet();
                COOKIE.set(exchange.getRequestHeaders().getFirst("Cookie"));
                Reply reply = REPLY.get();
                try {
                    if (reply.delayMillis() > 0) Thread.sleep(reply.delayMillis());
                    byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(reply.status(), bytes.length);
                    try (var output = exchange.getResponseBody()) { output.write(bytes); }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                } finally {
                    exchange.close();
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @TestComponent
    @RestController
    @RequestMapping("/api/v1/_test")
    static class TestRoutes {
        private final PermissionService permissions;

        TestRoutes(PermissionService permissions) {
            this.permissions = permissions;
        }

        @GetMapping("/current") CurrentUser current() { return CurrentUser.get(); }
        @GetMapping("/admin") @PreAuthorize("hasRole('ADMIN')") String admin() { return "ok"; }
        @GetMapping("/teacher") String teacher() { permissions.requireTeacherOrAdmin(); return "ok"; }
    }
}
