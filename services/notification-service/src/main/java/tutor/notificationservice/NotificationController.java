package tutor.notificationservice;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestController
class NotificationController {
    private static final String CHANNELS = "/api/v1/notifications/me/channels";
    private final BindingService bindings;
    private final IdentityAccess identity;
    private final TelegramConfirmationLimit telegramConfirmations;

    NotificationController(BindingService bindings, IdentityAccess identity, TelegramConfirmationLimit telegramConfirmations) {
        this.bindings = bindings;
        this.identity = identity;
        this.telegramConfirmations = telegramConfirmations;
    }

    record EmailRequest(@NotBlank @Size(max = 512) String email) {}
    record TokenRequest(@NotBlank @Size(max = 43) String token) {}
    record TelegramRequest(@NotBlank @Size(max = 32) String code, @NotNull @Positive Long chatId) {}
    record EnabledRequest(@NotNull Boolean enabled) {}
    record Confirmation(String status) {}

    @GetMapping(CHANNELS)
    ResponseEntity<BindingService.Channels> channels(@AuthenticationPrincipal Jwt jwt) {
        return response(HttpStatus.OK, bindings.channels(activeUser(jwt)));
    }

    @PostMapping(CHANNELS + "/email/binding")
    ResponseEntity<BindingService.EmailBinding> requestEmail(@AuthenticationPrincipal Jwt jwt,
                                                            @Valid @RequestBody EmailRequest request) {
        return response(HttpStatus.ACCEPTED, bindings.requestEmail(activeUser(jwt), request.email()));
    }

    @PostMapping(CHANNELS + "/telegram/binding")
    ResponseEntity<BindingService.TelegramBinding> requestTelegram(@AuthenticationPrincipal Jwt jwt) {
        return response(HttpStatus.CREATED, bindings.requestTelegram(activeUser(jwt)));
    }

    @PatchMapping(CHANNELS + "/{channel}")
    ResponseEntity<Object> setEnabled(@AuthenticationPrincipal Jwt jwt, @PathVariable String channel,
                                      @Valid @RequestBody EnabledRequest request) {
        return response(HttpStatus.OK, bindings.setEnabled(activeUser(jwt), Channel.fromPath(channel), request.enabled()));
    }

    @PostMapping("/api/v1/notifications/email/confirm")
    ResponseEntity<Confirmation> confirmEmail(@Valid @RequestBody TokenRequest request) {
        return confirm(Channel.EMAIL, request.token(), null);
    }

    @PostMapping("/internal/v1/notifications/telegram/confirm")
    ResponseEntity<Confirmation> confirmTelegram(@Valid @RequestBody TelegramRequest request) {
        telegramConfirmations.take();
        return confirm(Channel.TELEGRAM, request.code(), request.chatId());
    }

    private ResponseEntity<Confirmation> confirm(Channel channel, String secret, Long chatId) {
        BindingService.Proof proof = bindings.findProof(channel, secret);
        identity.requireActive(proof.userId());
        bindings.confirm(proof, chatId);
        return response(HttpStatus.OK, new Confirmation("CONFIRMED"));
    }

    private UUID activeUser(Jwt jwt) {
        var userId = UUID.fromString(jwt.getSubject());
        identity.requireActive(userId);
        return userId;
    }

    private static <T> ResponseEntity<T> response(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}

@RestControllerAdvice
class NotificationErrorHandler {
    @ExceptionHandler(NotificationProblem.class)
    ResponseEntity<ProblemDetail> problem(NotificationProblem problem) {
        var response = ResponseEntity.status(problem.status).cacheControl(CacheControl.noStore());
        if (problem.nextRequestAt != null) {
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(problem.retryAfter));
        }
        return response.body(problem.body());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ProblemDetail> invalidRequest() {
        return problem(NotificationProblem.invalid());
    }
}
