package tutor.notificationservice;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

@Transactional
interface NotificationInboxRepository extends Repository<NotificationInbox, NotificationInbox.Key> {
    interface Ready {
        UUID getEventId();
        String getEventType();
        Instant getOccurredAt();
        String getPayload();
        int getAttempts();
    }

    @Modifying
    @Query(value = """
            INSERT INTO notification_inbox
                (source, event_id, event_type, payload, occurred_at, received_at, status, next_attempt_at, error_code)
            VALUES (:source, :id, :type, CAST(:payload AS jsonb), :occurred, :now, :status, :now, :error)
            ON CONFLICT (source, event_id) DO NOTHING
            """, nativeQuery = true)
    void record(String source, UUID id, String type, String payload, Instant occurred, Instant now,
                String status, String error);

    @Query(value = """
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
            RETURNING i.event_id AS "eventId", i.event_type AS "eventType", i.occurred_at AS "occurredAt",
                      CAST(i.payload AS text) AS payload, i.attempts
            """, nativeQuery = true)
    Optional<Ready> claim(String source, Instant now, Instant cutoff, UUID lease, Instant leaseUntil);

    @Modifying
    @Query(value = """
            UPDATE notification_inbox SET lease_until = :until
            WHERE source = :source AND event_id = :id AND status = 'PROCESSING'
                AND lease_id = :lease AND lease_until > :now
            """, nativeQuery = true)
    int renew(String source, UUID id, UUID lease, Instant until, Instant now);

    @Modifying
    @Query(value = """
            UPDATE notification_inbox SET status = :status, error_code = :error, next_attempt_at = :next,
                lease_id = NULL, lease_until = NULL
            WHERE source = :source AND event_id = :id AND status = 'PROCESSING'
                AND lease_id = :lease AND lease_until > :now
            """, nativeQuery = true)
    int complete(String source, UUID id, UUID lease, String status, String error, Instant next, Instant now);

    @Modifying
    @Query(value = """
            WITH expired AS (
                SELECT event_id FROM notification_inbox
                WHERE source = :source AND occurred_at <= :cutoff
                    AND (status IN ('PENDING','RETRY') OR (status = 'PROCESSING' AND lease_until <= :now))
                ORDER BY occurred_at, event_id LIMIT 100 FOR UPDATE SKIP LOCKED
            )
            UPDATE notification_inbox i
            SET status = 'PROCESSED', error_code = 'EVENT_EXPIRED', lease_id = NULL, lease_until = NULL
            FROM expired WHERE i.source = :source AND i.event_id = expired.event_id
            """, nativeQuery = true)
    void recoverExpired(String source, Instant cutoff, Instant now);

    @Modifying
    @Query(value = """
            WITH expired AS (
                SELECT i.source, i.event_id FROM notification_inbox i
                WHERE i.received_at <= :cutoff AND i.status IN ('PROCESSED','REJECTED')
                    AND NOT EXISTS (
                        SELECT 1 FROM notification_delivery d WHERE d.source = i.source AND d.event_id = i.event_id
                    )
                ORDER BY i.received_at, i.source, i.event_id LIMIT 500 FOR UPDATE OF i SKIP LOCKED
            )
            DELETE FROM notification_inbox i USING expired
            WHERE i.source = expired.source AND i.event_id = expired.event_id
            """, nativeQuery = true)
    void deleteOld(Instant cutoff);
}
