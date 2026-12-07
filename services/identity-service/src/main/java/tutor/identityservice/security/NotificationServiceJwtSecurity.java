package tutor.identityservice.security;

import java.time.Instant;
import java.util.Base64;
import java.util.List;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
class NotificationServiceJwtSecurity {
    @Bean
    @Order(0)
    SecurityFilterChain notificationServiceJwt(HttpSecurity http,
            @Value("${NOTIFICATION_IDENTITY_SIGNING_KEY:}") String key) throws Exception {
        return http.securityMatcher("/internal/v1/notifications/identity/**")
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/internal/v1/notifications/identity/users/{id}")
                        .hasAuthority("SCOPE_users:read")
                        .requestMatchers(HttpMethod.GET, "/internal/v1/notifications/identity/active-admins")
                        .hasAuthority("SCOPE_notification:admins:read")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth.bearerTokenResolver(new DefaultBearerTokenResolver())
                        .jwt(jwt -> jwt.decoder(decoder(key)).jwtAuthenticationConverter(new JwtAuthenticationConverter())))
                .build();
    }

    static JwtDecoder decoder(String encoded) {
        if (encoded.isBlank()) {
            return token -> { throw new BadJwtException("Notification credential is not configured"); };
        }
        byte[] key = Base64.getDecoder().decode(encoded);
        if (key.length != 32) {
            throw new IllegalArgumentException("NOTIFICATION_IDENTITY_SIGNING_KEY requires 32 bytes");
        }
        var decoder = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer("rp-notification"),
                jwt -> {
                    var now = Instant.now();
                    var issued = jwt.getIssuedAt();
                    var expires = jwt.getExpiresAt();
                    boolean valid = "notification-service".equals(jwt.getSubject())
                            && List.of("identity-service").equals(jwt.getAudience())
                            && "SERVICE".equals(jwt.getClaims().get("tokenType"))
                            && issued != null && expires != null && !issued.isAfter(now.plusSeconds(5))
                            && expires.isAfter(now) && expires.isAfter(issued)
                            && !expires.isAfter(issued.plusSeconds(60));
                    return valid ? OAuth2TokenValidatorResult.success()
                            : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
                }));
        return decoder;
    }
}
