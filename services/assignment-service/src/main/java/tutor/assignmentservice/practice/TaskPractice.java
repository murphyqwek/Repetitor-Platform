package tutor.assignmentservice.practice;

import java.time.Clock;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tutor.assignmentservice.bank.TaskQueries;
import tutor.assignmentservice.common.error.ApiException;
import tutor.assignmentservice.security.CurrentUser;

@Service
class TaskPractice {
    private final TaskQueries tasks;
    private final StudentTaskSolutionRepository solutions;
    private final ObjectMapper json;
    private final Clock clock;

    TaskPractice(TaskQueries tasks, StudentTaskSolutionRepository solutions, ObjectMapper json, Clock clock) {
        this.tasks = tasks;
        this.solutions = solutions;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public TaskQueries.Grade submit(UUID task, UUID version, JsonNode answer, CurrentUser student) {
        var result = tasks.grade(task, version, answer, student);
        if (solutions.insert(student.id(), task, version, json.writeValueAsString(answer), result.score(),
                result.maximum(), clock.instant()) == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "TASK_ALREADY_SOLVED", "The response has already been submitted");
        }
        return result;
    }
}
