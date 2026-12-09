package tutor.onlinelessonservice.room;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

@Component
class LessonAccess {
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
                   String courseTitle, String meetingUrl, Instant startsAt, Instant endsAt) {}

    private final RestClient education;

    LessonAccess(@Value("${EDUCATION_API_URL:http://127.0.0.1:8081}") URI origin) {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(4));
        education = RestClient.builder().baseUrl(origin.toString()).requestFactory(factory).build();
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
