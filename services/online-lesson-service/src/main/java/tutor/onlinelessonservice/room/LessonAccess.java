package tutor.onlinelessonservice.room;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

@Component
class LessonAccess {
    private static final String GUARDS = "/internal/v1/lessons/execution-guards";
    record Ref(UUID courseId, String lessonType, UUID singleLessonId, UUID seriesId, LocalDate originalDate) {
        Ref {
            boolean single = "SINGLE".equals(lessonType) && singleLessonId != null && seriesId == null && originalDate == null;
            boolean recurring = "RECURRING".equals(lessonType) && singleLessonId == null && seriesId != null && originalDate != null;
            if (courseId == null || (!single && !recurring)) {
                throw new IllegalArgumentException("Invalid lesson reference");
            }
        }

        UUID occurrenceId() { return singleLessonId == null ? seriesId : singleLessonId; }
    }

    record Context(UUID actorId, String displayName, boolean owner, boolean administrator, UUID teacherId,
                   String courseTitle, String meetingUrl, Instant startsAt, Instant endsAt) {
        Context withSchedule(Guard guard) {
            return new Context(actorId, displayName, owner, administrator, teacherId, courseTitle, meetingUrl,
                    guard.startsAt(), guard.endsAt());
        }
    }

    record Guard(UUID attemptId, String guardState, Ref lessonRef, UUID teacherId, Instant startsAt, Instant endsAt) {}
    private record Reservation(UUID attemptId, Ref lessonRef, UUID teacherId) {}

    private final RestClient education;
    private final JwtEncoder guardEncoder;

    LessonAccess(@Value("${EDUCATION_API_URL:http://127.0.0.1:8081}") URI origin,
                 @Value("${LESSON_EDUCATION_SIGNING_KEY:}") String signingKey) {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(4));
        education = RestClient.builder().baseUrl(origin.toString()).requestFactory(factory).build();
        if (signingKey.isBlank()) {
            guardEncoder = null;
        } else {
            var bytes = Base64.getDecoder().decode(signingKey);
            if (bytes.length != 32) throw new IllegalArgumentException("LESSON_EDUCATION_SIGNING_KEY requires 32 bytes");
            var key = new SecretKeySpec(bytes, "HmacSHA256");
            guardEncoder = NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build();
        }
    }

    Guard reserve(Ref ref, String guardId, UUID teacherId) {
        var reservation = new Reservation(UUID.fromString(guardId), ref, teacherId);
        try {
            var result = education.post().uri(GUARDS).headers(headers -> headers.setBearerAuth(guardToken()))
                    .body(reservation).retrieve().body(Guard.class);
            if (result == null || !reservation.attemptId().equals(result.attemptId()) || !"ACTIVE".equals(result.guardState())
                    || !ref.equals(result.lessonRef()) || !teacherId.equals(result.teacherId()) || result.startsAt() == null
                    || result.endsAt() == null || !result.startsAt().isBefore(result.endsAt())) throw unavailable();
            return result;
        } catch (RestClientResponseException exception) {
            throw switch (exception.getStatusCode().value()) {
                case 404 -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Занятие недоступно.");
                case 409 -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "Не удалось закрепить время занятия. Обновите расписание и попробуйте снова.");
                default -> unavailable();
            };
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    void release(String guardId) {
        try {
            education.delete().uri(GUARDS + "/{attemptId}", guardId).headers(headers -> headers.setBearerAuth(guardToken()))
                    .retrieve().toBodilessEntity();
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    void requireGuardConfigured() {
        if (guardEncoder == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Связь с расписанием для запуска урока не настроена.");
        }
    }

    private String guardToken() {
        requireGuardConfigured();
        var now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer("rp-online-lesson").subject("online-lesson-service")
                .audience(List.of("education-service")).issuedAt(now).expiresAt(now.plusSeconds(60))
                .claim("tokenType", "SERVICE").claim("scope", "lessons:guard:write").build();
        return guardEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    Context require(Ref ref, String credential) {
        requireBearer(credential);
        try {
            var context = education.get().uri(builder -> {
                builder.path("/api/v1/courses/{courseId}/schedule/{lessonId}/access");
                if (ref.originalDate() != null) builder.queryParam("originalDate", ref.originalDate());
                return builder.build(ref.courseId(), ref.occurrenceId());
            }).header("Authorization", credential).retrieve().body(Context.class);
            if (context == null || context.actorId() == null) throw unavailable();
            return context;
        } catch (RestClientResponseException exception) {
            throw switch (exception.getStatusCode().value()) {
                case 401 -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Войдите в аккаунт.");
                case 403, 404 -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Занятие недоступно.");
                default -> unavailable();
            };
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    static void requireBearer(String credential) {
        if (credential == null || !credential.matches("Bearer [A-Za-z0-9._-]+")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Войдите в аккаунт.");
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Не удалось проверить доступ к занятию.");
    }
}
