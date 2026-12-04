package tutor.notificationservice;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
class IdentityAccess {
    private final RestClient client;
    private final JwtEncoder encoder;
    private final Clock clock;

    IdentityAccess(NotificationSettings settings, Clock clock) {
        this.clock = clock;
        var clientFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).build());
        clientFactory.setReadTimeout(Duration.ofSeconds(3));
        client = RestClient.builder().baseUrl(settings.identityUrl()).requestFactory(clientFactory).build();
        var key = BindingSecrets.key(settings.identitySigningKey(), "NOTIFICATION_IDENTITY_SIGNING_KEY", "HmacSHA256");
        encoder = key == null ? null : NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build();
    }

    record IdentityStatus(UUID id, Boolean blocked) {}
    private record UserStatus(UUID id, Boolean blocked, List<String> roles) {}
    private record BatchStatus(List<UserStatus> users, Set<UUID> missingUserIds) {}
    private record BatchRequest(Set<UUID> userIds) {}
    record AdministratorPage(List<UUID> userIds, UUID nextCursor) {}

    void requireActive(UUID userId) {
        if (encoder == null) {
            throw NotificationProblem.unavailable();
        }
        IdentityStatus status;
        try {
            status = client.get().uri("/internal/v1/notifications/identity/users/{id}", userId)
                    .headers(headers -> headers.setBearerAuth(accessToken("users:read")))
                    .retrieve().body(IdentityStatus.class);
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 404) {
                throw forbidden();
            }
            throw NotificationProblem.unavailable();
        } catch (RestClientException ex) {
            throw NotificationProblem.unavailable();
        }
        if (status == null || !userId.equals(status.id()) || status.blocked() == null) {
            throw NotificationProblem.unavailable();
        }
        if (status.blocked()) {
            throw forbidden();
        }
    }

    Set<UUID> activeStudents(Set<UUID> ids) {
        return activeUsers(ids, "STUDENT");
    }

    Set<UUID> activeUsers(Set<UUID> ids, String role) {
        if (ids.isEmpty()) return Set.of();
        if (encoder == null) throw NotificationProblem.unavailable();
        BatchStatus response;
        try {
            response = client.post().uri("/internal/v1/users/batch")
                    .headers(headers -> headers.setBearerAuth(accessToken("users:read")))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new BatchRequest(ids)).retrieve().body(BatchStatus.class);
        } catch (RestClientException ex) {
            throw NotificationProblem.unavailable();
        }
        if (response == null || response.users() == null || response.missingUserIds() == null
                || !ids.containsAll(response.missingUserIds())) {
            throw NotificationProblem.unavailable();
        }
        var accountedFor = new HashSet<>(response.missingUserIds());
        var active = new HashSet<UUID>();
        for (var user : response.users()) {
            if (user == null || user.id() == null || !ids.contains(user.id()) || !accountedFor.add(user.id())
                    || user.roles() == null || user.blocked() == null) throw NotificationProblem.unavailable();
            if (!user.blocked() && user.roles().contains(role)) active.add(user.id());
        }
        if (accountedFor.size() != ids.size()) throw NotificationProblem.unavailable();
        return active;
    }

    AdministratorPage activeAdministrators(UUID after) {
        if (encoder == null) throw NotificationProblem.unavailable();
        AdministratorPage page;
        try {
            page = client.get().uri(uri -> {
                        uri.path("/internal/v1/notifications/identity/active-admins");
                        if (after != null) uri.queryParam("after", after);
                        return uri.build();
                    })
                    .headers(headers -> headers.setBearerAuth(accessToken("notification:admins:read")))
                    .retrieve().body(AdministratorPage.class);
        } catch (RestClientException ex) {
            throw NotificationProblem.unavailable();
        }
        if (page == null || page.userIds() == null || page.userIds().size() > 100
                || page.userIds().stream().anyMatch(id -> id == null)
                || (page.nextCursor() != null && (page.userIds().size() != 100
                || !page.nextCursor().equals(page.userIds().get(99))))) {
            throw NotificationProblem.unavailable();
        }
        return page;
    }

    private String accessToken(String scope) {
        var now = clock.instant();
        var claims = JwtClaimsSet.builder()
                .issuer("rp-notification").subject("notification-service").audience(List.of("identity-service"))
                .issuedAt(now).expiresAt(now.plusSeconds(60))
                .claim("tokenType", "SERVICE").claim("scope", List.of(scope)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private static NotificationProblem forbidden() {
        return new NotificationProblem(HttpStatus.FORBIDDEN, "FORBIDDEN");
    }
}
