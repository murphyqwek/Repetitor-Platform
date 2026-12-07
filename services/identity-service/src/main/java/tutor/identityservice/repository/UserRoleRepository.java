package tutor.identityservice.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tutor.identityservice.entity.UserRole;
import tutor.identityservice.entity.UserRoleId;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRoleRepository extends JpaRepository<UserRole, UserRoleId> {
    List<UserRole> findAllById_UserId(UUID userId);
    List<UserRole> findAllById_UserIdIn(java.util.Collection<UUID> userIds);

    @Query(value = """
            SELECT u.id FROM app_user u JOIN user_role r ON r.user_id = u.id
            WHERE NOT u.blocked AND r.role = 'ADMIN' AND (CAST(:after AS uuid) IS NULL OR u.id > :after)
            ORDER BY u.id LIMIT 101
            """, nativeQuery = true)
    List<UUID> activeAdministratorsAfter(@Param("after") UUID after);

    @Query("select u.blocked from AppUser u where u.id = :id")
    Optional<Boolean> findBlockedById(@Param("id") UUID id);
}
