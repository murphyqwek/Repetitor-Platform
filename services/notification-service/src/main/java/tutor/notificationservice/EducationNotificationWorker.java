package tutor.notificationservice;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;

import static tutor.notificationservice.EducationNotificationStore.Outcome;

class EducationNotificationWorker {
    private final EducationNotificationStore store;
    private final EducationScheduleAccess education;
    private final IdentityAccess identity;
    private final EmailDelivery email;
    private final TelegramDelivery telegram;
    private final EducationEventsSettings settings;
    private final EmailSettings emailSettings;

    EducationNotificationWorker(EducationNotificationStore store, EducationScheduleAccess education,
                                IdentityAccess identity, EmailDelivery email, TelegramDelivery telegram,
                                EducationEventsSettings settings, EmailSettings emailSettings) {
        this.store = store;
        this.education = education;
        this.identity = identity;
        this.email = email;
        this.telegram = telegram;
        this.settings = settings;
        this.emailSettings = emailSettings;
    }

    @Scheduled(fixedDelay = 1000)
    void planDeliveries() {
        store.recoverExpired();
        for (int i = 0; i < 10; i++) {
            var claim = store.claimInbox();
            if (claim.isEmpty()) return;
            plan(claim.orElseThrow());
        }
    }

    @Scheduled(fixedDelay = 1000)
    void sendDeliveries() {
        for (int i = 0; i < 10; i++) {
            var claim = store.claimDelivery();
            if (claim.isEmpty()) return;
            deliver(claim.orElseThrow());
        }
    }

    void plan(EducationNotificationStore.InboxClaim claim) {
        var recipients = new HashSet<UUID>();
        var visited = new HashSet<String>();
        String cursor = null;
        try {
            do {
                if (!store.renewInbox(claim)) return;
                var page = education.page(claim.event().courseId(), cursor);
                recipients.addAll(identity.activeStudents(Set.copyOf(page.studentIds())));
                cursor = page.nextCursor();
                if (cursor != null && !visited.add(cursor)) throw NotificationProblem.unavailable();
            } while (cursor != null);
        } catch (NotificationProblem ex) {
            store.retryInbox(claim);
            return;
        }
        store.finishInbox(claim, recipients);
    }

    void deliver(EducationNotificationStore.DeliveryClaim claim) {
        boolean emailChannel = claim.channel() == Channel.EMAIL;
        if (!(emailChannel ? email.enabled() : telegram.enabled())) {
            skip(claim, "CHANNEL_PROVIDER_DISABLED");
            return;
        }
        try {
            if (!education.isEnrolled(claim.event().courseId(), claim.userId())
                    || !identity.activeStudents(Set.of(claim.userId())).contains(claim.userId())) {
                skip(claim, "RECIPIENT_INACTIVE");
                return;
            }
        } catch (NotificationProblem ex) {
            store.finishDelivery(claim, Outcome.RETRY, null, "RECIPIENTS_UNAVAILABLE", null);
            return;
        }
        var message = EducationMessage.from(claim.event(), settings.displayZone(), emailSettings.publicBaseUrl());
        var contact = store.startDelivery(claim);
        if (contact.isEmpty()) return;

        if (emailChannel) {
            var result = email.send(claim.id(), message.email(contact.orElseThrow().email()));
            store.finishDelivery(claim, Outcome.valueOf(result.outcome().name()), result.providerMessageId(),
                    result.errorCode(), result.retryAfter());
        } else {
            var result = telegram.send(claim.id(), contact.orElseThrow().chatId(), message.text());
            Duration wait = result.retryAfterSeconds() == null ? null : Duration.ofSeconds(result.retryAfterSeconds());
            store.finishDelivery(claim, Outcome.valueOf(result.outcome().name()), result.providerMessageId(),
                    result.errorCode(), wait);
        }
    }

    private void skip(EducationNotificationStore.DeliveryClaim claim, String code) {
        store.finishDelivery(claim, Outcome.SKIPPED, null, code, null);
    }
}
