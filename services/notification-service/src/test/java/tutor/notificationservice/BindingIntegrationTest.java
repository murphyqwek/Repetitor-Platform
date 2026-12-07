package tutor.notificationservice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.Filter;
import java.nio.file.Files;
import java.net.URI;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "notification.email-provider=fake",
        "notification.telegram-provider=fake",
        "notification.telegram-bot-username=ExampleBot",
        "notification.education.enabled=false",
        "notification.assignment.enabled=false"
})
class BindingIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    private static final Instant START = Instant.parse("2026-12-03T10:00:00Z");
    private static final KeyPair USER_KEYS = rsaKeys();
    private static final String PUBLIC_KEY_PATH = publicKeyPath();
    private static final String BOT_KEY = key((byte) 3);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("notification.challenge-hmac-key", () -> key((byte) 1));
        registry.add("notification.email-token-encryption-key", () -> key((byte) 2));
        registry.add("notification.jwt-public-key-location", () -> PUBLIC_KEY_PATH);
        registry.add("notification.bot-signing-key", () -> BOT_KEY);
    }

    @Autowired BindingService bindings;
    @Autowired JdbcClient jdbc;
    @Autowired AdjustableClock clock;
    @Autowired WebApplicationContext context;
    @Autowired BindingSecrets secrets;
    @Autowired EmailConfirmationQueue emailQueue;
    @Autowired EmailConfirmationWorker emailWorker;
    @Autowired EventNotificationStore eventQueue;
    @Autowired EducationScheduleEvents educationEvents;
    @Autowired EventDelivery eventDelivery;
    @Autowired BindingStore bindingStore;
    @Autowired NotificationMaintenance maintenance;

    @BeforeEach
    void resetClock() {
        jdbc.sql("TRUNCATE notification_profile, notification_inbox CASCADE").update();
        clock.now = START;
    }

    @Test
    void educationInboxDeduplicatesAndDeliveryRechecksChannelRevision() {
        UUID user = UUID.randomUUID();
        bindingStore.lockProfile(user);
        bindingStore.insertContact(user, Channel.EMAIL, "student@example.org", "student@example.org", null, START);
        bindingStore.insertContact(user, Channel.TELEGRAM, null, null, 123L, START);
        var event = educationEvent(START);
        recordEducation(event);
        recordEducation(event);
        var claimed = eventQueue.claimInbox(EducationScheduleEvents.SOURCE).orElseThrow();
        finishEducation(claimed, Set.of(user, UUID.randomUUID()));
        assertTrue(eventQueue.claimInbox(EducationScheduleEvents.SOURCE).isEmpty());

        var first = eventQueue.claimDelivery(EducationScheduleEvents.SOURCE).orElseThrow();
        bindingStore.setEnabled(user, first.channel(), false, START);
        bindingStore.setEnabled(user, first.channel(), true, START);
        assertTrue(eventQueue.startDelivery(first).isEmpty());
        assertEquals("SKIPPED", educationDeliveryStatus(first.id()));

        var second = eventQueue.claimDelivery(EducationScheduleEvents.SOURCE).orElseThrow();
        assertNotEquals(first.channel(), second.channel());
        assertTrue(eventQueue.startDelivery(second).isPresent());
        clock.now = START.plusSeconds(61);
        eventQueue.recoverExpired(EducationScheduleEvents.SOURCE);
        assertEquals("UNKNOWN", educationDeliveryStatus(second.id()));
        assertTrue(eventQueue.claimDelivery(EducationScheduleEvents.SOURCE).isEmpty());
    }

    @Test
    void educationPlanningSkipsEventsOlderThanTheCurrentChannelSettings() {
        UUID user = UUID.randomUUID();
        bindingStore.lockProfile(user);
        bindingStore.insertContact(user, Channel.EMAIL, "student@example.org", "student@example.org", null, START);
        bindingStore.setEnabled(user, Channel.EMAIL, false, START);

        clock.now = START.plusSeconds(1);
        var oldEvent = educationEvent(clock.now);
        recordEducation(oldEvent);
        var claim = eventQueue.claimInbox(EducationScheduleEvents.SOURCE).orElseThrow();

        clock.now = START.plusSeconds(2);
        bindingStore.setEnabled(user, Channel.EMAIL, true, clock.now);
        bindingStore.insertContact(user, Channel.TELEGRAM, null, null, 123L, clock.now);
        finishEducation(claim, Set.of(user));
        assertTrue(eventQueue.claimDelivery(EducationScheduleEvents.SOURCE).isEmpty());

        var newEvent = educationEvent(clock.now);
        recordEducation(newEvent);
        finishEducation(eventQueue.claimInbox(EducationScheduleEvents.SOURCE).orElseThrow(), Set.of(user));
        var first = eventQueue.claimDelivery(EducationScheduleEvents.SOURCE).orElseThrow();
        var second = eventQueue.claimDelivery(EducationScheduleEvents.SOURCE).orElseThrow();
        assertEquals(Set.of(Channel.EMAIL, Channel.TELEGRAM), Set.of(first.channel(), second.channel()));
        assertTrue(eventQueue.claimDelivery(EducationScheduleEvents.SOURCE).isEmpty());
    }

    @Test
    void educationInboxExpiresAfterTwentyFourHours() {
        var event = educationEvent(START.minus(Duration.ofHours(24)));
        recordEducation(event);
        assertTrue(eventQueue.claimInbox(EducationScheduleEvents.SOURCE).isEmpty());
        eventQueue.recoverExpired(EducationScheduleEvents.SOURCE);
        assertEquals("EVENT_EXPIRED", jdbc.sql("""
                SELECT error_code FROM notification_inbox WHERE source = 'EDUCATION' AND event_id = :id
                """).param("id", event.id()).query(String.class).single());
    }

    @Test
    void assignmentDeduplicatesBySourceAndRechecksReminderBeforeSending() {
        UUID user = UUID.randomUUID();
        UUID submission = UUID.randomUUID();
        bindingStore.lockProfile(user);
        bindingStore.insertContact(user, Channel.TELEGRAM, null, null, 123L, START);

        var assignment = new AssignmentEvents(new ObjectMapper());
        var education = educationEvent(START);
        var request = new AssignmentEvents.ReminderRequest(submission, user, 2);
        var event = new AssignmentEvents.Event(education.id(), AssignmentEvents.Type.AssignmentDeadlineReminder,
                START, submission, 3, new AssignmentEvents.Recipient(AssignmentEvents.Role.STUDENT, user),
                "Работа", START.plusSeconds(3600), new AssignmentEvents.Reminder(request, 1, START));
        var decoded = new AssignmentEvents.Decoded(event.id(), event, null);
        recordEducation(education);
        assignment.record(eventQueue, decoded);
        assignment.record(eventQueue, decoded);

        var identity = mock(IdentityAccess.class);
        when(identity.activeUsers(Set.of(user), "STUDENT")).thenReturn(Set.of(user));
        var reminders = mock(AssignmentReminderAccess.class);
        var shorterDeadline = START.plusSeconds(1200);
        when(reminders.validity(request)).thenReturn(new AssignmentEvents.ReminderValidity(true, shorterDeadline),
                new AssignmentEvents.ReminderValidity(false, null));
        var settings = new AssignmentEventsSettings("http://assignment", "", "kafka:29092", "assignment.events.v1",
                "notification-assignment-v1", "latest", ZoneOffset.UTC);
        var mail = new EmailSettings(URI.create("http://localhost:8090"), "", "", "");
        var worker = new AssignmentNotificationWorker(eventQueue, assignment, reminders, identity, eventDelivery,
                settings, mail, clock);

        var claim = eventQueue.claimInbox(AssignmentEvents.SOURCE).orElseThrow();
        assertEquals(event, assignment.readStored(claim.event()));
        worker.plan(claim);
        var delivery = eventQueue.claimDelivery(AssignmentEvents.SOURCE).orElseThrow();
        assertEquals(shorterDeadline, delivery.expiresAt());
        worker.deliver(delivery);

        assertEquals("SKIPPED", educationDeliveryStatus(delivery.id()));
        assertEquals("REMINDER_INACTIVE", jdbc.sql("SELECT error_code FROM notification_delivery WHERE id = :id")
                .param("id", delivery.id()).query(String.class).single());
        assertTrue(eventQueue.claimDelivery(AssignmentEvents.SOURCE).isEmpty());
        assertTrue(eventQueue.claimInbox(AssignmentEvents.SOURCE).isEmpty());
        assertTrue(eventQueue.claimInbox(EducationScheduleEvents.SOURCE).isPresent());
    }

    private void recordEducation(EducationScheduleEvents.Decoded decoded) {
        educationEvents.record(eventQueue, decoded);
    }

    private void finishEducation(EventNotificationStore.InboxClaim claim, Set<UUID> users) {
        eventQueue.finishInbox(claim, users, claim.event().expiry());
    }

    private static EducationScheduleEvents.Decoded educationEvent(Instant occurredAt) {
        UUID eventId = UUID.randomUUID();
        return new EducationScheduleEvents.Decoded(eventId, new EducationScheduleEvents.Event(eventId,
                EducationScheduleEvents.Type.LessonCancelled, occurredAt, UUID.randomUUID(), START.plusSeconds(3600),
                null, null), null);
    }

    private String educationDeliveryStatus(UUID id) {
        return jdbc.sql("SELECT status FROM notification_delivery WHERE id = :id")
                .param("id", id).query(String.class).single();
    }

    @Test
    void channelApiUsesVerifiedUserTokensAndReportsCooldown() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        String path = "/api/v1/notifications/me/channels";
        String userToken = token(UUID.randomUUID());
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email.bindingStatus").value("UNBOUND"));

        String request = """
                {"email":"student@example.org"}
                """;
        mvc.perform(post(path + "/email/binding").header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.maskedEmail").value("s***@example.org"));
        mvc.perform(post(path + "/email/binding").header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isTooManyRequests()).andExpect(header().string(HttpHeaders.RETRY_AFTER, "300"))
                .andExpect(jsonPath("$.code").value("EMAIL_BINDING_COOLDOWN"));
        mvc.perform(post("/internal/v1/notifications/telegram/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"7VK2M-P4QDX\",\"chatId\":12345}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void scopedBotTokenConfirmsThePrivateChatAndEnablesTelegram() throws Exception {
        clock.now = Instant.now();
        UUID user = UUID.randomUUID();
        var binding = bindings.requestTelegram(user);
        var mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        String path = "/internal/v1/notifications/telegram/confirm";
        String body = """
                {"code":"%s","chatId":54321}
                """.formatted(binding.code());
        mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + botToken("telegram:send"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + botToken("telegram:confirm"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONFIRMED"));
        assertTrue(bindings.channels(user).telegram().enabled());
    }

    @Test
    void concurrentRequestsShareOneCooldownAndReplacingClearsQueuedSecret() throws Exception {
        UUID user = UUID.randomUUID();
        var gate = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> requestAfter(gate, user, "first@example.org"));
            var second = workers.submit(() -> requestAfter(gate, user, "second@example.org"));
            gate.countDown();
            var statuses = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertEquals(List.of(202, 429), statuses.stream().sorted().toList());
        } finally {
            workers.shutdownNow();
        }
        assertEquals(1, count(user, "status = 'PENDING' AND encrypted_token IS NOT NULL"));

        clock.now = START.plusSeconds(299);
        var early = assertThrows(NotificationProblem.class, () -> bindings.requestEmail(user, "third@example.org"));
        assertEquals("EMAIL_BINDING_COOLDOWN", early.code);
        assertEquals(1L, early.retryAfter);
        clock.now = START.plusSeconds(300);
        var replacement = bindings.requestEmail(user, " third@EXAMPLE.ORG ");
        assertEquals("t***@example.org", replacement.maskedEmail());
        assertEquals(1, count(user, "status = 'PENDING' AND encrypted_token IS NOT NULL"));
        assertEquals(1, count(user, "status = 'SKIPPED' AND encrypted_token IS NULL"));
    }

    @Test
    void replacementAndReplayCannotChangeAnAlreadyBoundTelegramChannel() {
        UUID user = UUID.randomUUID();
        var old = bindings.requestTelegram(user);
        var current = bindings.requestTelegram(user);
        assertEquals("BINDING_UNAVAILABLE",
                assertThrows(NotificationProblem.class, () -> bindings.findProof(Channel.TELEGRAM, old.code())).code);
        var proof = bindings.findProof(Channel.TELEGRAM, current.code());
        bindings.confirm(proof, 12345L);
        assertTrue(bindings.channels(user).telegram().enabled());
        bindings.setEnabled(user, Channel.TELEGRAM, false);
        bindings.confirm(proof, 12345L);
        assertFalse(bindings.channels(user).telegram().enabled());
        assertEquals("BINDING_UNAVAILABLE",
                assertThrows(NotificationProblem.class, () -> bindings.confirm(proof, 67890L)).code);
        assertEquals("CHANNEL_ALREADY_BOUND",
                assertThrows(NotificationProblem.class, () -> bindings.requestTelegram(user)).code);

        clock.now = current.expiresAt();
        assertEquals("BINDING_UNAVAILABLE",
                assertThrows(NotificationProblem.class, () -> bindings.findProof(Channel.TELEGRAM, current.code())).code);
    }

    @Test
    void emailWorkerOnlySendsTheLatestConfirmationAndClearsBothStoredTokens() {
        UUID user = UUID.randomUUID();
        bindings.requestEmail(user, "first@example.org");
        String oldToken = pendingToken(user);
        clock.now = START.plusSeconds(300);
        bindings.requestEmail(user, "current@example.org");
        String currentToken = pendingToken(user);
        emailWorker.poll();

        assertEquals(1, count(user, "status = 'SKIPPED' AND encrypted_token IS NULL"));
        assertEquals(1, count(user, "status = 'ACCEPTED' AND encrypted_token IS NULL"));
        assertEquals("BINDING_UNAVAILABLE",
                assertThrows(NotificationProblem.class, () -> bindings.findProof(Channel.EMAIL, oldToken)).code);
        bindings.confirm(bindings.findProof(Channel.EMAIL, currentToken), null);
        assertTrue(bindings.channels(user).email().enabled());
        assertEquals("CHANNEL_ALREADY_BOUND",
                assertThrows(NotificationProblem.class, () -> bindings.requestEmail(user, "new@example.org")).code);
    }

    @Test
    void abandonedLeaseIsRetriedOnlyIfSendingNeverStarted() {
        UUID first = UUID.randomUUID();
        bindings.requestEmail(first, "first@example.org");
        var abandoned = emailQueue.claim().orElseThrow();
        clock.now = START.plusSeconds(60);
        emailWorker.poll();
        assertEquals(1, count(first, "status = 'ACCEPTED' AND attempts = 1"));
        assertTrue(emailQueue.start(abandoned).isEmpty());

        UUID second = UUID.randomUUID();
        bindings.requestEmail(second, "second@example.org");
        var ambiguous = emailQueue.claim().orElseThrow();
        var prepared = emailQueue.start(ambiguous).orElseThrow();
        clock.now = clock.now.plusSeconds(60);
        emailWorker.poll();
        emailQueue.finish(ambiguous, prepared.attempt(),
                new EmailDelivery.Result(EmailDelivery.Outcome.ACCEPTED, "stale-completion", null, null));
        assertEquals(1, count(second, "status = 'UNKNOWN' AND attempts = 1 AND encrypted_token IS NULL"));
    }

    @Test
    void retryKeepsTheTokenOnlyWhenItCanRunBeforeExpiry() {
        UUID user = UUID.randomUUID();
        bindings.requestEmail(user, "student@example.org");
        var claim = emailQueue.claim().orElseThrow();
        var prepared = emailQueue.start(claim).orElseThrow();
        emailQueue.finish(claim, prepared.attempt(),
                new EmailDelivery.Result(EmailDelivery.Outcome.RETRY, null, "BREVO_RATE_LIMIT", Duration.ofSeconds(60)));
        assertEquals(1, count(user, "status = 'RETRY' AND encrypted_token IS NOT NULL AND send_started_at IS NULL"));
        assertTrue(emailQueue.claim().isEmpty());
        clock.now = START.plusSeconds(60);
        var retry = emailQueue.claim().orElseThrow();
        var next = emailQueue.start(retry).orElseThrow();
        assertEquals(2, next.attempt());
        emailQueue.finish(retry, next.attempt(),
                new EmailDelivery.Result(EmailDelivery.Outcome.RETRY, null, "BREVO_QUOTA_EXCEEDED", Duration.ofHours(2)));
        assertEquals(1, count(user, "status = 'SKIPPED' AND encrypted_token IS NULL"));
    }

    @Test
    void expiredPendingMailIsSkippedWithoutAnAttempt() {
        UUID user = UUID.randomUUID();
        bindings.requestEmail(user, "student@example.org");
        clock.now = START.plus(Duration.ofHours(2));
        emailWorker.poll();
        assertEquals(1, count(user, "status = 'SKIPPED' AND attempts = 0 AND encrypted_token IS NULL"));
    }

    @Test
    void retentionClearsExpiredChallengesBeforeTheDeliveryJournalAndInbox() {
        UUID user = UUID.randomUUID();
        bindings.requestEmail(user, "student@example.org");
        bindings.requestTelegram(user);
        emailWorker.poll();
        var event = educationEvent(START);
        recordEducation(event);
        finishEducation(eventQueue.claimInbox(EducationScheduleEvents.SOURCE).orElseThrow(), Set.of());

        clock.now = START.plus(Duration.ofHours(26)).minusSeconds(1);
        maintenance.sweep();
        assertEquals(2, challengeCount(user));
        clock.now = clock.now.plusSeconds(1);
        maintenance.sweep();
        assertEquals(0, challengeCount(user));
        assertEquals(1, count(user, "status = 'ACCEPTED' AND challenge_id IS NULL"));
        assertEquals(1, inboxCount(event.id()));

        clock.now = START.plus(Duration.ofDays(30));
        maintenance.sweep();
        assertEquals(0, count(user, "status = 'ACCEPTED'"));
        assertEquals(0, inboxCount(event.id()));
    }

    private int challengeCount(UUID user) {
        return jdbc.sql("SELECT count(*) FROM binding_challenge WHERE user_id = :user")
                .param("user", user).query(Integer.class).single();
    }

    private int inboxCount(UUID event) {
        return jdbc.sql("SELECT count(*) FROM notification_inbox WHERE source = 'EDUCATION' AND event_id = :event")
                .param("event", event).query(Integer.class).single();
    }

    private String pendingToken(UUID user) {
        return jdbc.sql("SELECT id, encrypted_token FROM notification_delivery WHERE user_id = :user AND status = 'PENDING'")
                .param("user", user)
                .query((rs, row) -> secrets.decryptForDelivery(rs.getObject("id", UUID.class), rs.getBytes("encrypted_token")))
                .single();
    }

    private int requestAfter(CountDownLatch gate, UUID user, String email) throws InterruptedException {
        gate.await();
        try {
            bindings.requestEmail(user, email);
            return 202;
        } catch (NotificationProblem problem) {
            return problem.status.value();
        }
    }

    private int count(UUID user, String filter) {
        return jdbc.sql("SELECT count(*) FROM notification_delivery WHERE user_id = :user AND " + filter)
                .param("user", user).query(Integer.class).single();
    }

    private static String key(byte byteValue) {
        byte[] content = new byte[32];
        Arrays.fill(content, byteValue);
        return Base64.getEncoder().encodeToString(content);
    }

    private static String token(UUID userId) {
        Instant now = Instant.now();
        var encoder = NimbusJwtEncoder.withKeyPair((RSAPublicKey) USER_KEYS.getPublic(),
                (RSAPrivateKey) USER_KEYS.getPrivate()).build();
        var claims = JwtClaimsSet.builder().issuer("rp-identity").subject(userId.toString())
                .audience(List.of("notification-service")).issuedAt(now).expiresAt(now.plusSeconds(60)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims))
                .getTokenValue();
    }

    private static String botToken(String scope) {
        Instant now = Instant.now();
        var key = BindingSecrets.key(BOT_KEY, "test key", "HmacSHA256");
        var encoder = NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build();
        var claims = JwtClaimsSet.builder().issuer("rp-notification-telegram-bot").subject("notification-telegram-bot")
                .audience(List.of("notification-service")).issuedAt(now).expiresAt(now.plusSeconds(60))
                .claim("scope", List.of(scope)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private static KeyPair rsaKeys() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String publicKeyPath() {
        try {
            var file = Files.createTempFile("notification-test-public-", ".pem");
            String body = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(USER_KEYS.getPublic().getEncoded());
            Files.writeString(file, "-----BEGIN PUBLIC KEY-----\n" + body + "\n-----END PUBLIC KEY-----\n");
            file.toFile().deleteOnExit();
            return file.toUri().toString();
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @TestConfiguration
    static class TestClock {
        @Bean
        @Primary
        AdjustableClock adjustableClock() {
            return new AdjustableClock();
        }

        @Bean
        @Primary
        IdentityAccess activeIdentity(NotificationSettings settings, Clock clock) {
            return new IdentityAccess(settings, clock) {
                @Override void requireActive(UUID userId) {
                }
            };
        }
    }

    static final class AdjustableClock extends Clock {
        private volatile Instant now = START;

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
