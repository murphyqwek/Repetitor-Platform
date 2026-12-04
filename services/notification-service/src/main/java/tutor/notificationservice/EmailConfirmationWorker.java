package tutor.notificationservice;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
class EmailConfirmationWorker {
    private static final Logger LOG = LoggerFactory.getLogger(EmailConfirmationWorker.class);
    private final EmailConfirmationQueue queue;
    private final EmailDelivery delivery;
    private final BindingSecrets secrets;
    private final EmailSettings settings;

    EmailConfirmationWorker(EmailConfirmationQueue queue, EmailDelivery delivery, BindingSecrets secrets, EmailSettings settings) {
        this.queue = queue;
        this.delivery = delivery;
        this.secrets = secrets;
        this.settings = settings;
    }

    void poll() {
        if (!delivery.enabled()) {
            return;
        }
        queue.recoverExpired();
        for (int item = 0; item < 10; item++) {
            var claim = queue.claim();
            if (claim.isEmpty()) {
                break;
            }
            var job = claim.get();
            try {
                queue.start(job).ifPresent(prepared -> send(job, prepared));
            } catch (RuntimeException ex) {
                LOG.warn("Email confirmation worker interrupted deliveryId={} errorType={}", job.id(),
                        ex.getClass().getSimpleName());
            }
        }
    }

    private void send(EmailConfirmationQueue.Claim claim, EmailConfirmationQueue.Prepared prepared) {
        String token;
        try {
            token = secrets.decryptForDelivery(claim.id(), prepared.sealedToken());
        } catch (IllegalStateException ex) {
            var failed = new EmailDelivery.Result(EmailDelivery.Outcome.FAILED, null, "EMAIL_TOKEN_UNAVAILABLE", null);
            queue.finish(claim, prepared.attempt(), failed);
            LOG.warn("Email confirmation deliveryId={} outcome={} reason={}", claim.id(), failed.outcome(), failed.errorCode());
            return;
        }
        var message = EmailTemplates.confirmation(settings, prepared.recipient(), token);
        var result = delivery.send(claim.id(), message);
        queue.finish(claim, prepared.attempt(), result);
        LOG.info("Email confirmation deliveryId={} outcome={} reason={}", claim.id(), result.outcome(), result.errorCode());
    }
}
