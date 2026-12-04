package tutor.notificationservice;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class EmailConfirmationQueue {
    private static final Duration LEASE = Duration.ofSeconds(60);
    private static final int MAX_ATTEMPTS = 5;

    private final JdbcClient jdbc;
    private final BindingStore bindings;
    private final Clock clock;

    EmailConfirmationQueue(JdbcClient jdbc, BindingStore bindings, Clock clock) {
        this.jdbc = jdbc;
        this.bindings = bindings;
        this.clock = clock;
    }

    record Claim(UUID id, UUID userId, UUID challengeId, UUID leaseId, Instant expiresAt) {}
    record Prepared(String recipient, byte[] sealedToken, int attempt) {}

    void recoverExpired() {
        jdbc.sql("""
                WITH expired AS (
                    SELECT id FROM notification_delivery
                    WHERE kind = 'EMAIL_BINDING' AND (
                        (status IN ('PENDING','RETRY') AND expires_at <= :now)
                        OR (status = 'PROCESSING' AND lease_until <= :now
                            AND (expires_at <= :now OR send_started_at IS NOT NULL))
                    )
                    ORDER BY expires_at, id
                    LIMIT 100 FOR UPDATE SKIP LOCKED
                )
                UPDATE notification_delivery d
                SET status = CASE WHEN d.send_started_at IS NULL THEN 'SKIPPED' ELSE 'UNKNOWN' END,
                    error_code = CASE WHEN d.send_started_at IS NULL
                        THEN 'EMAIL_DELIVERY_EXPIRED' ELSE 'BREVO_SEND_UNKNOWN' END,
                    lease_id = NULL, lease_until = NULL, encrypted_token = NULL, updated_at = :now
                FROM expired WHERE d.id = expired.id
                """).param("now", timestamp(clock.instant())).update();
    }

    Optional<Claim> claim() {
        Instant now = clock.instant();
        UUID lease = UUID.randomUUID();
        return jdbc.sql("""
                WITH ready AS (
                    SELECT id FROM notification_delivery
                    WHERE kind = 'EMAIL_BINDING' AND expires_at > :now AND (
                        (status IN ('PENDING','RETRY') AND available_at <= :now)
                        OR (status = 'PROCESSING' AND lease_until <= :now AND send_started_at IS NULL)
                    )
                    ORDER BY available_at, id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE notification_delivery d
                SET status = 'PROCESSING', lease_id = :lease, lease_until = :leaseUntil, updated_at = :now
                FROM ready WHERE d.id = ready.id
                RETURNING d.id, d.user_id, d.challenge_id, d.expires_at
                """).param("now", timestamp(now)).param("lease", lease).param("leaseUntil", timestamp(now.plus(LEASE)))
                .query((rs, row) -> new Claim(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                        rs.getObject("challenge_id", UUID.class), lease,
                        rs.getObject("expires_at", OffsetDateTime.class).toInstant())).optional();
    }

    @Transactional
    public Optional<Prepared> start(Claim claim) {
        bindings.lockProfile(claim.userId());
        var challenge = bindings.lockChallenge(claim.challengeId());
        Instant now = clock.instant();
        if (!claim.expiresAt().isAfter(now)) {
            complete(claim, "SKIPPED", null, "EMAIL_DELIVERY_EXPIRED", now, now);
            return Optional.empty();
        }
        if (!active(claim, challenge, now)) {
            complete(claim, "SKIPPED", null, "EMAIL_BINDING_INACTIVE", now, now);
            return Optional.empty();
        }
        String recipient = challenge.orElseThrow().email();
        return jdbc.sql("""
                UPDATE notification_delivery
                SET send_started_at = :now, attempts = attempts + 1, updated_at = :now
                WHERE id = :id AND status = 'PROCESSING' AND lease_id = :lease AND lease_until > :now
                    AND send_started_at IS NULL
                RETURNING encrypted_token, attempts
                """).param("now", timestamp(now)).param("id", claim.id()).param("lease", claim.leaseId())
                .query((rs, row) -> new Prepared(recipient, rs.getBytes("encrypted_token"), rs.getInt("attempts")))
                .optional();
    }

    @Transactional
    public void finish(Claim claim, int attempt, EmailDelivery.Result result) {
        if (result.outcome() != EmailDelivery.Outcome.RETRY) {
            Instant now = clock.instant();
            complete(claim, result.outcome().name(), result.providerMessageId(), result.errorCode(), now, now);
            return;
        }

        bindings.lockProfile(claim.userId());
        var challenge = bindings.lockChallenge(claim.challengeId());
        Instant now = clock.instant();
        if (!claim.expiresAt().isAfter(now)) {
            complete(claim, "SKIPPED", null, "EMAIL_DELIVERY_EXPIRED", now, now);
            return;
        }
        if (!active(claim, challenge, now)) {
            complete(claim, "SKIPPED", null, "EMAIL_BINDING_INACTIVE", now, now);
            return;
        }
        if (attempt >= MAX_ATTEMPTS) {
            complete(claim, "FAILED", null, result.errorCode(), now, now);
            return;
        }
        Duration wait = retryDelay(attempt, result.retryAfter());
        if (wait.compareTo(Duration.between(now, claim.expiresAt())) >= 0
                || wait.compareTo(Duration.between(now, challenge.orElseThrow().expiresAt())) >= 0) {
            complete(claim, "SKIPPED", null, result.errorCode(), now, now);
            return;
        }
        complete(claim, "RETRY", null, result.errorCode(), now.plus(wait), now);
    }

    private boolean active(Claim claim, Optional<BindingStore.Challenge> challenge, Instant now) {
        return challenge.filter(row -> row.userId().equals(claim.userId()) && row.channel() == Channel.EMAIL)
                .filter(row -> "ACTIVE".equals(row.status()) && row.expiresAt().isAfter(now)).isPresent()
                && bindings.contact(claim.userId(), Channel.EMAIL).isEmpty();
    }

    private void complete(Claim claim, String status, String providerId, String error, Instant availableAt, Instant now) {
        jdbc.sql("""
                UPDATE notification_delivery SET status = :status, provider_message_id = :provider,
                    error_code = :error, available_at = :availableAt, updated_at = :now,
                    lease_id = NULL, lease_until = NULL,
                    encrypted_token = CASE WHEN :status = 'RETRY' THEN encrypted_token ELSE NULL END,
                    send_started_at = CASE WHEN :status = 'RETRY' THEN NULL ELSE send_started_at END
                WHERE id = :id AND status = 'PROCESSING' AND lease_id = :lease AND lease_until > :now
                """).param("status", status).param("provider", providerId).param("error", error)
                .param("availableAt", timestamp(availableAt)).param("now", timestamp(now))
                .param("id", claim.id()).param("lease", claim.leaseId()).update();
    }

    private static Duration retryDelay(int attempt, Duration retryAfter) {
        long base = Math.min(300, 10L << (attempt - 1));
        Duration backoff = Duration.ofSeconds(base + ThreadLocalRandom.current().nextLong(base / 5 + 1));
        return retryAfter != null && retryAfter.compareTo(backoff) > 0 ? retryAfter : backoff;
    }

    private static OffsetDateTime timestamp(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }
}
