package tutor.onlinelessonservice.room;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Testcontainers
@SpringBootTest
class LessonRoomsTest {
    private static final String TOKEN = "Bearer test";

    @Container
    static final GenericContainer<?> MONGO = new GenericContainer<>(DockerImageName.parse("mongo:8.0.38")).withExposedPorts(27017);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.mongodb.uri", () -> "mongodb://" + MONGO.getHost() + ":" + MONGO.getMappedPort(27017) + "/room_test");
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://localhost:1/unused");
        registry.add("spring.datasource.username", () -> "unused");
        registry.add("spring.datasource.password", () -> "unused");
    }

    @Autowired LessonRooms rooms;
    @MockitoBean LessonAccess access;

    @Test
    void startReservesScheduleFinishReleasesAndTeacherCanStartNextLesson() {
        var fixture = new Fixture(access);
        var first = fixture.lesson();
        var next = fixture.lesson();

        var started = rooms.start(first, TOKEN);
        assertThat(started.status()).isEqualTo("ACTIVE");
        assertThat(started.teacherId()).isEqualTo(fixture.teacher);
        assertThat(rooms.start(first, TOKEN)).isEqualTo(started);
        assertThatThrownBy(() -> rooms.start(next, TOKEN)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("уже идёт другое");
        var reservation = ArgumentCaptor.forClass(String.class);
        verify(access).reserve(eq(first), reservation.capture(), eq(fixture.teacher));

        assertThat(rooms.finish(started.id(), TOKEN).status()).isEqualTo("COMPLETED");
        verify(access).release(reservation.getValue());
        assertThat(rooms.start(next, TOKEN).status()).isEqualTo("ACTIVE");
    }

    @Test
    void retryAfterUncertainReserveUsesSameAttemptAndFailedReleaseIsRetried() {
        var fixture = new Fixture(access);
        var ref = fixture.lesson();
        when(access.reserve(eq(ref), anyString(), eq(fixture.teacher)))
                .thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE))
                .thenAnswer(call -> fixture.guard(ref, call.getArgument(1)));

        assertThatThrownBy(() -> rooms.start(ref, TOKEN)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("503");
        assertThat(rooms.resolve(ref, TOKEN).status()).isEqualTo("SCHEDULED");
        var started = rooms.start(ref, TOKEN);
        var reservation = ArgumentCaptor.forClass(String.class);
        verify(access, times(2)).reserve(eq(ref), reservation.capture(), eq(fixture.teacher));
        assertThat(reservation.getAllValues()).containsOnly(reservation.getValue());

        doThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE)).doNothing().when(access).release(reservation.getValue());
        assertThat(rooms.finish(started.id(), TOKEN).status()).isEqualTo("COMPLETED");
        rooms.cleanup();
        verify(access, atLeast(2)).release(reservation.getValue());
    }

    @Test
    void savesImageAndSceneInTheSameRevision() throws Exception {
        var fixture = new Fixture(access);
        var id = rooms.start(fixture.lesson(), TOKEN).id();
        var image = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aM4sAAAAASUVORK5CYII=";
        var scene = """
                {"revision":0,"elements":[{"id":"photo","type":"image","version":1,"versionNonce":10,
                  "isDeleted":false,"fileId":"photo-file"}],
                 "files":{"photo-file":{"id":"photo-file","mimeType":"image/png","created":123,"dataURL":"%s"}}}
                """.formatted(image);
        assertThat(rooms.saveBoard(id, TOKEN, boardRequest(scene))).isEqualTo(1);
        assertThat(rooms.board(id, TOKEN, 1L)).isNull();
        var saved = rooms.board(id, TOKEN, null);
        assertThat(saved.elements().get(0).path("fileId").asString()).isEqualTo("photo-file");
        assertThat(saved.files().path("photo-file").path("dataURL").asString()).isEqualTo(image);
        assertThatThrownBy(() -> rooms.saveBoard(id, TOKEN, boardRequest(scene)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
        assertThatThrownBy(() -> rooms.saveBoard(id, TOKEN,
                boardRequest(scene.replace("\"revision\":0", "\"revision\":1").replace(image, "https://example.test/photo.png"))))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThat(rooms.saveBoard(id, TOKEN, boardRequest("{\"revision\":1,\"elements\":[]}"))).isEqualTo(2);
        assertThat(rooms.board(id, TOKEN, null).files().isEmpty()).isTrue();
    }

    @Test
    void raisedHandsAreVisibleToLessonParticipantsAndBoardEditingRemainsRestricted() {
        var fixture = new Fixture(access);
        var ref = fixture.lesson();
        var id = rooms.start(ref, TOKEN).id();
        String studentToken = "Bearer student";
        var studentId = UUID.randomUUID();
        when(access.require(ref, studentToken)).thenReturn(new LessonAccess.Context(studentId, "Ученик", false, false,
                fixture.teacher, "Курс", null, fixture.start, fixture.end));
        String classmateToken = "Bearer classmate";
        when(access.require(ref, classmateToken)).thenReturn(new LessonAccess.Context(UUID.randomUUID(), "Одноклассник", false, false,
                fixture.teacher, "Курс", null, fixture.start, fixture.end));

        assertThat(rooms.resolve(ref, studentToken).canEditBoard()).isFalse();
        assertThat(rooms.board(id, studentToken, null).revision()).isZero();
        assertThatThrownBy(() -> rooms.saveBoard(id, studentToken, boardRequest("{\"revision\":0,\"elements\":[]}")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
        assertThat(rooms.setHand(id, studentToken, true).handRaised()).isTrue();
        assertThat(rooms.resolve(ref, classmateToken).raisedHands())
                .containsExactly(new LessonRooms.RaisedHand(studentId.toString(), "Ученик"));
        assertThat(rooms.resolve(ref, classmateToken).handRaised()).isFalse();
        assertThat(rooms.resolve(ref, TOKEN).raisedHands())
                .containsExactly(new LessonRooms.RaisedHand(studentId.toString(), "Ученик"));
        assertThatThrownBy(() -> rooms.setHand(id, TOKEN, true))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
        assertThat(rooms.setHand(id, studentToken, false).handRaised()).isFalse();
        assertThat(rooms.resolve(ref, TOKEN).raisedHands()).isEmpty();
    }

    private static MockHttpServletRequest boardRequest(String json) {
        var request = new MockHttpServletRequest();
        request.setContent(json.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private static class Fixture {
        final UUID teacher = UUID.randomUUID();
        final UUID course = UUID.randomUUID();
        final Instant start = Instant.now().plusSeconds(120);
        final Instant end = start.plusSeconds(1800);
        final LessonAccess access;

        Fixture(LessonAccess access) { this.access = access; }

        LessonAccess.Ref lesson() {
            var ref = new LessonAccess.Ref(course, "SINGLE", UUID.randomUUID(), null, null);
            when(access.require(ref, TOKEN)).thenReturn(new LessonAccess.Context(teacher, "Преподаватель", true, false,
                    teacher, "Курс", null, start, end));
            when(access.reserve(eq(ref), anyString(), eq(teacher))).thenAnswer(call -> guard(ref, call.getArgument(1)));
            return ref;
        }

        LessonAccess.Guard guard(LessonAccess.Ref ref, String id) {
            return new LessonAccess.Guard(UUID.fromString(id), "ACTIVE", ref, teacher, start, end);
        }
    }
}
