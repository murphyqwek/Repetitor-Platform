package tutor.notificationservice;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class EventNotificationStore {
    private static final Duration TTL = Duration.ofHours(24);
    private static final Duration LEASE = Duration.ofSeconds(60);
    private final NotificationInboxRepository inbox;
    private final EventDeliveryRepository deliveries;
    private final BindingStore bindings;
    private final Clock clock;

    EventNotificationStore(NotificationInboxRepository inbox, EventDeliveryRepository deliveries,
                           BindingStore bindings, Clock clock) {
        this.inbox = inbox;
        this.deliveries = deliveries;
        this.bindings = bindings;
        this.clock = clock;
    }

    record Event(UUID id, String type, Instant occurredAt, String payload) {
        Instant expiry() {
            return occurredAt.plus(TTL);
        }
    }

    record InboxClaim(String source, Event event, UUID lease, int attempts) {}
    record DeliveryClaim(UUID id, UUID userId, Channel channel, long revision, UUID lease, Instant expiresAt,
                         int attempts, Event event) {
        DeliveryClaim endingAt(Instant deadline) {
            return new DeliveryClaim(id, userId, channel, revision, lease, deadline, attempts, event);
        }
    }
    enum Outcome { ACCEPTED, RETRY, SKIPPED, FAILED, UNKNOWN }

    @Transactional
    public void record(String source, UUID id, Event event, String rejection) {
        inbox.record(source, id, event == null ? "REJECTED" : event.type(), event == null ? null : event.payload(),
                event == null ? null : event.occurredAt(), clock.instant(), event == null ? "REJECTED" : "PENDING", rejection);
    }

    Optional<InboxClaim> claimInbox(String source) {
        Instant now = clock.instant();
        UUID lease = UUID.randomUUID();
        return inbox.claim(source, now, now.minus(TTL), lease, now.plus(LEASE))
                .map(row -> new InboxClaim(source, readEvent(row), lease, row.getAttempts()));
    }

    boolean renewInbox(InboxClaim claim) {
        Instant now = clock.instant();
        if (!claim.event().expiry().isAfter(now)) return false;
        return inbox.renew(claim.source(), claim.event().id(), claim.lease(), now.plus(LEASE), now) == 1;
    }

    @Transactional
    public void finishInbox(InboxClaim claim, Set<UUID> recipients, Instant expires) {
        Instant now = clock.instant();
        boolean expired = !expires.isAfter(now);
        if (!completeInbox(claim, "PROCESSED", expired ? "EVENT_EXPIRED" : null, now, now) || expired) return;

        var ids = new ArrayList<>(recipients);
        for (int start = 0; start < ids.size(); start += 500) {
            deliveries.enqueue(claim.source(), claim.event().id(), now, claim.event().occurredAt(), expires,
                    ids.subList(start, Math.min(start + 500, ids.size())));
        }
    }

    void retryInbox(InboxClaim claim, Instant expires) {
        Instant now = clock.instant();
        Instant next = now.plus(backoff(claim.attempts()));
        boolean retry = next.isBefore(expires);
        completeInbox(claim, retry ? "RETRY" : "PROCESSED",
                retry ? "RECIPIENTS_UNAVAILABLE" : "EVENT_EXPIRED", retry ? next : now, now);
    }

    private boolean completeInbox(InboxClaim claim, String status, String error, Instant next, Instant now) {
        return inbox.complete(claim.source(), claim.event().id(), claim.lease(), status, error, next, now) == 1;
    }

    Optional<DeliveryClaim> claimDelivery(String source) {
        Instant now = clock.instant();
        UUID lease = UUID.randomUUID();
        return deliveries.claim(source, now, lease, now.plus(LEASE))
                .map(row -> new DeliveryClaim(row.getId(), row.getUserId(), Channel.valueOf(row.getChannel()),
                        row.getChannelRevision(), lease, row.getExpiresAt(), row.getAttempts(), readEvent(row)));
    }

    @Transactional
    public Optional<BindingStore.Contact> startDelivery(DeliveryClaim claim) {
        bindings.lockProfile(claim.userId());
        var contact = bindings.contact(claim.userId(), claim.channel())
                .filter(row -> row.enabled() && row.revision() == claim.revision());
        Instant now = clock.instant();
        if (contact.isEmpty() || !claim.expiresAt().isAfter(now)) {
            completeDelivery(claim, Outcome.SKIPPED, null,
                    contact.isEmpty() ? "CHANNEL_INACTIVE" : "EVENT_EXPIRED", now, now);
            return Optional.empty();
        }
        int started = deliveries.start(claim.id(), claim.lease(), now, now.plus(LEASE));
        return started == 1 ? contact : Optional.empty();
    }

    void finishDelivery(DeliveryClaim claim, Outcome outcome, String providerId, String error, Duration retryAfter) {
        Instant now = clock.instant();
        if (outcome != Outcome.RETRY) {
            completeDelivery(claim, outcome, providerId, error, now, now);
            return;
        }
        Duration wait = backoff(claim.attempts());
        if (retryAfter != null && retryAfter.compareTo(wait) > 0) wait = retryAfter;
        if (wait.compareTo(Duration.between(now, claim.expiresAt())) >= 0) {
            completeDelivery(claim, Outcome.SKIPPED, null, "EVENT_EXPIRED", now, now);
        } else {
            completeDelivery(claim, Outcome.RETRY, null, error, now.plus(wait), now);
        }
    }

    private void completeDelivery(DeliveryClaim claim, Outcome outcome, String providerId, String error,
                                  Instant next, Instant now) {
        deliveries.complete(outcome.name(), providerId, error, next, now, claim.expiresAt(), claim.id(), claim.lease());
    }

    void recoverExpired(String source) {
        Instant now = clock.instant();
        inbox.recoverExpired(source, now.minus(TTL), now);
        deliveries.recoverExpired(source, now);
    }

    private static Event readEvent(NotificationInboxRepository.Ready row) {
        return new Event(row.getEventId(), row.getEventType(), row.getOccurredAt(), row.getPayload());
    }

    private static Duration backoff(int attempts) {
        long base = Math.min(300, 10L << Math.min(attempts - 1, 5));
        return Duration.ofSeconds(base + ThreadLocalRandom.current().nextLong(base / 5 + 1));
    }

}
