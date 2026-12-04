package tutor.identityservice.controller;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tutor.identityservice.repository.AppUserRepository;

@RestController
public class NotificationUserController {
    private final AppUserRepository users;

    public NotificationUserController(AppUserRepository users) {
        this.users = users;
    }

    public record Status(UUID id, boolean blocked) {}

    @GetMapping("/internal/v1/notifications/identity/users/{id}")
    public Status status(@PathVariable UUID id) {
        var user = users.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown user"));
        return new Status(id, user.isBlocked());
    }
}
