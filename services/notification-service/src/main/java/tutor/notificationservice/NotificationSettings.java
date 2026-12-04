package tutor.notificationservice;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;

@ConfigurationProperties("notification")
record NotificationSettings(String jwtIssuer, Resource jwtPublicKeyLocation, String identityUrl,
                            String identitySigningKey, String botSigningKey, String challengeHmacKey,
                            String emailTokenEncryptionKey, ProviderMode emailProvider,
                            ProviderMode telegramProvider, String telegramBotUsername,
                            URI telegramBotUrl, String javaToBotSigningKey) {
    enum ProviderMode { DISABLED, FAKE, BOT, BREVO }

    NotificationSettings {
        if (emailProvider == ProviderMode.BOT) {
            throw new IllegalArgumentException("NOTIFICATION_EMAIL_PROVIDER does not support bot");
        }
        if (telegramProvider == ProviderMode.BREVO) {
            throw new IllegalArgumentException("NOTIFICATION_TELEGRAM_PROVIDER does not support brevo");
        }
        if ((telegramProvider != ProviderMode.DISABLED || !telegramBotUsername.isBlank())
                && !telegramBotUsername.matches("[A-Za-z0-9_]{5,32}")) {
            throw new IllegalArgumentException("NOTIFICATION_TELEGRAM_BOT_USERNAME must be a Telegram username");
        }
        if (telegramProvider == ProviderMode.BOT) {
            if (telegramBotUrl == null || telegramBotUrl.getHost() == null
                    || !("http".equals(telegramBotUrl.getScheme()) || "https".equals(telegramBotUrl.getScheme()))
                    || telegramBotUrl.getUserInfo() != null || telegramBotUrl.getQuery() != null
                    || telegramBotUrl.getFragment() != null || telegramBotUrl.getPort() == 0
                    || telegramBotUrl.getPort() > 65_535
                    || !("".equals(telegramBotUrl.getPath()) || "/".equals(telegramBotUrl.getPath()))) {
                throw new IllegalArgumentException("NOTIFICATION_TELEGRAM_BOT_URL must be an HTTP(S) origin");
            }
            var botToJava = BindingSecrets.key(botSigningKey, "NOTIFICATION_BOT_TO_JAVA_SIGNING_KEY", "HmacSHA256");
            var javaToBot = BindingSecrets.key(javaToBotSigningKey, "NOTIFICATION_JAVA_TO_BOT_SIGNING_KEY", "HmacSHA256");
            if (botToJava == null || javaToBot == null || botToJava.equals(javaToBot)) {
                throw new IllegalArgumentException("Configure both notification signing keys with different values");
            }
        }
    }

    String botUrl() {
        return telegramBotUsername.isBlank() ? null : "https://t.me/" + telegramBotUsername;
    }
}
