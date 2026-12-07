package tutor.notificationservice;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

interface BindingChallengeRepository extends Repository<BindingChallenge, UUID> {
    Optional<BindingChallenge> findByUserIdAndChannelAndStatus(UUID userId, Channel channel, String status);

    Optional<BindingChallenge> findByChannelAndSecretDigest(Channel channel, byte[] digest);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select challenge from BindingChallenge challenge where challenge.id = :id")
    Optional<BindingChallenge> lockById(UUID id);

    @Modifying
    @Query(value = """
            INSERT INTO binding_challenge
                (id, user_id, channel, secret_digest, pending_email, created_at, expires_at, status)
            VALUES (:id, :userId, :channel, :digest, :email, :now, :expiresAt, 'ACTIVE')
            ON CONFLICT (channel, secret_digest) DO NOTHING
            """, nativeQuery = true)
    int insert(UUID id, UUID userId, String channel, byte[] digest, String email, Instant now, Instant expiresAt);

    @Modifying
    @Query("""
            update BindingChallenge challenge
            set challenge.status = :status, challenge.consumedAt = :consumedAt
            where challenge.id = :id and challenge.status = 'ACTIVE'
            """)
    void finish(UUID id, String status, Instant consumedAt);

    @Transactional
    @Modifying
    @Query(value = """
            WITH expired AS (
                SELECT c.id FROM binding_challenge c
                WHERE coalesce(c.consumed_at, c.expires_at) <= :cutoff
                    AND NOT EXISTS (
                        SELECT 1 FROM notification_delivery d WHERE d.challenge_id = c.id
                            AND d.status IN ('PENDING','PROCESSING','RETRY')
                    )
                ORDER BY coalesce(c.consumed_at, c.expires_at), c.id
                LIMIT 500 FOR UPDATE OF c SKIP LOCKED
            )
            DELETE FROM binding_challenge c USING expired WHERE c.id = expired.id
            """, nativeQuery = true)
    void deleteOld(Instant cutoff);
}
