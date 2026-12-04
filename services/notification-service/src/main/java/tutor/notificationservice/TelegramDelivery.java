package tutor.notificationservice;

import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class TelegramDelivery {
    private final RestClient client;
    private final JwtEncoder encoder;
    private final Clock clock;
    private final NotificationSettings.ProviderMode mode;

    @Autowired
    TelegramDelivery(NotificationSettings settings, Clock clock) {
        this(settings, clock, createClient(settings));
    }

    TelegramDelivery(NotificationSettings settings, Clock clock, RestClient client) {
        this.client = client;
        this.clock = clock;
        this.mode = settings.telegramProvider();
        if (mode == NotificationSettings.ProviderMode.BOT) {
            var key = BindingSecrets.key(settings.javaToBotSigningKey(), "NOTIFICATION_JAVA_TO_BOT_SIGNING_KEY", "HmacSHA256");
            encoder = NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build();
        } else {
            encoder = null;
        }
    }

    enum Outcome { ACCEPTED, RETRY, FAILED, UNKNOWN }

    record Result(Outcome outcome, String providerMessageId, String errorCode, Long retryAfterSeconds) {}
    private record SendRequest(UUID deliveryId, long chatId, String text) {}
    private record Accepted(String providerMessageId) {}
    private record Problem(String code) {}

    boolean enabled() {
        return mode != NotificationSettings.ProviderMode.DISABLED;
    }

    Result send(UUID deliveryId, long chatId, String text) {
        if (deliveryId == null || chatId <= 0 || text == null || text.isBlank()
                || text.codePointCount(0, text.length()) > 4096) {
            return failure(Outcome.FAILED, "TELEGRAM_MESSAGE_REJECTED");
        }
        if (mode == NotificationSettings.ProviderMode.FAKE) {
            return new Result(Outcome.ACCEPTED, "fake-" + deliveryId, null, null);
        }
        if (encoder == null) {
            return failure(Outcome.RETRY, "TELEGRAM_UNAVAILABLE");
        }
        try {
            return client.post().uri("/internal/v1/telegram/messages")
                    .headers(headers -> headers.setBearerAuth(accessToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new SendRequest(deliveryId, chatId, text))
                    .exchange((request, response) -> deliveryResult(response));
        } catch (ResourceAccessException ex) {
            if (ex.contains(HttpConnectTimeoutException.class) || ex.contains(ConnectException.class)) {
                return failure(Outcome.RETRY, "TELEGRAM_UNAVAILABLE");
            }
            return failure(Outcome.UNKNOWN, "TELEGRAM_SEND_UNKNOWN");
        } catch (RestClientException | HttpMessageConversionException ex) {
            return failure(Outcome.UNKNOWN, "TELEGRAM_SEND_UNKNOWN");
        }
    }

    private static Result deliveryResult(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response)
            throws java.io.IOException {
        int status = response.getStatusCode().value();
        if (status == 200) {
            var accepted = response.bodyTo(Accepted.class);
            if (accepted != null && accepted.providerMessageId() != null
                    && accepted.providerMessageId().matches("[0-9]{1,32}")) {
                return new Result(Outcome.ACCEPTED, accepted.providerMessageId(), null, null);
            }
        }
        if (status == 401 || status == 403) {
            return failure(Outcome.FAILED, "TELEGRAM_AUTH_REJECTED");
        }
        if (status == 429 || status == 422 || status == 503) {
            var problem = response.bodyTo(Problem.class);
            String code = problem == null ? null : problem.code();
            if (status == 429 && "TELEGRAM_RATE_LIMIT".equals(code)) {
                return new Result(Outcome.RETRY, null, code, retryAfter(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)));
            }
            if (status == 503 && "TELEGRAM_UNAVAILABLE".equals(code)) {
                return failure(Outcome.RETRY, code);
            }
            if (status == 422 && ("TELEGRAM_RECIPIENT_UNAVAILABLE".equals(code) || "TELEGRAM_MESSAGE_REJECTED".equals(code))) {
                return failure(Outcome.FAILED, code);
            }
        }
        return failure(Outcome.UNKNOWN, "TELEGRAM_SEND_UNKNOWN");
    }

    private static Long retryAfter(String header) {
        if (header == null) {
            return null;
        }
        try {
            long seconds = Long.parseLong(header);
            return seconds > 0 ? seconds : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Result failure(Outcome outcome, String code) {
        return new Result(outcome, null, code, null);
    }

    private String accessToken() {
        var now = clock.instant();
        var claims = JwtClaimsSet.builder()
                .issuer("rp-notification").subject("notification-service").audience(List.of("notification-telegram-bot"))
                .issuedAt(now).expiresAt(now.plusSeconds(60)).claim("scope", List.of("telegram:send")).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private static RestClient createClient(NotificationSettings settings) {
        if (settings.telegramProvider() != NotificationSettings.ProviderMode.BOT) {
            return null;
        }
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        return RestClient.builder().baseUrl(settings.telegramBotUrl().toString()).requestFactory(factory).build();
    }
}
