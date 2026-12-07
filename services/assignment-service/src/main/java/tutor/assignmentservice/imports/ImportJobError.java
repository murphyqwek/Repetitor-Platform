package tutor.assignmentservice.imports;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;

@Entity
class ImportJobError {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    UUID jobId;
    String externalKey;
    String errorCode;
    String message;
    Instant createdAt;

    protected ImportJobError() {}

    ImportJobError(UUID jobId, String externalKey, String errorCode, String message, Instant createdAt) {
        this.jobId = jobId;
        this.externalKey = externalKey;
        this.errorCode = errorCode;
        this.message = message;
        this.createdAt = createdAt;
    }
}
