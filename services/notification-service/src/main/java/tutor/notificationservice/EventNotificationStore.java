package tutor.notificationservice;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class EventNotificationStore {
    private static final Duration TTL = Duration.ofHours(24);
    private static final Duration LEASE = Duration.ofSeconds(60);
    private final JdbcClient jdbc;
    private final BindingStore bindings;
    private final Clock clock;

    EventNotificationStore(JdbcClient jdbc, BindingStore bindings, Clock clock) {
        this.jdbc = jdbc;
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
        jdbc.sql("""
                INSERT INTO notification_inbox
                    (source, event_id, event_type, payload, occurred_at, received_at, status, next_attempt_at, error_code)
                VALUES (:source, :id, :type, CAST(:payload AS jsonb), :occurred, :now, :status, :now, :error)
                ON CONFLICT (source, event_id) DO NOTHING
                """).param("source", source).param("id", id)
                .param("type", event == null ? "REJECTED" : event.type())
                .param("payload", event == null ? null : event.payload())
                .param("occurred", event == null ? null : timestamp(event.occurredAt()))
                .param("now", timestamp(clock.instant())).param("status", event == null ? "REJECTED" : "PENDING")
                .param("error", rejection).update();
    }

    Optional<InboxClaim> claimInbox(String source) {
        Instant now = clock.instant();
        UUID lease = UUID.randomUUID();
        return jdbc.sql("""
                WITH ready AS (
                    SELECT event_id FROM notification_inbox
                    WHERE source = :source AND occurred_at > :cutoff AND (
                        (status IN ('PENDING','RETRY') AND next_attempt_at <= :now)
                        OR (status = 'PROCESSING' AND lease_until <= :now)
                    )
                    ORDER BY next_attempt_at, event_id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE notification_inbox i
                SET status = 'PROCESSING', attempts = attempts + 1, lease_id = :lease, lease_until = :leaseUntil
                FROM ready WHERE i.source = :source AND i.event_id = ready.event_id
                RETURNING i.event_id, i.event_type, i.occurred_at, i.payload::text AS payload, i.attempts
                """).param("source", source).param("now", timestamp(now)).param("cutoff", timestamp(now.minus(TTL)))
                .param("lease", lease).param("leaseUntil", timestamp(now.plus(LEASE)))
                .query((rs, row) -> new InboxClaim(source, readEvent(rs), lease, rs.getInt("attempts"))).optional();
    }

    boolean renewInbox(InboxClaim claim) {
        Instant now = clock.instant();
        if (!claim.event().expiry().isAfter(now)) return false;
        return jdbc.sql("""
                UPDATE notification_inbox SET lease_until = :until
                WHERE source = :source AND event_id = :id AND status = 'PROCESSING'
                    AND lease_id = :lease AND lease_until > :now
                """).param("source", claim.source()).param("id", claim.event().id()).param("lease", claim.lease())
                .param("until", timestamp(now.plus(LEASE))).param("now", timestamp(now)).update() == 1;
    }

    @Transactional
    public void finishInbox(InboxClaim claim, Set<UUID> recipients, Instant expires) {
        Instant now = clock.instant();
        boolean expired = !expires.isAfter(now);
        if (!completeInbox(claim, "PROCESSED", expired ? "EVENT_EXPIRED" : null, now, now) || expired) return;

        var ids = new ArrayList<>(recipients);
        for (int start = 0; start < ids.size(); start += 500) {
            jdbc.sql("""
                    INSERT INTO notification_delivery (id, kind, user_id, channel, channel_revision, source,
                        event_id, status, available_at, expires_at, updated_at)
                    SELECT gen_random_uuid(), 'EVENT', user_id, channel, revision, :source,
                        :event, 'PENDING', :now, :expires, :now
                    FROM notification_channel
                    WHERE enabled AND updated_at <= :occurred AND user_id IN (:ids)
                    ON CONFLICT DO NOTHING
                    """).param("source", claim.source()).param("event", claim.event().id()).param("now", timestamp(now))
                    .param("occurred", timestamp(claim.event().occurredAt()))
                    .param("expires", timestamp(expires)).param("ids", ids.subList(start, Math.min(start + 500, ids.size())))
                    .update();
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
        return jdbc.sql("""
                UPDATE notification_inbox SET status = :status, error_code = :error, next_attempt_at = :next,
                    lease_id = NULL, lease_until = NULL
                WHERE source = :source AND event_id = :id AND status = 'PROCESSING'
                    AND lease_id = :lease AND lease_until > :now
                """).param("source", claim.source()).param("id", claim.event().id()).param("lease", claim.lease())
                .param("status", status).param("error", error).param("next", timestamp(next))
                .param("now", timestamp(now)).update() == 1;
    }

    Optional<DeliveryClaim> claimDelivery(String source) {
        Instant now = clock.instant();
        UUID lease = UUID.randomUUID();
        return jdbc.sql("""
                WITH ready AS (
                    SELECT d.id, i.event_type, i.occurred_at, i.payload
                    FROM notification_delivery d
                    JOIN notification_inbox i ON i.source = d.source AND i.event_id = d.event_id
                    WHERE d.kind = 'EVENT' AND d.source = :source AND d.expires_at > :now AND (
                        (d.status IN ('PENDING','RETRY') AND d.available_at <= :now)
                        OR (d.status = 'PROCESSING' AND d.lease_until <= :now AND d.send_started_at IS NULL)
                    )
                    ORDER BY d.available_at, d.id
                    LIMIT 1 FOR UPDATE OF d SKIP LOCKED
                )
                UPDATE notification_delivery d
                SET status = 'PROCESSING', attempts = attempts + 1, lease_id = :lease, lease_until = :leaseUntil,
                    updated_at = :now
                FROM ready WHERE d.id = ready.id
                RETURNING d.id, d.user_id, d.channel, d.channel_revision, d.expires_at, d.attempts, d.event_id,
                    ready.event_type, ready.occurred_at, ready.payload::text AS payload
                """).param("source", source).param("now", timestamp(now))
                .param("lease", lease).param("leaseUntil", timestamp(now.plus(LEASE)))
                .query((rs, row) -> new DeliveryClaim(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                        Channel.valueOf(rs.getString("channel")), rs.getLong("channel_revision"), lease,
                        rs.getObject("expires_at", OffsetDateTime.class).toInstant(), rs.getInt("attempts"), readEvent(rs)))
                .optional();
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
        int started = jdbc.sql("""
                UPDATE notification_delivery SET send_started_at = :now, lease_until = :until, updated_at = :now
                WHERE id = :id AND status = 'PROCESSING' AND lease_id = :lease AND lease_until > :now
                    AND send_started_at IS NULL
                """).param("id", claim.id()).param("lease", claim.lease())
                .param("now", timestamp(now)).param("until", timestamp(now.plus(LEASE))).update();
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
        jdbc.sql("""
                UPDATE notification_delivery SET status = :status, provider_message_id = :provider,
                    error_code = :error, available_at = :next, updated_at = :now, lease_id = NULL, lease_until = NULL,
                    expires_at = least(expires_at, :expires),
                    send_started_at = CASE WHEN :status = 'RETRY' THEN NULL ELSE send_started_at END
                WHERE id = :id AND status = 'PROCESSING' AND lease_id = :lease AND lease_until > :now
                """).param("status", outcome.name()).param("provider", providerId).param("error", error)
                .param("next", timestamp(next)).param("now", timestamp(now)).param("expires", timestamp(claim.expiresAt()))
                .param("id", claim.id()).param("lease", claim.lease()).update();
    }

    void recoverExpired(String source) {
        Instant now = clock.instant();
        jdbc.sql("""
                WITH expired AS (
                    SELECT event_id FROM notification_inbox
                    WHERE source = :source AND occurred_at <= :cutoff
                        AND (status IN ('PENDING','RETRY') OR (status = 'PROCESSING' AND lease_until <= :now))
                    ORDER BY occurred_at, event_id LIMIT 100 FOR UPDATE SKIP LOCKED
                )
                UPDATE notification_inbox i
                SET status = 'PROCESSED', error_code = 'EVENT_EXPIRED', lease_id = NULL, lease_until = NULL
                FROM expired WHERE i.source = :source AND i.event_id = expired.event_id
                """).param("source", source).param("cutoff", timestamp(now.minus(TTL)))
                .param("now", timestamp(now)).update();
        jdbc.sql("""
                WITH expired AS (
                    SELECT id FROM notification_delivery
                    WHERE kind = 'EVENT' AND source = :source AND (
                        (status IN ('PENDING','RETRY') AND expires_at <= :now)
                        OR (status = 'PROCESSING' AND lease_until <= :now
                            AND (expires_at <= :now OR send_started_at IS NOT NULL))
                    )
                    ORDER BY expires_at, id LIMIT 100 FOR UPDATE SKIP LOCKED
                )
                UPDATE notification_delivery d
                SET status = CASE WHEN d.send_started_at IS NULL THEN 'SKIPPED' ELSE 'UNKNOWN' END,
                    error_code = CASE WHEN d.send_started_at IS NULL THEN 'EVENT_EXPIRED' ELSE 'PROVIDER_SEND_UNKNOWN' END,
                    lease_id = NULL, lease_until = NULL, updated_at = :now
                FROM expired WHERE d.id = expired.id
                """).param("source", source).param("now", timestamp(now)).update();
    }

    private Event readEvent(ResultSet rs) throws SQLException {
        return new Event(rs.getObject("event_id", UUID.class), rs.getString("event_type"),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(), rs.getString("payload"));
    }

    private static Duration backoff(int attempts) {
        long base = Math.min(300, 10L << Math.min(attempts - 1, 5));
        return Duration.ofSeconds(base + ThreadLocalRandom.current().nextLong(base / 5 + 1));
    }

    private static OffsetDateTime timestamp(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }
}
