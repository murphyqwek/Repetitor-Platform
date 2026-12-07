package tutor.assignmentservice.practice;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
class StudentTaskSolution {
    @Embeddable
    record Key(UUID studentId, UUID taskId) implements Serializable {}

    @EmbeddedId Key id;
    UUID taskVersionId;
    @Column(columnDefinition = "jsonb") String answer;
    int score;
    int maxScore;
    Instant submittedAt;

    protected StudentTaskSolution() {}
}
