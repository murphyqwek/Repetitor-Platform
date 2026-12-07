package tutor.assignmentservice.analytics;

import java.time.Duration;
import java.time.Instant;

final class ActivityWindow {
    static final int MAX_SAMPLE_MILLIS = 15_000;
    private static final Duration VISIT_GAP = Duration.ofMinutes(30);
    private static final Duration SAMPLE_GAP = Duration.ofSeconds(30);

    private ActivityWindow() {}

    static boolean newVisit(Instant previous, Instant now) {
        return previous == null || !now.isBefore(previous.plus(VISIT_GAP));
    }

    static long activeMillis(Instant previous, Instant now, int reportedMillis) {
        if (previous == null || !now.isAfter(previous) || now.isAfter(previous.plus(SAMPLE_GAP))) {
            return 0;
        }
        return Math.min(reportedMillis, Duration.between(previous, now).toMillis());
    }
}
