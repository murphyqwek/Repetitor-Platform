package tutor.notificationservice;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;

@Entity
class BindingChallenge {
    @Id UUID id;
    UUID userId;
    @Enumerated(EnumType.STRING) Channel channel;
    byte[] secretDigest;
    String pendingEmail;
    Instant createdAt;
    Instant expiresAt;
    String status;
    Instant consumedAt;

    protected BindingChallenge() {}
}
