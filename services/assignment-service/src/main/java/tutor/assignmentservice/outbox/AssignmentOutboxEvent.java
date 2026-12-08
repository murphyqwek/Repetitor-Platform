package tutor.assignmentservice.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;

@Entity
class AssignmentOutboxEvent {
    @Id UUID id;
    UUID aggregateId;
    long aggregateSequence;
    @Column(columnDefinition = "jsonb")
    @ColumnTransformer(write = "cast(? as jsonb)")
    String payload;
    Instant availableAt;
    Instant publishedAt;
    int attempts;

    protected AssignmentOutboxEvent() {}
}
