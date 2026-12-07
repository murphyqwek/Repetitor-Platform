package tutor.assignmentservice.analytics;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface StudentTaskActivityRepository extends Repository<StudentTaskActivity, StudentTaskActivity.Key> {
    @Modifying
    @Query(value = """
            INSERT INTO student_task_activity (student_id, task_id, task_version_id, started_at, last_seen_at)
            VALUES (:studentId, :taskId, :versionId, :now, :now)
            ON CONFLICT (student_id, task_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(UUID studentId, UUID taskId, UUID versionId, Instant now);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select activity from StudentTaskActivity activity where activity.id = :id")
    Optional<StudentTaskActivity> lockById(StudentTaskActivity.Key id);
}
