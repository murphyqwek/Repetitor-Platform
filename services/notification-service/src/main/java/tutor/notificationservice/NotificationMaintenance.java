package tutor.notificationservice;

import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class NotificationMaintenance {
    private final BindingChallengeRepository challenges;
    private final EventDeliveryRepository deliveries;
    private final NotificationInboxRepository inbox;
    private final EmailConfirmationQueue confirmations;
    private final EventNotificationStore events;
    private final Clock clock;
    private final Duration inboxRetention;

    NotificationMaintenance(BindingChallengeRepository challenges, EventDeliveryRepository deliveries,
                            NotificationInboxRepository inbox, EmailConfirmationQueue confirmations,
                            EventNotificationStore events, Clock clock,
                            @Value("${notification.inbox-retention-days}") int inboxRetentionDays) {
        this.challenges = challenges;
        this.deliveries = deliveries;
        this.inbox = inbox;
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
        challenges.deleteOld(now.minus(Duration.ofHours(24)));
        deliveries.deleteOld(now.minus(Duration.ofDays(30)));
        inbox.deleteOld(now.minus(inboxRetention));
    }
}
