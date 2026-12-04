package tutor.notificationservice;

import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

final class NotificationProblem extends RuntimeException {
    final HttpStatus status;
    final String code;
    final Instant nextRequestAt;
    final long retryAfter;

    NotificationProblem(HttpStatus status, String code) {
        this(status, code, null, 0);
    }

    NotificationProblem(HttpStatus status, String code, Instant nextRequestAt, long retryAfter) {
        super(code);
        this.status = status;
        this.code = code;
        this.nextRequestAt = nextRequestAt;
        this.retryAfter = retryAfter;
    }

    ProblemDetail body() {
        var problem = ProblemDetail.forStatus(status);
        problem.setProperty("code", code);
        if (nextRequestAt != null) {
            problem.setProperty("nextRequestAt", nextRequestAt);
        }
        return problem;
    }

    static NotificationProblem invalid() {
        return new NotificationProblem(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR");
    }

    static NotificationProblem unavailable() {
        return new NotificationProblem(HttpStatus.SERVICE_UNAVAILABLE, "CHANNEL_TEMPORARILY_UNAVAILABLE");
    }

    static NotificationProblem invalidBinding() {
        return new NotificationProblem(HttpStatus.GONE, "BINDING_UNAVAILABLE");
    }
}
