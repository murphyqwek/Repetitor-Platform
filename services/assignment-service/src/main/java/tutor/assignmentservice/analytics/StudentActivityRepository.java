package tutor.assignmentservice.analytics;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface StudentActivityRepository extends Repository<StudentActivity, UUID> {
    @Modifying
    @Query(value = """
            INSERT INTO student_activity (student_id) VALUES (:studentId)
            ON CONFLICT (student_id) DO NOTHING
            """, nativeQuery = true)
    void ensureExists(UUID studentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<StudentActivity> findByStudentId(UUID studentId);
}
