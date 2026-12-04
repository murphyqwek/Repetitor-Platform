package tutor.notificationservice;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class NotificationMaintenance {
    private final JdbcClient jdbc;
    private final EmailConfirmationQueue confirmations;
    private final EventNotificationStore events;
    private final Clock clock;
    private final Duration inboxRetention;

    NotificationMaintenance(JdbcClient jdbc, EmailConfirmationQueue confirmations, EventNotificationStore events,
                            Clock clock, @Value("${notification.inbox-retention-days}") int inboxRetentionDays) {
        this.jdbc = jdbc;
        this.confirmations = confirmations;
        this.events = events;
        this.clock = clock;
        if (inboxRetentionDays < 30) {
            throw new IllegalArgumentException("NOTIFICATION_INBOX_RETENTION_DAYS must be at least 30");
        }
        this.inboxRetention = Duration.ofDays(inboxRetentionDays);
    }

    @Scheduled(initialDelay = 300_000, fixedDelay = 300_000)
    void sweep() {
        confirmations.recoverExpired();
        events.recoverExpired(EducationScheduleEvents.SOURCE);
        events.recoverExpired(AssignmentEvents.SOURCE);
        var now = clock.instant();
        jdbc.sql("""
                WITH expired AS (
                    SELECT c.id FROM binding_challenge c
                    WHERE coalesce(c.consumed_at, c.expires_at) <= :cutoff
                        AND NOT EXISTS (
                            SELECT 1 FROM notification_delivery d WHERE d.challenge_id = c.id
                                AND d.status IN ('PENDING','PROCESSING','RETRY')
                        )
                    ORDER BY coalesce(c.consumed_at, c.expires_at), c.id
                    LIMIT 500 FOR UPDATE OF c SKIP LOCKED
                )
                DELETE FROM binding_challenge c USING expired WHERE c.id = expired.id
                """).param("cutoff", now.minus(Duration.ofHours(24)).atOffset(ZoneOffset.UTC)).update();
        jdbc.sql("""
                WITH expired AS (
                    SELECT id FROM notification_delivery
                    WHERE updated_at <= :cutoff AND status IN ('ACCEPTED','SKIPPED','FAILED','UNKNOWN')
                    ORDER BY updated_at, id LIMIT 500 FOR UPDATE SKIP LOCKED
                )
                DELETE FROM notification_delivery d USING expired WHERE d.id = expired.id
                """).param("cutoff", now.minus(Duration.ofDays(30)).atOffset(ZoneOffset.UTC)).update();
        jdbc.sql("""
                WITH expired AS (
                    SELECT i.source, i.event_id FROM notification_inbox i
                    WHERE i.received_at <= :cutoff AND i.status IN ('PROCESSED','REJECTED')
                        AND NOT EXISTS (
                            SELECT 1 FROM notification_delivery d WHERE d.source = i.source AND d.event_id = i.event_id
                        )
                    ORDER BY i.received_at, i.source, i.event_id LIMIT 500 FOR UPDATE OF i SKIP LOCKED
                )
                DELETE FROM notification_inbox i USING expired
                WHERE i.source = expired.source AND i.event_id = expired.event_id
                """).param("cutoff", now.minus(inboxRetention).atOffset(ZoneOffset.UTC)).update();
    }
}
