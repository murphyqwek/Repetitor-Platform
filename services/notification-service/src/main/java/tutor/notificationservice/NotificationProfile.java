package tutor.notificationservice;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;

@Entity
class NotificationProfile {
    @Id UUID userId;
    Instant lastEmailRequestAt;

    protected NotificationProfile() {}
}
