package tutor.notificationservice;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

@Configuration(proxyBeanMethods = false)
class NotificationSecurity {
    @Bean
    @Order(0)
    SecurityFilterChain botSecurity(HttpSecurity http, NotificationSettings settings, Clock clock) throws Exception {
        return bearerOnly(http, botDecoder(settings, clock))
                .securityMatcher("/internal/**")
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/internal/v1/notifications/telegram/confirm")
                        .hasAuthority("SCOPE_telegram:confirm")
                        .anyRequest().denyAll())
                .build();
    }

    @Bean
    @Order(1)
    SecurityFilterChain emailConfirmationSecurity(HttpSecurity http) throws Exception {
        return stateless(http)
                .securityMatcher(PathPatternRequestMatcher.withDefaults()
                        .matcher(HttpMethod.POST, "/api/v1/notifications/email/confirm"))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain userSecurity(HttpSecurity http, NotificationSettings settings) throws Exception {
        NimbusJwtDecoder decoder;
        try (var input = settings.jwtPublicKeyLocation().getInputStream()) {
            decoder = NimbusJwtDecoder.withPublicKey(RsaKeyConverters.x509().convert(input)).build();
        }
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(settings.jwtIssuer()),
                jwt -> validSubject(jwt.getSubject()) && jwt.getExpiresAt() != null
                        && jwt.getAudience() != null && jwt.getAudience().contains("notification-service")
                        ? OAuth2TokenValidatorResult.success() : invalidToken()));
        return bearerOnly(http, decoder)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness",
                                "/actuator/health/readiness").permitAll()
                        .requestMatchers("/api/v1/notifications/me/**").authenticated()
                        .anyRequest().denyAll())
                .build();
    }

    private static JwtDecoder botDecoder(NotificationSettings settings, Clock clock) {
        var key = BindingSecrets.key(settings.botSigningKey(), "NOTIFICATION_BOT_TO_JAVA_SIGNING_KEY", "HmacSHA256");
        if (key == null) {
            return token -> { throw new BadJwtException("Bot credential is not configured"); };
        }
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer("rp-notification-telegram-bot"),
                jwt -> {
                    Instant now = clock.instant();
                    Instant issued = jwt.getIssuedAt();
                    Instant expires = jwt.getExpiresAt();
                    boolean valid = "notification-telegram-bot".equals(jwt.getSubject())
                            && List.of("notification-service").equals(jwt.getAudience())
                            && issued != null && expires != null && !issued.isAfter(now.plusSeconds(5))
                            && expires.isAfter(now) && expires.isAfter(issued)
                            && !expires.isAfter(issued.plusSeconds(60));
                    return valid ? OAuth2TokenValidatorResult.success() : invalidToken();
                }));
        return decoder;
    }

    private static boolean validSubject(String value) {
        try {
            return value != null && UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static OAuth2TokenValidatorResult invalidToken() {
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    }

    private static HttpSecurity stateless(HttpSecurity http) {
        return http.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .csrf(csrf -> csrf.disable())
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable());
    }

    private static HttpSecurity bearerOnly(HttpSecurity http, JwtDecoder decoder) {
        return stateless(http).oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.decoder(decoder))
                        .authenticationEntryPoint((req, res, ex) -> writeProblem(res, 401, "UNAUTHENTICATED"))
                        .accessDeniedHandler((req, res, ex) -> writeProblem(res, 403, "FORBIDDEN")))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((req, res, ex) -> writeProblem(res, 401, "UNAUTHENTICATED"))
                        .accessDeniedHandler((req, res, ex) -> writeProblem(res, 403, "FORBIDDEN")));
    }

    private static void writeProblem(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (status == 401) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        response.getWriter().write("{\"status\":" + status + ",\"code\":\"" + code + "\"}");
    }
}
