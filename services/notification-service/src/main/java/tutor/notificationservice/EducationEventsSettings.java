package tutor.notificationservice;

import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("notification.education")
record EducationEventsSettings(String url, String signingKey, String bootstrapServers, String topic,
                               String groupId, String offsetReset, ZoneId displayZone) {
    EducationEventsSettings {
        if (!"latest".equals(offsetReset) && !"earliest".equals(offsetReset)) {
            throw new IllegalArgumentException("NOTIFICATION_EDUCATION_OFFSET_RESET must be latest or earliest");
        }
    }

    @Override public String toString() {
        return "EducationEventsSettings[topic=" + topic + ", groupId=" + groupId + "]";
    }
}
