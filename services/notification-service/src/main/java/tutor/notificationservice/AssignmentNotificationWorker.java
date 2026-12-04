package tutor.notificationservice;

import java.time.Clock;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;

import static tutor.notificationservice.AssignmentEvents.SOURCE;
import static tutor.notificationservice.EventNotificationStore.Outcome;

class AssignmentNotificationWorker {
    private final EventNotificationStore store;
    private final AssignmentEvents events;
    private final AssignmentReminderAccess reminders;
    private final IdentityAccess identity;
    private final EventDelivery delivery;
    private final AssignmentEventsSettings settings;
    private final EmailSettings emailSettings;
    private final Clock clock;

    AssignmentNotificationWorker(EventNotificationStore store, AssignmentEvents events, AssignmentReminderAccess reminders,
                                 IdentityAccess identity, EventDelivery delivery, AssignmentEventsSettings settings,
                                 EmailSettings emailSettings, Clock clock) {
        this.store = store;
        this.events = events;
        this.reminders = reminders;
        this.identity = identity;
        this.delivery = delivery;
        this.settings = settings;
        this.emailSettings = emailSettings;
        this.clock = clock;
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
        var cutoff = event.retryUntil();
        if (!cutoff.isAfter(clock.instant())) {
            store.finishInbox(claim, Set.of(), cutoff);
            return;
        }
        try {
            var recipients = recipients(claim, event.recipient());
            if (recipients.isEmpty()) return;
            var users = recipients.orElseThrow();
            var validity = event.reminder() == null || users.isEmpty() ? null : reminders.validity(event.reminder().request());
            var expires = event.expiresAt(clock.instant(), validity);
            store.finishInbox(claim, expires.isPresent() ? users : Set.of(), expires.orElse(cutoff));
        } catch (NotificationProblem ex) {
            store.retryInbox(claim, cutoff);
        }
    }

    private Optional<Set<UUID>> recipients(EventNotificationStore.InboxClaim claim, AssignmentEvents.Recipient recipient) {
        if (recipient.userId() != null) {
            return Optional.of(identity.activeUsers(Set.of(recipient.userId()), recipient.role().name()));
        }
        var users = new HashSet<UUID>();
        var cursors = new HashSet<UUID>();
        UUID cursor = null;
        do {
            if (!store.renewInbox(claim)) return Optional.empty();
            var page = identity.activeAdministrators(cursor);
            users.addAll(page.userIds());
            cursor = page.nextCursor();
            if (cursor != null && !cursors.add(cursor)) throw NotificationProblem.unavailable();
        } while (cursor != null);
        return Optional.of(users);
    }

    void deliver(EventNotificationStore.DeliveryClaim claim) {
        if (!delivery.providerEnabled(claim)) return;
        var event = events.readStored(claim.event());
        var deadline = event.deadline();
        try {
            var recipient = event.recipient();
            if ((recipient.userId() != null && !recipient.userId().equals(claim.userId()))
                    || !identity.activeUsers(Set.of(claim.userId()), recipient.role().name()).contains(claim.userId())) {
                store.finishDelivery(claim, Outcome.SKIPPED, null, "RECIPIENT_INACTIVE", null);
                return;
            }
            if (event.reminder() != null) {
                var validity = reminders.validity(event.reminder().request());
                var expires = event.expiresAt(clock.instant(), validity);
                if (expires.isEmpty()) {
                    store.finishDelivery(claim, Outcome.SKIPPED, null, "REMINDER_INACTIVE", null);
                    return;
                }
                if (expires.orElseThrow().isBefore(claim.expiresAt())) claim = claim.endingAt(expires.orElseThrow());
                if (validity.effectiveDeadlineAt().isBefore(deadline)) deadline = validity.effectiveDeadlineAt();
            }
        } catch (NotificationProblem ex) {
            store.finishDelivery(claim, Outcome.RETRY, null, "ASSIGNMENT_DEPENDENCY_UNAVAILABLE", null);
            return;
        }
        delivery.send(claim, EventMessage.assignment(event, deadline, settings.displayZone(), emailSettings.publicBaseUrl()));
    }
}
