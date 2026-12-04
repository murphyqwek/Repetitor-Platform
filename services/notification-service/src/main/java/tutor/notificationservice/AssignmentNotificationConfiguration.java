package tutor.notificationservice;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "notification.assignment.enabled", havingValue = "true")
class AssignmentNotificationConfiguration {
    private static final Logger LOG = LoggerFactory.getLogger(AssignmentNotificationConfiguration.class);

    @Bean
    ApplicationRunner reportAssignmentSubscriptionUnavailable() {
        return args -> LOG.warn("Assignment notification subscription is unavailable until the publisher, "
                + "reminder validity API and active administrator API are integrated");
    }
}
