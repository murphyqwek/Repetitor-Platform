package tutor.assignmentservice.analytics;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import java.io.Serializable;
import java.time.LocalDate;
import java.util.UUID;

@Entity
class StudentActivityDay {
    @Embeddable
    record Key(UUID studentId, LocalDate day) implements Serializable {}

    @EmbeddedId Key id;
    int visits;
    long activeMillis;

    protected StudentActivityDay() {}

    StudentActivityDay(Key id) {
        this.id = id;
    }
}
