package tutor.notificationservice;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class TelegramConfirmationLimit {
    private final Clock clock;
    private Instant resetAt = Instant.MIN;
    private int attempts;

    TelegramConfirmationLimit(Clock clock) {
        this.clock = clock;
    }

    synchronized void take() {
        Instant now = clock.instant();
        if (!now.isBefore(resetAt)) {
            resetAt = now.plusSeconds(60);
            attempts = 0;
        }
        if (attempts >= 120) {
            Duration remaining = Duration.between(now, resetAt);
            long seconds = remaining.getSeconds() + (remaining.getNano() == 0 ? 0 : 1);
            throw new NotificationProblem(HttpStatus.TOO_MANY_REQUESTS, "TELEGRAM_BINDING_RATE_LIMIT",
                    resetAt, seconds);
        }
        attempts++;
    }
}
