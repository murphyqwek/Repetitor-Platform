package tutor.notificationservice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class TelegramConfirmationLimitTest {
    @Test
    void throttlesTheAuthenticatedBotUntilTheCurrentWindowExpires() {
        var clock = new TestClock();
        var limit = new TelegramConfirmationLimit(clock);
        for (int attempt = 0; attempt < 120; attempt++) {
            limit.take();
        }
        clock.now = clock.now.plusMillis(59_500);
        var problem = assertThrows(NotificationProblem.class, limit::take);
        assertEquals(429, problem.status.value());
        assertEquals("TELEGRAM_BINDING_RATE_LIMIT", problem.code);
        assertEquals(1, problem.retryAfter);
        clock.now = clock.now.plusMillis(500);
        limit.take();
    }

    private static class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-03T10:00:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
