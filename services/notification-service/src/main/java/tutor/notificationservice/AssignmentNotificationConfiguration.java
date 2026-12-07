package tutor.notificationservice;

import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "notification.assignment.enabled", havingValue = "true")
@EnableConfigurationProperties(AssignmentEventsSettings.class)
class AssignmentNotificationConfiguration {
    @Bean
    AssignmentEvents assignmentEvents(ObjectMapper mapper) {
        return new AssignmentEvents(mapper);
    }

    @Bean
    AssignmentReminderAccess assignmentReminderAccess(AssignmentEventsSettings settings, Clock clock) {
        return new AssignmentReminderAccess(settings, clock);
    }

    @Bean
    NotificationEventConsumer assignmentEventConsumer(AssignmentEventsSettings settings, AssignmentEvents events,
                                                       EventNotificationStore store) {
        return new NotificationEventConsumer(settings.bootstrapServers(), settings.topic(), settings.groupId(),
                settings.offsetReset(), record -> events.record(store,
                events.decode(record.topic(), record.partition(), record.offset(), record.key(), record.value())));
    }

    @Bean
    AssignmentNotificationWorker assignmentNotificationWorker(EventNotificationStore store, AssignmentEvents events,
            AssignmentReminderAccess reminders, IdentityAccess identity, EventDelivery delivery, AssignmentEventsSettings settings,
            EmailSettings emailSettings, Clock clock) {
        return new AssignmentNotificationWorker(store, events, reminders, identity, delivery, settings, emailSettings, clock);
    }
}
