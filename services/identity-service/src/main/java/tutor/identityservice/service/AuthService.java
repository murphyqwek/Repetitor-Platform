package tutor.identityservice.service;

import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Service;
import tutor.identityservice.dto.LoginDTO;
import tutor.identityservice.dto.TokensDTO;
import tutor.identityservice.exception.RefreshTokenException;
import java.util.Set;
import java.util.UUID;
import tutor.identityservice.entity.Role;
import tutor.identityservice.security.IdentityUserDetails;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;
    private final RefreshTokenService refreshTokenService;
    private final UserService userService;

    public TokensDTO login(LoginDTO credentials) {
        var authentication = authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(
                        credentials.login(), credentials.password()));

        var user = (IdentityUserDetails) authentication.getPrincipal();

        return issueTokens(user.getUserId(), user.getRoles());
    }

    public TokensDTO refreshToken(String refreshToken) {
        var id = refreshTokenService.checkTokenAndRefresh(refreshToken).orElseThrow(RefreshTokenException::new);
        return issueTokens(id, userService.activeUserRoles(id));
    }

    private TokensDTO issueTokens(UUID id, Set<Role> roles) {
        return new TokensDTO(jwtService.generateToken(id, roles), refreshTokenService.createRefreshToken(id));
    }

    public void logout(String refreshToken) {
        refreshTokenService.deleteRefreshToken(refreshToken);
    }
}
