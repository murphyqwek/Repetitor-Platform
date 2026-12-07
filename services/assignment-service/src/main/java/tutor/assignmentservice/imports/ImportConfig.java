package tutor.assignmentservice.imports;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;

@Entity
class ImportConfig {
    @Id UUID id;
    int sourceId;
    Short subjectId;
    UUID actorId;
    String name;
    @Column(columnDefinition = "jsonb")
    @ColumnTransformer(write = "cast(? as jsonb)")
    String payload;
    String cronExpression;
    boolean enabled;
    Instant nextRunAt;
    Instant createdAt;
    Instant updatedAt;
    Instant deletedAt;

    protected ImportConfig() {}
}
