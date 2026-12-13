package tutor.identityservice.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import tutor.identityservice.entity.StudentProfile;
import java.util.*;

public interface StudentProfileRepository extends JpaRepository<StudentProfile, UUID> {
    default Map<UUID, Short> gradesByStudent(Collection<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        var grades = new HashMap<UUID, Short>();
        findAllById(ids).forEach(profile -> grades.put(profile.getUserId(), profile.getSchoolGrade()));
        return grades;
    }
}
