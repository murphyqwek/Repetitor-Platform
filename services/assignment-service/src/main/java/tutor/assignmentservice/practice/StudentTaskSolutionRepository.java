package tutor.assignmentservice.practice;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface StudentTaskSolutionRepository extends Repository<StudentTaskSolution, StudentTaskSolution.Key> {
    @Modifying
    @Query(value = """
            insert into student_task_solution (student_id, task_id, task_version_id, answer, score, max_score, submitted_at)
            values (:student, :task, :version, cast(:answer as jsonb), :score, :maximum, :now)
            on conflict (student_id, task_id) do nothing
            """, nativeQuery = true)
    int insert(UUID student, UUID task, UUID version, String answer, int score, int maximum, Instant now);
}
