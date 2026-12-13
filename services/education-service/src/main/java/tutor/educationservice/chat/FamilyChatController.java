package tutor.educationservice.chat;

import lombok.RequiredArgsConstructor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import tutor.educationservice.chat.FamilyChatRepository.Chat;
import tutor.educationservice.chat.FamilyChatRepository.Message;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import tutor.educationservice.common.error.ApiException;
import tutor.educationservice.integration.identity.IdentityClient;
import tutor.educationservice.security.*;

@RestController
@RequestMapping("/api/v1/family-chats")
@RequiredArgsConstructor
public class FamilyChatController {
    private final FamilyChatRepository chats;
    private final IdentityClient identity;
    private final PermissionService permissions;

    public record Create(@NotNull UUID studentId, @NotNull UUID parentId) {}
    public record Send(@NotNull UUID clientId, @NotBlank @Size(max = 4000) String text) {}

    @PostMapping
    public Chat create(@RequestBody @Valid Create body, @AuthenticationPrincipal Jwt jwt) {
        permissions.requireRole(Role.TEACHER);
        var teacher = CurrentUser.get();
        var student = identity.user(jwt.getTokenValue(), body.studentId());
        var parent = identity.user(jwt.getTokenValue(), body.parentId());
        if (!student.roles().contains(Role.STUDENT) || student.blocked() || !parent.roles().contains(Role.PARENT)
                || parent.blocked() || student.parentIds() == null || !student.parentIds().contains(parent.id())
                || parent.id().equals(student.id()) || teacher.id().equals(student.id()) || teacher.id().equals(parent.id())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_FAMILY", "Проверьте ученика и его родителя.");
        }
        return chats.open(new Chat(UUID.randomUUID(), teacher.id(), teacher.displayName(),
                student.id(), student.displayName(), parent.id(), parent.displayName()));
    }

    @GetMapping
    public List<Chat> list() {
        return chats.list(CurrentUser.get());
    }

    private void requireMember(UUID id) {
        if (!chats.contains(id, CurrentUser.get())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Чат недоступен.");
        }
    }

    @GetMapping("/{id}/messages")
    public List<Message> messages(@PathVariable UUID id, @RequestParam(required = false) Long before) {
        requireMember(id);
        return chats.messages(id, before);
    }

    @PostMapping("/{id}/messages")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void send(@PathVariable UUID id, @Valid @RequestBody Send body) {
        requireMember(id);
        chats.append(id, CurrentUser.get().id(), body.clientId(), body.text().strip());
    }
}
