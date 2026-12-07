package tutor.identityservice;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tutor.identityservice.dto.*;
import tutor.identityservice.entity.*;
import tutor.identityservice.repository.*;
import tutor.identityservice.service.*;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.util.*;
import java.util.concurrent.*;
import java.time.Instant;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentityServiceApplicationTests {
    private static final byte[] NOTIFICATION_KEY = new byte[32];
    static { new java.security.SecureRandom().nextBytes(NOTIFICATION_KEY); }
    @Autowired CreateUserService createUsers;
    @Autowired InvitationCodeService parentCodes;
    @Autowired TeacherRegistrationCodeService teacherCodes;
    @Autowired StudentRegistrationService registration;
    @Autowired ProfileService profiles;
    @Autowired DirectoryService directory;
    @Autowired AppUserRepository users;
    @Autowired StudentProfileRepository studentProfiles;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired UserService userService;
    @Autowired JwtService jwt;
    @Autowired UserRoleRepository userRoles;
    @org.springframework.boot.test.web.server.LocalServerPort int port;

    @DynamicPropertySource
    static void testSettings(DynamicPropertyRegistry properties) throws Exception {
        properties.add("ASSIGNMENT_IDENTITY_SIGNING_KEY", AssignmentCredential::encoded);
        properties.add("NOTIFICATION_IDENTITY_SIGNING_KEY", () -> Base64.getEncoder().encodeToString(NOTIFICATION_KEY));
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var folder = Path.of("build", "test-keys");
        Files.createDirectories(folder);
        var publicKey = folder.resolve("public.pem").toAbsolutePath();
        var privateKey = folder.resolve("private.pem").toAbsolutePath();
        Files.writeString(publicKey, pem("PUBLIC KEY", pair.getPublic().getEncoded()));
        Files.writeString(privateKey, pem("PRIVATE KEY", pair.getPrivate().getEncoded()));
        properties.add("identity.security.jwt.public-key-path", publicKey::toString);
        properties.add("identity.security.jwt.private-key-path", privateKey::toString);
        properties.add("identity.security.student-credentials-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        properties.add("spring.datasource.url", () -> System.getenv().getOrDefault("TEST_DATABASE_URL", "jdbc:postgresql://localhost:55439/identity_test"));
        properties.add("spring.datasource.username", () -> "identity_test");
        properties.add("spring.datasource.password", () -> "identity_test");
        properties.add("spring.data.redis.host", () -> "localhost");
        properties.add("spring.data.redis.port", () -> System.getenv().getOrDefault("TEST_REDIS_PORT", "6379"));
        properties.add("spring.data.redis.password", () -> "");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    static String pem(String type, byte[] bytes) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(bytes)
                + "\n-----END " + type + "-----\n";
    }

    @Test
    void assignmentDirectoryUsesServiceAudienceScopeAndOneCompleteBatch() throws Exception {
        var id = new TransactionTemplate(transactionManager).execute(s -> account(Role.TEACHER).getId());
        var missing = UUID.randomUUID();
        var uri = java.net.URI.create("http://localhost:" + port + "/internal/v1/users/");
        var client = java.net.http.HttpClient.newHttpClient();
        String body = "{\"userIds\":[\"" + id + "\",\"" + id + "\",\"" + missing + "\"]}";
        var request = java.net.http.HttpRequest.newBuilder(uri.resolve("batch")).header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body));
        var batch = client.send(request.setHeader("Authorization", "Bearer " + AssignmentCredential.valid()).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(200, batch.statusCode(), batch.body());
        assertTrue(batch.body().contains("\"profileCompleted\":true"));
        assertTrue(batch.body().contains("\"missingUserIds\":[\"" + missing + "\"]"));
        assertFalse(batch.body().contains("login"));
        assertFalse(batch.body().contains("password"));
        for (var token : List.of(jwt.generateToken(id, Set.of(Role.ADMIN)),
                AssignmentCredential.token("education-service", "users:read", "SERVICE"),
                AssignmentCredential.token("identity-service", "users:read", "USER"))) {
            assertEquals(401, client.send(request.setHeader("Authorization", "Bearer " + token).build(),
                    java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
        }
        assertEquals(403, client.send(request.setHeader("Authorization", "Bearer " +
                AssignmentCredential.token("identity-service", "other", "SERVICE")).build(),
                java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
        request.setHeader("Authorization", "Bearer " + AssignmentCredential.valid());
        var ids = new ArrayList<UUID>();
        for (int i=0; i<501; i++) ids.add(UUID.randomUUID());
        var mapper = new tools.jackson.databind.json.JsonMapper();
        for (int count : List.of(500,501)) {
            request.POST(java.net.http.HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of("userIds", ids.subList(0,count)))));
            var res = client.send(request.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(count == 500 ? 200 : 422, res.statusCode(), res.body());
            if (count == 500) assertEquals(500, mapper.readTree(res.body()).path("missingUserIds").size());
        }
        assertEquals(404, client.send(request.uri(uri.resolve(missing.toString())).GET().build(),
                java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    @Test
    void contextLoads() {}

    @Test
    void notificationAdministratorDirectoryRequiresItsScopeAndPaginatesActiveAdmins() throws Exception {
        var fixture = new TransactionTemplate(transactionManager).execute(tx -> {
            var admins = new HashSet<String>();
            for (int i = 0; i < 101; i++) admins.add(notificationUser(Role.ADMIN, false).toString());
            return List.of(admins, Set.of(notificationUser(Role.ADMIN, true).toString(),
                    notificationUser(Role.TEACHER, false).toString()));
        });
        var client = HttpClient.newHttpClient();
        String path = "http://localhost:" + port + "/internal/v1/notifications/identity/active-admins";
        String token = notificationCredential("identity-service", "notification:admins:read");
        for (String invalid : List.of(AssignmentCredential.valid(),
                notificationCredential("education-service", "notification:admins:read"))) {
            assertEquals(401, notificationPage(client, path, invalid).statusCode());
        }
        assertEquals(403, notificationPage(client, path, notificationCredential("identity-service", "users:read")).statusCode());

        var mapper = new tools.jackson.databind.json.JsonMapper();
        var response = notificationPage(client, path, token);
        assertEquals(200, response.statusCode(), response.body());
        var firstPage = mapper.readTree(response.body());
        assertEquals(100, firstPage.path("userIds").size());
        assertEquals(2, firstPage.size());
        var returned = new HashSet<String>();
        firstPage.path("userIds").forEach(id -> assertTrue(returned.add(id.asString())));
        String next = firstPage.path("nextCursor").asString();
        while (next != null) {
            response = notificationPage(client, path + "?after=" + next, token);
            assertEquals(200, response.statusCode(), response.body());
            var page = mapper.readTree(response.body());
            page.path("userIds").forEach(id -> assertTrue(returned.add(id.asString())));
            next = page.path("nextCursor").isString() ? page.path("nextCursor").asString() : null;
        }
        assertTrue(returned.containsAll(fixture.get(0)));
        assertTrue(Collections.disjoint(returned, fixture.get(1)));
    }

    private UUID notificationUser(Role role, boolean blocked) {
        var user = new AppUser();
        user.setLogin("notice-" + UUID.randomUUID());
        user.setPasswordHash("unused-test-hash");
        user.setBlocked(blocked);
        users.save(user);
        userRoles.save(new UserRole(user, role));
        return user.getId();
    }

    private static HttpResponse<String> notificationPage(HttpClient client, String path, String token) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(path)).header("Authorization", "Bearer " + token).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String notificationCredential(String audience, String scope) throws Exception {
        Instant now = Instant.now();
        var token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder()
                .issuer("rp-notification").subject("notification-service").audience(audience)
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(60)))
                .claim("scope", List.of(scope)).claim("tokenType", "SERVICE").build());
        token.sign(new MACSigner(NOTIFICATION_KEY));
        return token.serialize();
    }

    @Test
    void signedCookieLookupUsesRealHttpPostgresAndCurrentBlockingState() throws Exception {
        var transaction = new TransactionTemplate(transactionManager);
        var ids = transaction.execute(status -> {
            var teacher = account(Role.TEACHER);
            var admin = account(Role.TEACHER);
            userRoles.save(new UserRole(admin, Role.ADMIN));
            var target = new AppUser();
            target.setLogin("lookup-" + UUID.randomUUID());
            target.setPasswordHash("unused-test-hash");
            target.setFirstName("Иван");
            target.setSurname("Ученик");
            target.setBlocked(true);
            users.save(target);
            userRoles.save(new UserRole(target, Role.STUDENT));
            return List.of(teacher.getId(), admin.getId(), target.getId());
        });
        var client = java.net.http.HttpClient.newHttpClient();
        String path = "http://localhost:" + port + "/api/v1/directory/users/" + ids.get(2);
        String teacherToken = jwt.generateToken(ids.get(0), Set.of(Role.TEACHER));
        for (String token : List.of(teacherToken, jwt.generateToken(ids.get(1), Set.of(Role.ADMIN)))) {
            var response = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(path))
                    .header("Cookie", "access_token=" + token).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
            assertTrue(response.body().contains(ids.get(2).toString()));
            assertTrue(response.body().contains("\"blocked\":true"));
            assertTrue(response.body().contains("STUDENT"));
            assertFalse(response.body().contains("login"));
            assertFalse(response.body().contains("password"));
            assertFalse(response.body().contains("createdAt"));
        }
        userService.setBlocked(ids.get(0), true);
        var blocked = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(path))
                .header("Cookie", "access_token=" + teacherToken).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        assertEquals(403, blocked.statusCode());
    }

    @Test
    void blockingAndUnblockingPersistAcrossTransactionsAndControlLogin() {
        var transaction = new TransactionTemplate(transactionManager);
        var user = transaction.execute(status -> account(Role.PARENT));
        for (boolean blocked : new boolean[]{true, true, false, false}) {
            userService.setBlocked(user.getId(), blocked);
            transaction.executeWithoutResult(status -> {
                assertEquals(blocked, users.findById(user.getId()).orElseThrow().isBlocked());
                assertEquals(!blocked, userService.loadUserByUsername(user.getLogin()).isAccountNonLocked());
            });
        }
    }

    @Test
    @Transactional
    void fullChildRegistrationAndCursorSearch() {
        var parent = account(Role.PARENT);
        var body = new CreateStudentRequestDTO("Иван", "Тестов", null, (short) 5, "v1");
        var request = registration.create(parent.getId(), "retry-key", body);
        assertEquals(request.id(), registration.create(parent.getId(), "retry-key", body).id());
        var approved = registration.decide(request.id(), true);
        var child = profiles.profile(approved.studentId());
        assertEquals((short) 5, child.grade());
        assertTrue(child.roles().contains(Role.STUDENT));
        assertEquals(1, profiles.children(parent.getId()).size());
        var credentials = registration.credentials(parent.getId(), child.id());
        assertTrue(credentials.login().matches("st-[A-Z0-9]{8}"));
        assertTrue(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder()
                .matches(credentials.password(), users.findById(child.id()).orElseThrow().getPasswordHash()));
        assertNotEquals(credentials.password(), studentProfiles.findById(child.id()).orElseThrow().getPassword());
        var another = registration.create(parent.getId(), "another-key", body);
        registration.decide(another.id(), true);
        var page = directory.search(Role.STUDENT, "Тестов", 1, null);
        assertTrue(page.hasNext());
        assertEquals(1, page.content().get(0).parents().size());
        var next = directory.search(Role.STUDENT, "Тестов", 1, page.nextCursor());
        assertFalse(next.hasNext());
        assertNotEquals(page.content().get(0).id(), next.content().get(0).id());
    }

    @Test
    @Transactional
    void registrationConsumesParentAndTeacherInvitationsOnce() {
        var teacher = account(Role.TEACHER);
        String parentCode = parentCodes.createInvitationCode(teacher.getId());
        String login = "p-" + UUID.randomUUID().toString().substring(0, 12);
        createUsers.registerParent(new RegistrateDTO(login, "password123", parentCode, "v1"));
        assertTrue(users.findByLogin(login).isPresent());
        assertFalse(parentCodes.consumeInvitationCode(parentCode));
        String teacherCode = teacherCodes.createTeacherRegistrationCode();
        teacherCodes.checkInvitationCode(teacherCode);
        createUsers.registerTeacher(new RegistrateDTO("t-" + login, "password123", teacherCode, "v1"));
        assertFalse(teacherCodes.consumeInvitationCode(teacherCode));
    }

    @Test
    void concurrentApprovalCreatesOneChild() throws Exception {
        var transaction = new TransactionTemplate(transactionManager);
        Long requestId = transaction.execute(status -> {
            var parent = account(Role.PARENT);
            return registration.create(parent.getId(), "concurrent", new CreateStudentRequestDTO(
                    "Пётр", "Конкурентный", null, (short) 6, "v1")).id();
        });
        var executor = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        Callable<Boolean> approve = () -> {
            start.await();
            try {
                registration.decide(requestId, true);
                return true;
            } catch (org.springframework.web.server.ResponseStatusException exception) {
                assertEquals(409, exception.getStatusCode().value());
                return false;
            }
        };
        try {
            var first = executor.submit(approve);
            var second = executor.submit(approve);
            start.countDown();
            assertNotEquals(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void takenLoginDoesNotConsumeInvitation() {
        var transaction = new TransactionTemplate(transactionManager);
        var existing = transaction.execute(status -> account(Role.PARENT));
        String code = transaction.execute(status -> parentCodes.createInvitationCode(account(Role.TEACHER).getId()));
        assertThrows(tutor.identityservice.exception.RegistrationLoginTakenException.class, () ->
                createUsers.registerParent(new RegistrateDTO(existing.getLogin(), "password123", code, "v1")));
        assertEquals(Boolean.TRUE, transaction.execute(status -> parentCodes.consumeInvitationCode(code)));
    }

    @Test
    void expiredInvitationIsExcludedAndCannotBeConsumed() {
        var transaction = new TransactionTemplate(transactionManager);
        String code = transaction.execute(status -> parentCodes.createInvitationCode(account(Role.TEACHER).getId()));
        transaction.executeWithoutResult(status -> {
            var invitation = invitationRepository.findByCodeHash(codeHasher.hash(code)).orElseThrow();
            invitation.setExpiredAt(java.time.Instant.now().minusSeconds(1));
        });
        assertEquals(Boolean.FALSE, transaction.execute(status -> parentCodes.consumeInvitationCode(code)));
    }

    @Autowired InvitationCodeRepository invitationRepository;
    @Autowired CodeHasher codeHasher;

    AppUser account(Role role) {
        String login = "u-" + UUID.randomUUID().toString().substring(0, 12);
        if (role == Role.TEACHER) {
            createUsers.registerTeacher(new RegistrateDTO(login, "password123", teacherCodes.createTeacherRegistrationCode(), "v1"));
        } else {
            var teacher = account(Role.TEACHER);
            createUsers.registerParent(new RegistrateDTO(login, "password123", parentCodes.createInvitationCode(teacher.getId()), "v1"));
        }
        var user = users.findByLogin(login).orElseThrow();
        profiles.update(user.getId(), new ProfileUpdateDTO("Имя", "Фамилия", null, null));
        return user;
    }
}
