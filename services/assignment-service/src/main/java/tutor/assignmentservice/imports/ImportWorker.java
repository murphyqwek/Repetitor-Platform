package tutor.assignmentservice.imports;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import tutor.assignmentservice.common.error.ApiException;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "assignment.imports.worker-enabled", matchIfMissing = true)
@Slf4j
class ImportWorker {
    private final ImportJobs jobs;
    private final ImportExecution execution;
    private final ImportCandidate candidates;

    ImportWorker(ImportJobs jobs, ImportExecution execution, ImportCandidate candidates) {
        this.jobs = jobs;
        this.execution = execution;
        this.candidates = candidates;
    }

    @Scheduled(fixedDelay = 1500)
    void tick() {
        execution.recoverExpired();
        for (int i = 0; i < 10 && jobs.scheduleOne(); i++) {
            // Each due configuration advances once.
        }
        execution.claim().ifPresent(this::process);
    }

    private void process(ImportExecution.Claim claim) {
        for (int index = 0; index < claim.items().size(); index++) {
            var item = claim.items().get(index);
            try {
                if (!execution.apply(claim, index, candidates.read(item))) return;
            } catch (ApiException ex) {
                if (!execution.reject(claim, index, ImportCandidate.externalKey(item), ex.code(), ex.getMessage())) return;
            } catch (RuntimeException ex) {
                log.warn("Import job {} item {} failed ({})", claim.id(), index, ex.getClass().getSimpleName());
                if (!execution.reject(claim, index, ImportCandidate.externalKey(item),
                        "TASK_WRITE_FAILED", "Could not save this task")) return;
            }
        }
    }
}
