package tutor.identityservice.entity;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StudentProfileTest {
    @Test
    void gradeAdvancesAtSeptemberAndStopsAtEleven() {
        var profile = new StudentProfile(null, "encrypted", (short) 0);
        int next = profile.getGradeYear() + 1;
        assertEquals((short) 0, profile.gradeOn(LocalDate.of(next, 8, 31)));
        assertEquals((short) 1, profile.gradeOn(LocalDate.of(next, 9, 1)));
        assertEquals((short) 3, profile.gradeOn(LocalDate.of(next + 3, 1, 1)));
        profile.setSchoolGrade((short) 10);
        assertEquals((short) 11, profile.gradeOn(LocalDate.of(next + 2, 9, 1)));
        profile.setSchoolGrade(null);
        assertNull(profile.gradeOn(LocalDate.of(next, 9, 1)));
    }
}
