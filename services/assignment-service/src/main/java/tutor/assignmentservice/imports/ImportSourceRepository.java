package tutor.assignmentservice.imports;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface ImportSourceRepository extends JpaRepository<ImportSource, Integer> {
    List<ImportSource> findAllByOrderById();
    Optional<ImportSource> findByCode(String code);

    @Query(value = "select exists(select 1 from subject where id = :id)", nativeQuery = true)
    boolean subjectExists(int id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ImportSource s where s.id = :id")
    Optional<ImportSource> lock(int id);
}
