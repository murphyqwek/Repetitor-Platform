package tutor.assignmentservice.imports;

import java.util.concurrent.CancellationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import tutor.assignmentservice.common.error.ApiException;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "assignment.imports.worker-enabled", matchIfMissing = true)
@Slf4j
class ImportWorker {
    private final ImportJobs jobs;
    private final ImportExecution execution;
    private final ImportCandidate candidates;
    private final Math100Imports math100;

    ImportWorker(ImportJobs jobs, ImportExecution execution, ImportCandidate candidates, Math100Imports math100) {
        this.jobs = jobs;
        this.execution = execution;
        this.candidates = candidates;
        this.math100 = math100;
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler importTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("task-import-");
        return scheduler;
    }

    @Scheduled(fixedDelay = 1500, scheduler = "importTaskScheduler")
    void tick() {
        execution.recoverExpired();
        for (int i = 0; i < 10 && jobs.scheduleOne(); i++) {
            // Each due configuration advances once.
        }
        execution.claim().ifPresent(claim -> {
            if (claim.math100Request() == null) process(claim);
            else fetchMath100(claim);
        });
    }

    private void fetchMath100(ImportExecution.Claim claim) {
        try {
            var topic = claim.math100Request().path("math100Topic");
            var items = math100.fetch(topic.isString() ? topic.asString() : null, () -> {
                if (!execution.renew(claim)) throw new CancellationException();
            });
            execution.stage(claim, items).ifPresent(this::process);
        } catch (CancellationException ignored) {
            // A worker that lost the lease must stop fetching.
        } catch (ApiException ex) {
            execution.fail(claim, ex.code(), ex.getMessage());
        } catch (RuntimeException ex) {
            log.warn("Math100 import job {} could not be prepared ({})", claim.id(), ex.getClass().getSimpleName());
            execution.fail(claim, "MATH100_IMPORT_FAILED", "Could not prepare Math100 tasks");
        }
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
