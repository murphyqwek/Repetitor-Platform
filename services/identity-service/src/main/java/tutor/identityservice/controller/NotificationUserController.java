package tutor.identityservice.controller;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tutor.identityservice.repository.AppUserRepository;
import tutor.identityservice.repository.UserRoleRepository;

@RestController
public class NotificationUserController {
    private final AppUserRepository users;
    private final UserRoleRepository roles;

    public NotificationUserController(AppUserRepository users, UserRoleRepository roles) {
        this.users = users;
        this.roles = roles;
    }

    public record Status(UUID id, boolean blocked) {}
    public record AdministratorPage(List<UUID> userIds, UUID nextCursor) {}

    @GetMapping("/internal/v1/notifications/identity/active-admins")
    public AdministratorPage administrators(@RequestParam(required = false) UUID after) {
        var ids = roles.activeAdministratorsAfter(after);
        return ids.size() <= 100 ? new AdministratorPage(ids, null)
                : new AdministratorPage(ids.subList(0, 100), ids.get(99));
    }

    @GetMapping("/internal/v1/notifications/identity/users/{id}")
    public Status status(@PathVariable UUID id) {
        var user = users.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown user"));
        return new Status(id, user.isBlocked());
    }
}
