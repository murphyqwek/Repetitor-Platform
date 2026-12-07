package tutor.notificationservice;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

@Transactional
interface EmailConfirmationRepository extends Repository<NotificationDelivery, UUID> {
    interface Ready {
        UUID getId();
        UUID getUserId();
        UUID getChallengeId();
        Instant getExpiresAt();
    }

    interface Started {
        byte[] getEncryptedToken();
        int getAttempts();
    }

    @Modifying
    @Query(value = """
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
            """, nativeQuery = true)
    void recoverExpired(Instant now);

    @Query(value = """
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
            RETURNING d.id, d.user_id AS "userId", d.challenge_id AS "challengeId", d.expires_at AS "expiresAt"
            """, nativeQuery = true)
    Optional<Ready> claim(Instant now, UUID lease, Instant leaseUntil);

    @Query(value = """
            UPDATE notification_delivery
            SET send_started_at = :now, attempts = attempts + 1, updated_at = :now
            WHERE id = :id AND status = 'PROCESSING' AND lease_id = :lease AND lease_until > :now
                AND send_started_at IS NULL
            RETURNING encrypted_token AS "encryptedToken", attempts
            """, nativeQuery = true)
    Optional<Started> start(Instant now, UUID id, UUID lease);

    @Modifying
    @Query(value = """
            UPDATE notification_delivery SET status = :status, provider_message_id = :provider,
                error_code = :error, available_at = :availableAt, updated_at = :now,
                lease_id = NULL, lease_until = NULL,
                encrypted_token = CASE WHEN :status = 'RETRY' THEN encrypted_token ELSE NULL END,
                send_started_at = CASE WHEN :status = 'RETRY' THEN NULL ELSE send_started_at END
            WHERE id = :id AND status = 'PROCESSING' AND lease_id = :lease AND lease_until > :now
            """, nativeQuery = true)
    void complete(String status, String provider, String error, Instant availableAt, Instant now, UUID id, UUID lease);

    @Modifying
    @Query(value = """
            INSERT INTO notification_delivery
            (id, kind, user_id, channel, challenge_id, encrypted_token, status, available_at, expires_at, updated_at)
            VALUES (:id, 'EMAIL_BINDING', :user, 'EMAIL', :challenge, :token, 'PENDING', :now, :expires, :now)
            """, nativeQuery = true)
    void enqueue(UUID id, UUID challenge, UUID user, byte[] token, Instant now, Instant expires);

    @Modifying
    @Query(value = """
            UPDATE notification_delivery SET status = 'SKIPPED', encrypted_token = NULL,
                updated_at = :now, error_code = :reason
            WHERE challenge_id = :id AND status IN ('PENDING', 'RETRY')
            """, nativeQuery = true)
    void skip(UUID id, String reason, Instant now);
}
