package tutor.notificationservice;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "notification.email-provider", havingValue = "brevo")
@EnableScheduling
class EmailConfirmationScheduling {
    private final EmailConfirmationWorker worker;

    EmailConfirmationScheduling(EmailConfirmationWorker worker) {
        this.worker = worker;
    }

    @Scheduled(fixedDelay = 1000)
    void deliverPendingConfirmations() {
        worker.poll();
    }
}
