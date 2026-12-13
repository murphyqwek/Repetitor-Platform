package tutor.identityservice.controller;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tutor.identityservice.config.*;
import tutor.identityservice.entity.AppUser;
import tutor.identityservice.service.*;
import java.util.UUID;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({AuthController.class, ProfileController.class, StudentRequestController.class, DirectoryController.class, InvitationController.class, AdminUserController.class})
@Import({SecurityConfig.class, ProfileAccessConfig.class})
class IdentityApiTest {
    @Autowired MockMvc mvc;
    @MockitoBean ProfileService profiles;
    @MockitoBean StudentRegistrationService students;
    @MockitoBean DirectoryService directory;
    @MockitoBean InvitationQueryService invitations;
    @MockitoBean InvitationIdempotencyService idempotency;
    @MockitoBean InvitationCodeService parentCodes;
    @MockitoBean TeacherRegistrationCodeService teacherCodes;
    @MockitoBean UserDetailsService userDetails;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean CreateUserService createUsers;
    @MockitoBean AuthService auth;
    @MockitoBean CookieService cookies;
    @MockitoBean UserService users;
    final UUID actor = UUID.randomUUID();
    AppUser user;

    @BeforeEach
    void setUp() {
        user = new AppUser();
        user.setId(actor);
        user.setNameRequested(true);
        when(profiles.user(actor)).thenReturn(user);
    }

    @Test
    void teacherCannotReadChildCredentials() throws Exception {
        mvc.perform(get("/api/v1/students/" + UUID.randomUUID() + "/credentials").with(actor("TEACHER")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(students);
    }

    @Test
    void unsafeRequestsRequireCsrfEvenWithCookieAuthentication() throws Exception {
        var token = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("test-token")
                .header("alg", "RS256").subject(actor.toString()).claim("roles", java.util.List.of("TEACHER")).build();
        when(jwtDecoder.decode("test-token")).thenReturn(token);
        var cookie = new jakarta.servlet.http.Cookie("access_token", "test-token");
        mvc.perform(post("/api/v1/student-requests/1/approve").cookie(cookie))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/student-requests/1/approve").cookie(cookie).with(csrf()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
        verify(students).decide(1L, true);
    }

    @Test
    void parentIdentityComesFromJwtAndCredentialsAreNotCached() throws Exception {
        UUID child = UUID.randomUUID();
        when(students.credentials(actor, child)).thenReturn(new StudentRegistrationService.Credentials(child, "st-ABCDEFGH", "secret"));
        mvc.perform(get("/api/v1/students/" + child + "/credentials").with(actor("PARENT")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.login").value("st-ABCDEFGH"));
        verify(students).credentials(actor, child);
    }

    @Test
    void statusChangesRequireActiveAdmin() throws Exception {
        String path = "/api/v1/admin/users/" + UUID.randomUUID() + "/status";
        mvc.perform(patch(path).with(csrf()).contentType("application/json").content("{\"blocked\":true}"))
                .andExpect(status().isUnauthorized());
        for (String role : new String[]{"PARENT", "TEACHER", "STUDENT"}) {
            mvc.perform(patch(path).with(actor(role)).with(csrf())
                    .contentType("application/json").content("{\"blocked\":true}"))
                    .andExpect(status().isForbidden());
        }
        user.setBlocked(true);
        mvc.perform(patch(path).with(actor("ADMIN")).with(csrf())
                .contentType("application/json").content("{\"blocked\":false}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(users);
    }

    org.springframework.test.web.servlet.request.RequestPostProcessor actor(String role) {
        return jwt().jwt(j -> j.subject(actor.toString())).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
