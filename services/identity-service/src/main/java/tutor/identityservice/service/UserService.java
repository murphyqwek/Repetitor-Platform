package tutor.identityservice.service;

import lombok.RequiredArgsConstructor;
import tutor.identityservice.exception.UserIsBlockedException;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tutor.identityservice.entity.Role;
import tutor.identityservice.repository.AppUserRepository;
import tutor.identityservice.repository.UserRoleRepository;

import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UserService {
    private final AppUserRepository appUserRepository;
    private final UserRoleRepository userRoleRepository;

    @Transactional
    public void setBlocked(UUID userId, boolean blocked) {
        var user = appUserRepository.findForUpdate(userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Пользователь не найден"));
        user.setBlocked(blocked);
    }

    @Transactional(readOnly = true)
    public Set<Role> activeUserRoles(UUID id) {
        boolean blocked = userRoleRepository.findBlockedById(id)
                .orElseThrow(() -> new UsernameNotFoundException("Пользователь не найден"));
        if (blocked) throw new UserIsBlockedException();
        return userRoleRepository.rolesOf(id);
    }
}
