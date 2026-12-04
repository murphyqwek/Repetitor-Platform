package tutor.notificationservice;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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
import org.springframework.web.client.RestClientResponseException;

class EducationScheduleAccess {
    private final RestClient client;
    private final JwtEncoder encoder;
    private final Clock clock;

    EducationScheduleAccess(EducationEventsSettings settings, Clock clock) {
        this.clock = clock;
        var key = BindingSecrets.key(settings.signingKey(), "NOTIFICATION_EDUCATION_SIGNING_KEY", "HmacSHA256");
        if (key == null) throw new IllegalArgumentException("NOTIFICATION_EDUCATION_SIGNING_KEY is required for Education events");
        encoder = NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build();
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        client = RestClient.builder().baseUrl(settings.url()).requestFactory(factory).build();
    }

    record RecipientPage(List<UUID> studentIds, String nextCursor) {}
    private record Request(UUID courseId, String cursor, Integer limit, Set<UUID> onlyStudentIds) {}

    RecipientPage page(UUID courseId, String cursor) {
        return recipients(new Request(courseId, cursor, 100, null));
    }

    boolean isEnrolled(UUID courseId, UUID studentId) {
        var students = recipients(new Request(courseId, null, null, Set.of(studentId)));
        return students.studentIds().contains(studentId);
    }

    private RecipientPage recipients(Request request) {
        RecipientPage result;
        try {
            result = client.post().uri("/internal/v1/notifications/education/recipients")
                    .headers(headers -> headers.setBearerAuth(accessToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request).retrieve().body(RecipientPage.class);
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 404) return new RecipientPage(List.of(), null);
            throw NotificationProblem.unavailable();
        } catch (RestClientException ex) {
            throw NotificationProblem.unavailable();
        }
        if (result == null || result.studentIds() == null || result.studentIds().stream().anyMatch(id -> id == null)) {
            throw NotificationProblem.unavailable();
        }
        if (request.onlyStudentIds() != null
                && (result.nextCursor() != null || !request.onlyStudentIds().containsAll(result.studentIds()))) {
            throw NotificationProblem.unavailable();
        }
        return result;
    }

    private String accessToken() {
        var now = clock.instant();
        var claims = JwtClaimsSet.builder().issuer("rp-notification").subject("notification-service")
                .audience(List.of("education-service")).issuedAt(now).expiresAt(now.plusSeconds(60))
                .claim("tokenType", "SERVICE").claim("scope", List.of("notification:recipients:read")).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
}
