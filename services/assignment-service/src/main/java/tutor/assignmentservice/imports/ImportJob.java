package tutor.assignmentservice.imports;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;

@Entity
class ImportJob {
    enum Status { PENDING, PROCESSING, COMPLETED, COMPLETED_WITH_ERRORS, FAILED }
    enum Trigger { MANUAL, SCHEDULED }

    @Id UUID id;
    int sourceId;
    UUID configId;
    UUID actorId;
    @Enumerated(EnumType.STRING) Trigger triggerType;
    @Enumerated(EnumType.STRING) Status status;
    @Column(columnDefinition = "jsonb")
    @ColumnTransformer(write = "cast(? as jsonb)")
    String snapshot;
    String commandKey;
    UUID retryOfJobId;
    int processedCount;
    int createdCount;
    int updatedCount;
    int skippedCount;
    int failedCount;
    UUID leaseToken;
    Instant leaseUntil;
    Instant createdAt;
    Instant startedAt;
    Instant finishedAt;
    String errorCode;

    protected ImportJob() {}

    void finish(Status terminal, String error, Instant now) {
        status = terminal;
        errorCode = error;
        finishedAt = now;
        leaseToken = null;
        leaseUntil = null;
    }
}
