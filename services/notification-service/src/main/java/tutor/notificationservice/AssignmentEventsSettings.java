package tutor.notificationservice;

import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("notification.assignment")
record AssignmentEventsSettings(String url, String signingKey, String bootstrapServers, String topic,
                                String groupId, String offsetReset, ZoneId displayZone) {
    AssignmentEventsSettings {
        if (!"latest".equals(offsetReset) && !"earliest".equals(offsetReset)) {
            throw new IllegalArgumentException("NOTIFICATION_ASSIGNMENT_OFFSET_RESET must be latest or earliest");
        }
    }

    @Override public String toString() {
        return "AssignmentEventsSettings[topic=" + topic + ", groupId=" + groupId + "]";
    }
}
