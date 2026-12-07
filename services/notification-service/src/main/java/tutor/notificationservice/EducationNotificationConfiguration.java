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
    NotificationEventConsumer educationEventConsumer(EducationEventsSettings settings, EducationScheduleEvents events,
                                                      EventNotificationStore store) {
        return new NotificationEventConsumer(settings.bootstrapServers(), settings.topic(), settings.groupId(),
                settings.offsetReset(), record -> events.record(store,
                events.decode(record.topic(), record.partition(), record.offset(), record.key(), record.value())));
    }

    @Bean
    EducationNotificationWorker educationNotificationWorker(EventNotificationStore store,
            EducationScheduleEvents events, EducationScheduleAccess education, IdentityAccess identity, EventDelivery delivery,
            EducationEventsSettings settings, EmailSettings emailSettings) {
        return new EducationNotificationWorker(store, events, education, identity, delivery, settings, emailSettings);
    }
}
