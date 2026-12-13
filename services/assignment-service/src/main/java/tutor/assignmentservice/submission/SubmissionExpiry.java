package tutor.assignmentservice.submission;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class SubmissionExpiry {
    private final HomeworkSubmissions submissions;

    @Scheduled(fixedDelayString = "${assignment.submissions.expiry-delay-ms:15000}", initialDelay = 15000)
    void expire() {
        for (int i = 0; i < 100; i++) {
            if (!submissions.expireOne()) return;
        }
    }
}
