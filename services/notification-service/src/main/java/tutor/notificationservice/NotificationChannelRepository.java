package tutor.notificationservice;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface NotificationChannelRepository extends Repository<NotificationChannel, NotificationChannel.Key> {
    Optional<NotificationChannel> findById(NotificationChannel.Key key);

    @Modifying
    @Query(value = """
            INSERT INTO notification_channel
                (user_id, channel, email, email_key, telegram_chat_id, bound_at, enabled, revision, updated_at)
            VALUES (:userId, :channel, :email, :emailKey, :chatId, :now, true, 1, :now)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int insert(UUID userId, String channel, String email, String emailKey, Long chatId, Instant now);
}
