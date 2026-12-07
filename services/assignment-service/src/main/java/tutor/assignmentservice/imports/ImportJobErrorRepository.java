package tutor.assignmentservice.imports;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface ImportJobErrorRepository extends JpaRepository<ImportJobError, Long> {
    List<ImportJobError> findByJobIdAndIdGreaterThanOrderById(UUID jobId, long id, Pageable page);
}
