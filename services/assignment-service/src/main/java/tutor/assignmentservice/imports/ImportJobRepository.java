package tutor.assignmentservice.imports;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface ImportJobRepository extends JpaRepository<ImportJob, UUID> {
    Optional<ImportJob> findByCommandKey(String key);
    boolean existsBySourceIdAndStatusIn(int sourceId, List<ImportJob.Status> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from ImportJob j where j.id = :id")
    Optional<ImportJob> lock(UUID id);

    @Query(value = """
            select * from import_job where status = 'PENDING'
            order by created_at, id limit 1 for update skip locked
            """, nativeQuery = true)
    Optional<ImportJob> nextPending();

    @Query(value = """
            select * from import_job where status = 'PROCESSING' and lease_until <= :now
            order by lease_until, id limit 20 for update skip locked
            """, nativeQuery = true)
    List<ImportJob> expired(Instant now);

    @Query("""
            select j from ImportJob j where j.sourceId in (select s.id from ImportSource s where s.code <> 'DEMO')
              and (:sourceId is null or j.sourceId = :sourceId)
              and (:configId is null or j.configId = :configId)
              and (:status is null or j.status = :status) and (:trigger is null or j.triggerType = :trigger)
              and j.createdAt >= :from and j.createdAt < :to
              and (j.createdAt < :time or j.createdAt = :time and j.id < :id)
            order by j.createdAt desc, j.id desc
            """)
    List<ImportJob> history(Integer sourceId, UUID configId, ImportJob.Status status, ImportJob.Trigger trigger,
                            Instant from, Instant to, Instant time, UUID id, Pageable page);
}
