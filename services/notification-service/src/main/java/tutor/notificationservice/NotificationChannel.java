package tutor.notificationservice;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
class NotificationChannel {
    @Embeddable
    record Key(UUID userId, @Enumerated(EnumType.STRING) Channel channel) implements Serializable {}

    @EmbeddedId Key id;
    String email;
    String emailKey;
    Long telegramChatId;
    Instant boundAt;
    boolean enabled;
    long revision;
    Instant updatedAt;

    protected NotificationChannel() {}
}
