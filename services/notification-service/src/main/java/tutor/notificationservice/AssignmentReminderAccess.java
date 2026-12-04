package tutor.notificationservice;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

class AssignmentReminderAccess {
    private final RestClient client;
    private final JwtEncoder encoder;
    private final Clock clock;

    AssignmentReminderAccess(AssignmentEventsSettings settings, Clock clock) {
        this.clock = clock;
        var key = BindingSecrets.key(settings.signingKey(), "NOTIFICATION_ASSIGNMENT_SIGNING_KEY", "HmacSHA256");
        if (key == null) throw new IllegalArgumentException("NOTIFICATION_ASSIGNMENT_SIGNING_KEY is required for Assignment events");
        encoder = NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build();
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        client = RestClient.builder().baseUrl(settings.url()).requestFactory(factory).build();
    }

    private record Response(Boolean eligible, Instant effectiveDeadlineAt) {}

    AssignmentEvents.ReminderValidity validity(AssignmentEvents.ReminderRequest request) {
        Response response;
        try {
            response = client.post().uri("/internal/v1/notifications/assignment/reminder-validity")
                    .headers(headers -> headers.setBearerAuth(accessToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request).retrieve().body(Response.class);
        } catch (RestClientException ex) {
            throw NotificationProblem.unavailable();
        }
        if (response == null || response.eligible() == null
                || (response.eligible() && response.effectiveDeadlineAt() == null)) {
            throw NotificationProblem.unavailable();
        }
        return new AssignmentEvents.ReminderValidity(response.eligible(), response.effectiveDeadlineAt());
    }

    private String accessToken() {
        var now = clock.instant();
        var claims = JwtClaimsSet.builder().issuer("rp-notification").subject("notification-service")
                .audience(List.of("assignment-service")).issuedAt(now).expiresAt(now.plusSeconds(60))
                .claim("tokenType", "SERVICE").claim("scope", List.of("notification:reminder:read")).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
