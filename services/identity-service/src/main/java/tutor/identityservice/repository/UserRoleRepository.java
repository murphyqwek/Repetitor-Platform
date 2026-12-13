package tutor.identityservice.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tutor.identityservice.entity.UserRole;
import tutor.identityservice.entity.UserRoleId;

import tutor.identityservice.entity.Role;
import java.util.*;
import java.util.stream.Collectors;

public interface UserRoleRepository extends JpaRepository<UserRole, UserRoleId> {
    @Query("select r.id.role from UserRole r where r.id.userId = :id")
    Set<Role> rolesOf(@Param("id") UUID id);

    @Query("select r.id from UserRole r where r.id.userId in :ids")
    List<UserRoleId> roleIds(@Param("ids") Collection<UUID> ids);

    default Map<UUID, Set<Role>> rolesByUser(Collection<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        return roleIds(ids).stream().collect(Collectors.groupingBy(UserRoleId::getUserId,
                Collectors.mapping(UserRoleId::getRole, Collectors.toSet())));
    }

    @Query(value = """
            SELECT u.id FROM app_user u JOIN user_role r ON r.user_id = u.id
            WHERE NOT u.blocked AND r.role = 'ADMIN' AND (CAST(:after AS uuid) IS NULL OR u.id > :after)
            ORDER BY u.id LIMIT 101
            """, nativeQuery = true)
    List<UUID> activeAdministratorsAfter(@Param("after") UUID after);

    @Query("select u.blocked from AppUser u where u.id = :id")
    Optional<Boolean> findBlockedById(@Param("id") UUID id);
}
