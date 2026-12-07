package tutor.assignmentservice.analytics;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
class StudentTaskActivity {
    @Embeddable
    record Key(UUID studentId, UUID taskId) implements Serializable {}

    @EmbeddedId Key id;
    UUID taskVersionId;
    Instant startedAt;
    Instant lastSeenAt;
    long activeMillis;

    protected StudentTaskActivity() {}
}
