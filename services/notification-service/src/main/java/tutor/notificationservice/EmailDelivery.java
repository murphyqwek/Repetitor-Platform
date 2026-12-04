package tutor.notificationservice;

import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class EmailDelivery {
    static final String BASE_URL = "https://api.brevo.com";
    private final NotificationSettings.ProviderMode mode;
    private final EmailSettings settings;
    private final Clock clock;
    private final RestClient client;

    @Autowired
    EmailDelivery(NotificationSettings notification, EmailSettings settings, Clock clock) {
        this(notification.emailProvider(), settings, clock, createClient(notification.emailProvider(), settings));
    }

    EmailDelivery(NotificationSettings.ProviderMode mode, EmailSettings settings, Clock clock, RestClient client) {
        this.mode = mode;
        this.settings = settings;
        this.clock = clock;
        this.client = client;
    }

    enum Outcome { ACCEPTED, RETRY, FAILED, UNKNOWN }

    record Result(Outcome outcome, String providerMessageId, String errorCode, Duration retryAfter) {}
    private record Sender(String email, String name) {}
    private record Recipient(String email) {}
    private record Request(Sender sender, List<Recipient> to, String subject, String textContent, String htmlContent) {}
    private record Accepted(String messageId) {}
    private record Problem(String code) {}

    boolean enabled() {
        return mode != NotificationSettings.ProviderMode.DISABLED;
    }

    Result send(UUID deliveryId, EmailTemplates.Message message) {
        if (mode == NotificationSettings.ProviderMode.FAKE) {
            return new Result(Outcome.ACCEPTED, "fake-" + deliveryId, null, null);
        }
        if (client == null) {
            return failure(Outcome.RETRY, "BREVO_UNAVAILABLE");
        }
        var request = new Request(new Sender(settings.senderEmail(), settings.senderName()),
                List.of(new Recipient(message.recipient())), message.subject(), message.text(), message.html());
        try {
            return client.post().uri("/v3/smtp/email")
                    .header("api-key", settings.brevoApiKey())
                    .accept(MediaType.APPLICATION_JSON)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .exchange((ignored, response) -> result(response.getStatusCode().value(), response));
        } catch (ResourceAccessException ex) {
            if (ex.contains(HttpConnectTimeoutException.class) || ex.contains(ConnectException.class)) {
                return failure(Outcome.RETRY, "BREVO_UNAVAILABLE");
            }
            return failure(Outcome.UNKNOWN, "BREVO_SEND_UNKNOWN");
        } catch (RestClientException | HttpMessageConversionException ex) {
            return failure(Outcome.UNKNOWN, "BREVO_SEND_UNKNOWN");
        }
    }

    private Result result(int status, RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) {
        if (status == 201) {
            var accepted = readBody(response, Accepted.class);
            return new Result(Outcome.ACCEPTED, accepted == null ? null : accepted.messageId(), null, null);
        }
        if (status == 429 || status == 402 || status == 400) {
            var problem = readBody(response, Problem.class);
            if (status == 402 || (problem != null && "not_enough_credits".equals(problem.code()))) {
                return new Result(Outcome.RETRY, null, "BREVO_QUOTA_EXCEEDED",
                        max(Duration.ofMinutes(15), retryAfter(response.getHeaders())));
            }
            if (status == 429) {
                return new Result(Outcome.RETRY, null, "BREVO_RATE_LIMIT", retryAfter(response.getHeaders()));
            }
        }
        return switch (status) {
            case 401, 403 -> failure(Outcome.FAILED, "BREVO_AUTH_REJECTED");
            case 400, 404, 405, 415, 422 -> failure(Outcome.FAILED, "BREVO_MESSAGE_REJECTED");
            default -> failure(Outcome.UNKNOWN, "BREVO_SEND_UNKNOWN");
        };
    }

    private static <T> T readBody(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response, Class<T> type) {
        try {
            return response.bodyTo(type);
        } catch (RestClientException | HttpMessageConversionException ex) {
            return null;
        }
    }

    private Duration retryAfter(HttpHeaders headers) {
        Duration reset = positiveSeconds(headers.getFirst("x-sib-ratelimit-reset"));
        String retryAfter = headers.getFirst(HttpHeaders.RETRY_AFTER);
        Duration retry = positiveSeconds(retryAfter);
        if (retryAfter != null && retry.isZero()) {
            try {
                retry = Duration.between(clock.instant(),
                        ZonedDateTime.parse(retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
            } catch (DateTimeParseException ex) {
                retry = Duration.ZERO;
            }
        }
        return max(reset, retry);
    }

    private static Duration positiveSeconds(String value) {
        if (value == null) {
            return Duration.ZERO;
        }
        try {
            return Duration.ofSeconds(Math.max(0, Long.parseLong(value)));
        } catch (NumberFormatException ex) {
            return Duration.ZERO;
        }
    }

    private static Duration max(Duration first, Duration second) {
        return first.compareTo(second) >= 0 ? first : second;
    }

    private static Result failure(Outcome outcome, String code) {
        return new Result(outcome, null, code, null);
    }

    private static RestClient createClient(NotificationSettings.ProviderMode mode, EmailSettings settings) {
        if (mode != NotificationSettings.ProviderMode.BREVO) {
            return null;
        }
        settings.requireBrevoCredentials();
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().baseUrl(BASE_URL).requestFactory(factory).build();
    }
}
