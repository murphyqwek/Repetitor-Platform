package tutor.notificationservice;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
class NotificationInbox {
    @Embeddable
    record Key(String source, UUID eventId) implements Serializable {}

    @EmbeddedId Key id;
    String eventType;
    @JdbcTypeCode(SqlTypes.JSON) String payload;
    Instant occurredAt;
    Instant receivedAt;
    String status;
    int attempts;
    Instant nextAttemptAt;
    Instant leaseUntil;
    UUID leaseId;
    String errorCode;

    protected NotificationInbox() {}
}
