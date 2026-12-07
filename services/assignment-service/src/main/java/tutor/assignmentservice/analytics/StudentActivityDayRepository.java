package tutor.assignmentservice.analytics;

import org.springframework.data.jpa.repository.JpaRepository;

interface StudentActivityDayRepository extends JpaRepository<StudentActivityDay, StudentActivityDay.Key> {}
