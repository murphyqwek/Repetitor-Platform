package tutor.notificationservice;

import java.time.Instant;
import java.util.Optional;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

@Transactional
interface EventDeliveryRepository extends Repository<NotificationDelivery, UUID> {
    interface Ready extends NotificationInboxRepository.Ready {
        UUID getId();
        UUID getUserId();
        String getChannel();
        long getChannelRevision();
        Instant getExpiresAt();
    }

    @Modifying
    @Query(value = """
                INSERT INTO notification_delivery (id, kind, user_id, channel, channel_revision, source,
                    event_id, status, available_at, expires_at, updated_at)
                SELECT gen_random_uuid(), 'EVENT', user_id, channel, revision, :source,
                    :event, 'PENDING', :now, :expires, :now
                FROM notification_channel
                WHERE enabled AND updated_at <= :occurred AND user_id IN (:ids)
                ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    void enqueue(String source, UUID event, Instant now, Instant occurred, Instant expires, List<UUID> ids);

    @Query(value = """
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
            RETURNING d.id, d.user_id AS "userId", d.channel, d.channel_revision AS "channelRevision",
                      d.expires_at AS "expiresAt", d.attempts, d.event_id AS "eventId", ready.event_type AS "eventType",
                      ready.occurred_at AS "occurredAt", CAST(ready.payload AS text) AS payload
            """, nativeQuery = true)
    Optional<Ready> claim(String source, Instant now, UUID lease, Instant leaseUntil);

    @Modifying
    @Query(value = """
            UPDATE notification_delivery SET send_started_at = :now, lease_until = :until, updated_at = :now
            WHERE id = :id AND status = 'PROCESSING' AND lease_id = :lease AND lease_until > :now
                AND send_started_at IS NULL
            """, nativeQuery = true)
    int start(UUID id, UUID lease, Instant now, Instant until);

    @Modifying
    @Query(value = """
            UPDATE notification_delivery SET status = :status, provider_message_id = :provider,
                error_code = :error, available_at = :next, updated_at = :now, lease_id = NULL, lease_until = NULL,
                expires_at = least(expires_at, :expires),
                send_started_at = CASE WHEN :status = 'RETRY' THEN NULL ELSE send_started_at END
            WHERE id = :id AND status = 'PROCESSING' AND lease_id = :lease AND lease_until > :now
            """, nativeQuery = true)
    void complete(String status, String provider, String error, Instant next, Instant now, Instant expires,
                  UUID id, UUID lease);

    @Modifying
    @Query(value = """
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
            """, nativeQuery = true)
    void recoverExpired(String source, Instant now);

    @Modifying
    @Query(value = """
            UPDATE notification_delivery SET status = 'SKIPPED', updated_at = :now, error_code = 'CHANNEL_DISABLED'
            WHERE user_id = :user AND channel = :channel AND kind = 'EVENT'
                AND channel_revision = :revision AND status IN ('PENDING', 'RETRY')
            """, nativeQuery = true)
    void skipChannel(UUID user, String channel, long revision, Instant now);

    @Modifying
    @Query(value = """
            WITH expired AS (
                SELECT id FROM notification_delivery
                WHERE updated_at <= :cutoff AND status IN ('ACCEPTED','SKIPPED','FAILED','UNKNOWN')
                ORDER BY updated_at, id LIMIT 500 FOR UPDATE SKIP LOCKED
            )
            DELETE FROM notification_delivery d USING expired WHERE d.id = expired.id
            """, nativeQuery = true)
    void deleteOld(Instant cutoff);
}
