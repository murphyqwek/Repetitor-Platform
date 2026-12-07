package tutor.assignmentservice.outbox;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface AssignmentOutboxRepository extends JpaRepository<AssignmentOutboxEvent, UUID> {
    @Query(value = """
            select * from assignment_outbox_event
            where published_at is null and available_at <= :now
            order by available_at, id limit 1 for update skip locked
            """, nativeQuery = true)
    Optional<AssignmentOutboxEvent> nextReady(Instant now);
}
