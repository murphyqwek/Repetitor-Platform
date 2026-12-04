package tutor.notificationservice;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("notification.email")
record EmailSettings(URI publicBaseUrl, String brevoApiKey, String senderEmail, String senderName) {
    EmailSettings {
        if (publicBaseUrl == null || publicBaseUrl.getHost() == null
                || !("http".equals(publicBaseUrl.getScheme()) || "https".equals(publicBaseUrl.getScheme()))
                || publicBaseUrl.getUserInfo() != null || publicBaseUrl.getQuery() != null
                || publicBaseUrl.getFragment() != null || publicBaseUrl.getPort() == 0
                || publicBaseUrl.getPort() > 65_535
                || !("".equals(publicBaseUrl.getPath()) || "/".equals(publicBaseUrl.getPath()))) {
            throw new IllegalArgumentException("NOTIFICATION_PUBLIC_BASE_URL must be an HTTP(S) origin");
        }
    }

    void requireBrevoCredentials() {
        if (brevoApiKey.isBlank() || !brevoApiKey.equals(brevoApiKey.strip())
                || brevoApiKey.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("BREVO_API_KEY must contain a valid API key");
        }
        if (!senderEmail.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") || senderEmail.length() > 254) {
            throw new IllegalArgumentException("BREVO_SENDER_EMAIL must contain the verified sender address");
        }
    }

    @Override public String toString() {
        return "EmailSettings[publicBaseUrl=" + publicBaseUrl + "]";
    }
}
