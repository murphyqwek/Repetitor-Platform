package tutor.notificationservice;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface NotificationProfileRepository extends Repository<NotificationProfile, UUID> {
    @Modifying
    @Query(value = """
            INSERT INTO notification_profile (user_id) VALUES (:userId)
            ON CONFLICT (user_id) DO NOTHING
            """, nativeQuery = true)
    void ensureExists(UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<NotificationProfile> findByUserId(UUID userId);

    Optional<NotificationProfile> findById(UUID userId);
}
