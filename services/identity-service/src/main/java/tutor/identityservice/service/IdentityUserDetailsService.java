package tutor.identityservice.service;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tutor.identityservice.repository.AppUserRepository;
import tutor.identityservice.repository.UserRoleRepository;
import tutor.identityservice.security.IdentityUserDetails;


@Service
@RequiredArgsConstructor
public class IdentityUserDetailsService implements UserDetailsService {
    private final AppUserRepository users;
    private final UserRoleRepository roles;

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String login) {
        var user = users.findByLogin(login).orElseThrow(() -> new UsernameNotFoundException("Пользователь не найден"));
        return new IdentityUserDetails(user, roles.rolesOf(user.getId()));
    }
}
