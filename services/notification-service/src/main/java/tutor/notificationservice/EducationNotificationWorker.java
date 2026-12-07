package tutor.notificationservice;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;

import static tutor.notificationservice.EducationScheduleEvents.SOURCE;
import static tutor.notificationservice.EventNotificationStore.Outcome;

class EducationNotificationWorker {
    private final EventNotificationStore store;
    private final EducationScheduleEvents events;
    private final EducationScheduleAccess education;
    private final IdentityAccess identity;
    private final EventDelivery delivery;
    private final EducationEventsSettings settings;
    private final EmailSettings emailSettings;

    EducationNotificationWorker(EventNotificationStore store, EducationScheduleEvents events, EducationScheduleAccess education,
                                IdentityAccess identity, EventDelivery delivery,
                                EducationEventsSettings settings, EmailSettings emailSettings) {
        this.store = store;
        this.events = events;
        this.education = education;
        this.identity = identity;
        this.delivery = delivery;
        this.settings = settings;
        this.emailSettings = emailSettings;
    }

    @Scheduled(fixedDelay = 1000)
    void planDeliveries() {
        store.recoverExpired(SOURCE);
        for (int i = 0; i < 10; i++) {
            var claim = store.claimInbox(SOURCE);
            if (claim.isEmpty()) return;
            plan(claim.orElseThrow());
        }
    }

    @Scheduled(fixedDelay = 1000)
    void sendDeliveries() {
        for (int i = 0; i < 10; i++) {
            var claim = store.claimDelivery(SOURCE);
            if (claim.isEmpty()) return;
            deliver(claim.orElseThrow());
        }
    }

    void plan(EventNotificationStore.InboxClaim claim) {
        var event = events.readStored(claim.event());
        var recipients = new HashSet<UUID>();
        var visited = new HashSet<String>();
        String cursor = null;
        try {
            do {
                if (!store.renewInbox(claim)) return;
                var page = education.page(event.courseId(), cursor);
                recipients.addAll(identity.activeStudents(Set.copyOf(page.studentIds())));
                cursor = page.nextCursor();
                if (cursor != null && !visited.add(cursor)) throw NotificationProblem.unavailable();
            } while (cursor != null);
        } catch (NotificationProblem ex) {
            store.retryInbox(claim, claim.event().expiry());
            return;
        }
        store.finishInbox(claim, recipients, claim.event().expiry());
    }

    void deliver(EventNotificationStore.DeliveryClaim claim) {
        if (!delivery.providerEnabled(claim)) return;
        var event = events.readStored(claim.event());
        try {
            if (!education.isEnrolled(event.courseId(), claim.userId())
                    || !identity.activeStudents(Set.of(claim.userId())).contains(claim.userId())) {
                store.finishDelivery(claim, Outcome.SKIPPED, null, "RECIPIENT_INACTIVE", null);
                return;
            }
        } catch (NotificationProblem ex) {
            store.finishDelivery(claim, Outcome.RETRY, null, "RECIPIENTS_UNAVAILABLE", null);
            return;
        }
        delivery.send(claim, EventMessage.education(event, settings.displayZone(), emailSettings.publicBaseUrl()));
    }
}
