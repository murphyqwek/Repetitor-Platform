package tutor.notificationservice;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class EmailConfirmationQueue {
    private static final Duration LEASE = Duration.ofSeconds(60);
    private static final int MAX_ATTEMPTS = 5;

    private final EmailConfirmationRepository queue;
    private final BindingStore bindings;
    private final Clock clock;

    EmailConfirmationQueue(EmailConfirmationRepository queue, BindingStore bindings, Clock clock) {
        this.queue = queue;
        this.bindings = bindings;
        this.clock = clock;
    }

    record Claim(UUID id, UUID userId, UUID challengeId, UUID leaseId, Instant expiresAt) {}
    record Prepared(String recipient, byte[] sealedToken, int attempt) {}

    void recoverExpired() {
        queue.recoverExpired(clock.instant());
    }

    Optional<Claim> claim() {
        Instant now = clock.instant();
        UUID lease = UUID.randomUUID();
        return queue.claim(now, lease, now.plus(LEASE))
                .map(row -> new Claim(row.getId(), row.getUserId(), row.getChallengeId(), lease,
                        row.getExpiresAt()));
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
        return queue.start(now, claim.id(), claim.leaseId())
                .map(row -> new Prepared(recipient, row.getEncryptedToken(), row.getAttempts()));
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
        queue.complete(status, providerId, error, availableAt, now, claim.id(), claim.leaseId());
    }

    private static Duration retryDelay(int attempt, Duration retryAfter) {
        long base = Math.min(300, 10L << (attempt - 1));
        Duration backoff = Duration.ofSeconds(base + ThreadLocalRandom.current().nextLong(base / 5 + 1));
        return retryAfter != null && retryAfter.compareTo(backoff) > 0 ? retryAfter : backoff;
    }

}
