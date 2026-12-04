package tutor.notificationservice;

import java.time.Duration;
import org.springframework.stereotype.Component;

import static tutor.notificationservice.EventNotificationStore.Outcome;

@Component
class EventDelivery {
    private final EventNotificationStore store;
    private final EmailDelivery email;
    private final TelegramDelivery telegram;

    EventDelivery(EventNotificationStore store, EmailDelivery email, TelegramDelivery telegram) {
        this.store = store;
        this.email = email;
        this.telegram = telegram;
    }

    boolean providerEnabled(EventNotificationStore.DeliveryClaim claim) {
        boolean enabled = claim.channel() == Channel.EMAIL ? email.enabled() : telegram.enabled();
        if (!enabled) store.finishDelivery(claim, Outcome.SKIPPED, null, "CHANNEL_PROVIDER_DISABLED", null);
        return enabled;
    }

    void send(EventNotificationStore.DeliveryClaim claim, EventMessage message) {
        var contact = store.startDelivery(claim);
        if (contact.isEmpty()) return;

        if (claim.channel() == Channel.EMAIL) {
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
}
