package tutor.notificationservice;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
final class BindingSecrets {
    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final Pattern TELEGRAM_CODE = Pattern.compile(
            "[" + ALPHABET + "]{5}-?[" + ALPHABET + "]{5}", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL_TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Base64.Encoder TOKEN_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec hmacKey;
    private final SecretKeySpec encryptionKey;

    BindingSecrets(NotificationSettings settings) {
        hmacKey = key(settings.challengeHmacKey(), "NOTIFICATION_CHALLENGE_HMAC_KEY", "HmacSHA256");
        encryptionKey = key(settings.emailTokenEncryptionKey(), "NOTIFICATION_EMAIL_TOKEN_ENCRYPTION_KEY", "AES");
    }

    static SecretKeySpec key(String value, String name, String algorithm) {
        if (value.isBlank()) {
            return null;
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(name + " must be a Base64-encoded 32-byte key");
        }
        if (decoded.length != 32) {
            throw new IllegalArgumentException(name + " must be a Base64-encoded 32-byte key");
        }
        return new SecretKeySpec(decoded, algorithm);
    }

    String issue(Channel channel) {
        if (channel == Channel.EMAIL) {
            byte[] token = new byte[32];
            random.nextBytes(token);
            return TOKEN_ENCODER.encodeToString(token);
        }
        var code = new StringBuilder(11);
        for (int i = 0; i < 10; i++) {
            if (i == 5) {
                code.append('-');
            }
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    byte[] digest(Channel channel, String secret) {
        String normalized = normalize(channel, secret);
        if (hmacKey == null) {
            throw NotificationProblem.unavailable();
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(hmacKey);
            return mac.doFinal((channel.name() + ":" + normalized).getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Cannot compute the binding digest", ex);
        }
    }

    byte[] encryptForDelivery(UUID deliveryId, String token) {
        if (encryptionKey == null) {
            throw NotificationProblem.unavailable();
        }
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(deliveryId.toString().getBytes(StandardCharsets.US_ASCII));
            byte[] ciphertext = cipher.doFinal(token.getBytes(StandardCharsets.US_ASCII));
            return ByteBuffer.allocate(nonce.length + ciphertext.length).put(nonce).put(ciphertext).array();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Cannot encrypt the binding token", ex);
        }
    }

    String decryptForDelivery(UUID deliveryId, byte[] sealedToken) {
        if (encryptionKey == null || sealedToken == null || sealedToken.length != 12 + 43 + 16) {
            throw new IllegalStateException("Binding email token is unavailable");
        }
        var buffer = ByteBuffer.wrap(sealedToken);
        byte[] nonce = new byte[12];
        buffer.get(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(deliveryId.toString().getBytes(StandardCharsets.US_ASCII));
            String token = new String(cipher.doFinal(sealedToken, buffer.position(), buffer.remaining()), StandardCharsets.US_ASCII);
            if (!EMAIL_TOKEN.matcher(token).matches()) {
                throw new IllegalStateException("Binding email token is invalid");
            }
            return token;
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Cannot decrypt the binding token", ex);
        }
    }

    private static String normalize(Channel channel, String secret) {
        if (channel == Channel.EMAIL && EMAIL_TOKEN.matcher(secret).matches()) {
            return secret;
        }
        if (channel == Channel.TELEGRAM) {
            String code = secret.strip();
            if (TELEGRAM_CODE.matcher(code).matches()) {
                return code.toUpperCase(Locale.ROOT).replace("-", "");
            }
        }
        throw NotificationProblem.invalid();
    }
}
