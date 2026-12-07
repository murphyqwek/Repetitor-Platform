package tutor.notificationservice;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;

@Entity
class NotificationDelivery {
    @Id UUID id;
    String kind;
    UUID userId;
    String channel;
    Long channelRevision;
    String source;
    UUID eventId;
    UUID challengeId;
    byte[] encryptedToken;
    String status;
    Instant availableAt;
    Instant expiresAt;
    int attempts;
    Instant leaseUntil;
    UUID leaseId;
    Instant sendStartedAt;
    String providerMessageId;
    String errorCode;
    Instant updatedAt;

    protected NotificationDelivery() {}
}
