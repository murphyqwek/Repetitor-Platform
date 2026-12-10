package tutor.onlinelessonservice.room;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;

@RestController
@RequestMapping("/api/v1/online-lessons")
class LessonRoomController {
    private final LessonRooms rooms;

    LessonRoomController(LessonRooms rooms) { this.rooms = rooms; }

    @PostMapping("/resolve")
    ResponseEntity<LessonRooms.View> resolve(@RequestBody LessonAccess.Ref ref,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token) {
        return privateResponse(rooms.resolve(ref, token));
    }

    @PostMapping("/start")
    ResponseEntity<LessonRooms.View> start(@RequestBody LessonAccess.Ref ref,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token) {
        return privateResponse(rooms.start(ref, token));
    }

    @GetMapping("/{id}")
    ResponseEntity<LessonRooms.View> get(@PathVariable UUID id, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token) {
        return privateResponse(rooms.get(id.toString(), token));
    }

    @PostMapping("/{id}/finish")
    ResponseEntity<LessonRooms.View> finish(@PathVariable UUID id, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token) {
        return privateResponse(rooms.finish(id.toString(), token));
    }

    @PostMapping("/{id}/video-token")
    ResponseEntity<LessonMedia.Grant> video(@PathVariable UUID id, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token) {
        return privateResponse(rooms.video(id.toString(), token));
    }

    @GetMapping("/{id}/board")
    ResponseEntity<LessonRooms.Board> board(@PathVariable UUID id, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
            @RequestParam(required = false) Long revision) {
        var board = rooms.board(id.toString(), token, revision);
        return board == null ? ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build() : privateResponse(board);
    }

    @PutMapping("/{id}/board")
    ResponseEntity<Map<String, Long>> saveBoard(@PathVariable UUID id, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
            HttpServletRequest request) throws IOException {
        return privateResponse(Map.of("revision", rooms.saveBoard(id.toString(), token, request)));
    }

    @PutMapping("/{id}/hand")
    ResponseEntity<LessonRooms.View> hand(@PathVariable UUID id, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
            @RequestBody boolean raised) {
        return privateResponse(rooms.setHand(id.toString(), token, raised));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ProblemDetail> problem(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).cacheControl(CacheControl.noStore()).body(failure.getBody());
    }

    @ExceptionHandler(JacksonException.class)
    ResponseEntity<ProblemDetail> invalidBoard(JacksonException failure) {
        return problem(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Некорректное состояние доски."));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ProblemDetail> unavailable(DataAccessException failure) {
        return problem(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Хранилище комнаты временно недоступно."));
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
