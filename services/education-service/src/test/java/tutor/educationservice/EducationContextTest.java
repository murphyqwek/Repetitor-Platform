package tutor.educationservice;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class EducationContextTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Test
    void upgradingAnExistingCoursePreservesEnrollmentsAndCanRunTwice() {
        var db = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(db);
        Flyway.configure().dataSource(db).target("3").load().migrate();
        var course = java.util.UUID.randomUUID();
        var student = java.util.UUID.randomUUID();
        jdbc.update("insert into course(id, teacher_id, title, created_at) values (?, ?, 'Existing', now())",
                course, java.util.UUID.randomUUID());
        jdbc.update("insert into course_student(course_id, student_id, enrolled_at) values (?, ?, now())", course, student);

        var latest = Flyway.configure().dataSource(db).load();
        latest.migrate();
        assertThat(latest.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForObject("""
                select c.title from course c join course_student s on c.id = s.course_id
                where c.id = ? and s.student_id = ? and s.can_send_messages
                """, String.class, course, student)).isEqualTo("Existing");
    }
}
