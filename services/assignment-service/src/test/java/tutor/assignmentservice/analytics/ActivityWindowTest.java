package tutor.assignmentservice.analytics;

import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityWindowTest {
    private static final Instant START = Instant.parse("2026-12-07T08:00:00Z");

    @Test
    void countsANewVisitAfterThirtyMinutes() {
        assertThat(ActivityWindow.newVisit(null, START)).isTrue();
        assertThat(ActivityWindow.newVisit(START, START.plusSeconds(1799))).isFalse();
        assertThat(ActivityWindow.newVisit(START, START.plusSeconds(1800))).isTrue();
    }

    @Test
    void clipsOverlappingSamplesAndIgnoresLongGaps() {
        assertThat(ActivityWindow.activeMillis(null, START, 10_000)).isZero();
        assertThat(ActivityWindow.activeMillis(START, START, 10_000)).isZero();
        assertThat(ActivityWindow.activeMillis(START, START.plusSeconds(2), 10_000)).isEqualTo(2_000);
        assertThat(ActivityWindow.activeMillis(START, START.plusSeconds(12), 10_000)).isEqualTo(10_000);
        assertThat(ActivityWindow.activeMillis(START, START.plusSeconds(31), 10_000)).isZero();
    }
}
