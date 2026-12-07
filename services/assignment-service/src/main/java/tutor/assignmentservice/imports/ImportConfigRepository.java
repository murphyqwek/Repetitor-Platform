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

interface ImportConfigRepository extends JpaRepository<ImportConfig, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ImportConfig> findByIdAndDeletedAtIsNull(UUID id);

    @Query("""
            select c from ImportConfig c where c.deletedAt is null
              and c.sourceId not in (select s.id from ImportSource s where s.code = 'FIPI')
              and (:sourceId is null or c.sourceId = :sourceId)
              and (:enabled is null or c.enabled = :enabled)
              and (c.createdAt < :time or c.createdAt = :time and c.id < :id)
            order by c.createdAt desc, c.id desc
            """)
    List<ImportConfig> list(Integer sourceId, Boolean enabled, Instant time, UUID id, Pageable page);

    @Query(value = """
            select c.* from import_config c join import_source s on s.id = c.source_id
            where c.enabled and s.enabled and c.deleted_at is null and c.next_run_at <= :now
            order by c.next_run_at, c.id limit 1 for update of c skip locked
            """, nativeQuery = true)
    Optional<ImportConfig> nextDue(Instant now);
}
