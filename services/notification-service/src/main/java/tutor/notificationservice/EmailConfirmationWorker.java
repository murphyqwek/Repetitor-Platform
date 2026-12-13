package tutor.notificationservice;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@RequiredArgsConstructor
class EmailConfirmationWorker {
    private final EmailConfirmationQueue queue;
    private final EmailDelivery delivery;
    private final BindingSecrets secrets;
    private final EmailSettings settings;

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
                log.warn("Email confirmation worker interrupted deliveryId={} errorType={}", job.id(),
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
            log.warn("Email confirmation deliveryId={} outcome={} reason={}", claim.id(), failed.outcome(), failed.errorCode());
            return;
        }
        var message = EmailTemplates.confirmation(settings, prepared.recipient(), token);
        var result = delivery.send(claim.id(), message);
        queue.finish(claim, prepared.attempt(), result);
        log.info("Email confirmation deliveryId={} outcome={} reason={}", claim.id(), result.outcome(), result.errorCode());
    }
}
