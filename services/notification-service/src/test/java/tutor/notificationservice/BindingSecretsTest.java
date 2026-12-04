package tutor.notificationservice;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BindingSecretsTest {
    private static final byte[] ENCRYPTION_KEY = new byte[32];
    private static final String ENCODED_KEY = Base64.getEncoder().encodeToString(ENCRYPTION_KEY);

    private final BindingSecrets secrets = new BindingSecrets(new NotificationSettings("rp-identity", null,
            "http://localhost", "", "", ENCODED_KEY, ENCODED_KEY,
            NotificationSettings.ProviderMode.FAKE, NotificationSettings.ProviderMode.FAKE, "ExampleBot", null, ""));

    @Test
    void normalizesTelegramCodeBeforeHmac() {
        String code = secrets.issue(Channel.TELEGRAM);
        assertEquals(11, code.length());
        assertArrayEquals(secrets.digest(Channel.TELEGRAM, code), secrets.digest(Channel.TELEGRAM,
                " " + code.replace("-", "").toLowerCase(Locale.ROOT) + " "));
        assertThrows(NotificationProblem.class, () -> secrets.digest(Channel.EMAIL, code));
    }

    @Test
    void emailTokenCanOnlyBeOpenedForItsDelivery() {
        String token = secrets.issue(Channel.EMAIL);
        UUID deliveryId = UUID.randomUUID();
        byte[] encrypted = secrets.encryptForDelivery(deliveryId, token);
        assertEquals(32, Base64.getUrlDecoder().decode(token).length);
        assertEquals(token, secrets.decryptForDelivery(deliveryId, encrypted));
        assertThrows(IllegalStateException.class, () -> secrets.decryptForDelivery(UUID.randomUUID(), encrypted));
        encrypted[encrypted.length - 1] ^= 1;
        assertThrows(IllegalStateException.class, () -> secrets.decryptForDelivery(deliveryId, encrypted));
    }
}
