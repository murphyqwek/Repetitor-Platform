package tutor.assignmentservice.outbox;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface AssignmentOutboxRepository extends JpaRepository<AssignmentOutboxEvent, UUID> {
    @Query(value = """
            select event.* from assignment_outbox_event event
            where event.published_at is null and event.available_at <= :now
              and not exists (
                  select 1 from assignment_outbox_event earlier
                  where earlier.aggregate_id=event.aggregate_id and earlier.aggregate_sequence<event.aggregate_sequence
                    and earlier.published_at is null
              )
            order by event.available_at, event.id limit 1 for update of event skip locked
            """, nativeQuery = true)
    Optional<AssignmentOutboxEvent> nextReady(Instant now);
}
