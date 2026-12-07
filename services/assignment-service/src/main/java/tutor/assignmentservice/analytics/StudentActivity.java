package tutor.assignmentservice.analytics;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;

@Entity
class StudentActivity {
    @Id UUID studentId;
    Instant lastSeenAt;

    protected StudentActivity() {}
}
