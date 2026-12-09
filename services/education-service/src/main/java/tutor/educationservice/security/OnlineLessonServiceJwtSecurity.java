package tutor.educationservice.security;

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
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
class OnlineLessonServiceJwtSecurity {
    private static final String GUARDS = "/internal/v1/lessons/execution-guards";

    @Bean
    @Order(0)
    SecurityFilterChain onlineLessonServiceJwt(HttpSecurity http,
            @Value("${LESSON_EDUCATION_SIGNING_KEY:}") String key) throws Exception {
        return http.securityMatcher(GUARDS, GUARDS + "/**")
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, GUARDS).hasAuthority("SCOPE_lessons:guard:write")
                        .requestMatchers(HttpMethod.DELETE, GUARDS + "/*").hasAuthority("SCOPE_lessons:guard:write")
                        .requestMatchers(HttpMethod.GET, GUARDS + "/*").hasAuthority("SCOPE_lessons:guard:read")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.decoder(decoder(key))))
                .build();
    }

    private static JwtDecoder decoder(String encoded) {
        if (encoded.isBlank()) return token -> { throw new BadJwtException("Online Lesson credential is not configured"); };
        byte[] key = Base64.getDecoder().decode(encoded);
        if (key.length != 32) throw new IllegalArgumentException("LESSON_EDUCATION_SIGNING_KEY requires 32 bytes");
        var decoder = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer("rp-online-lesson"), jwt -> {
            var now = Instant.now();
            var issued = jwt.getIssuedAt();
            var expires = jwt.getExpiresAt();
            boolean valid = "online-lesson-service".equals(jwt.getSubject())
                    && List.of("education-service").equals(jwt.getAudience())
                    && "SERVICE".equals(jwt.getClaims().get("tokenType"))
                    && issued != null && expires != null && !issued.isAfter(now.plusSeconds(5))
                    && expires.isAfter(now) && expires.isAfter(issued) && !expires.isAfter(issued.plusSeconds(300));
            return valid ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        }));
        return decoder;
    }
}
