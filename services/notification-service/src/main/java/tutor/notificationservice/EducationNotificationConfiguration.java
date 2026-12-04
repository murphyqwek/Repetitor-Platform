package tutor.notificationservice;

import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "notification.education.enabled", havingValue = "true")
@EnableConfigurationProperties(EducationEventsSettings.class)
@EnableScheduling
class EducationNotificationConfiguration {
    @Bean
    EducationScheduleAccess educationScheduleAccess(EducationEventsSettings settings, Clock clock) {
        return new EducationScheduleAccess(settings, clock);
    }

    @Bean
    EducationEventConsumer educationEventConsumer(EducationEventsSettings settings, EducationScheduleEvents events,
                                                 EducationNotificationStore store) {
        return new EducationEventConsumer(settings, events, store);
    }

    @Bean
    EducationNotificationWorker educationNotificationWorker(EducationNotificationStore store,
            EducationScheduleAccess education, IdentityAccess identity, EmailDelivery email, TelegramDelivery telegram,
            EducationEventsSettings settings, EmailSettings emailSettings) {
        return new EducationNotificationWorker(store, education, identity, email, telegram, settings, emailSettings);
    }
}
