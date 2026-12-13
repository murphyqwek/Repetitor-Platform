package tutor.identityservice.service;

import org.junit.jupiter.api.*;
import org.springframework.data.domain.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import tutor.identityservice.dto.*;
import tutor.identityservice.entity.*;
import tutor.identityservice.repository.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IdentityServicesTest {
    final AppUserRepository users = mock(AppUserRepository.class);
    final UserRoleRepository roles = mock(UserRoleRepository.class);
    final StudentProfileRepository profiles = mock(StudentProfileRepository.class);
    final ParentStudentRepository links = mock(ParentStudentRepository.class);
    final StudentRegRequestRepository requests = mock(StudentRegRequestRepository.class);
    final ProfileService profileService = new ProfileService(users, roles, profiles, links);
    final StudentCredentialCipher cipher = new StudentCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
    final CreateUserService createUsers = mock(CreateUserService.class);
    final StudentRegistrationService registration = new StudentRegistrationService(requests, users, profiles, links,
            createUsers, new RandomGenerationService(), cipher, profileService);
    AppUser parent;

    @BeforeEach
    void setUp() {
        parent = user("parent");
        when(users.findById(parent.getId())).thenReturn(Optional.of(parent));
        when(users.findForUpdate(parent.getId())).thenReturn(Optional.of(parent));
    }

    @Test
    void credentialsAreRandomlyEncryptedAndBoundToStudent() {
        UUID id = UUID.randomUUID();
        String first = cipher.encrypt(id, "password123");
        assertNotEquals(first, cipher.encrypt(id, "password123"));
        assertEquals("password123", cipher.decrypt(id, first));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(UUID.randomUUID(), first));
        byte[] modified = Base64.getDecoder().decode(first);
        modified[modified.length - 1] ^= 1;
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(id, Base64.getEncoder().encodeToString(modified)));
    }

    @Test
    void credentialsRequireParentLinkBeforeLoadingPassword() {
        assertThrows(AccessDeniedException.class, () -> registration.credentials(parent.getId(), UUID.randomUUID()));
        verifyNoInteractions(profiles);
    }

    @Test
    void blockedParentsRequestCannotBeApproved() {
        parent.setBlocked(true);
        when(requests.findForUpdate(1L)).thenReturn(Optional.of(request()));
        assertThrows(ResponseStatusException.class, () -> registration.decide(1L, true));
        verifyNoInteractions(createUsers);
    }

    StudentRegRequest request() {
        var request = new StudentRegRequest(parent, "Иван", "Иванов", null);
        request.setSchoolGrade((short) 5);
        request.setPolicyVersion("v1");
        return request;
    }

    static AppUser user(String login) {
        var user = new AppUser();
        user.setId(UUID.randomUUID());
        user.setLogin(login);
        return user;
    }
}
