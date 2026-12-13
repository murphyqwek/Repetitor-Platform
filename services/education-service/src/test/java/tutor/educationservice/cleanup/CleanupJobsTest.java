package tutor.educationservice.cleanup;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tutor.educationservice.cleanup.CleanupHandler.ResourceType;
import static org.assertj.core.api.Assertions.*;

@Testcontainers
class CleanupJobsTest {
    @Container static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
    static final Duration lease = Duration.ofMinutes(1);
    static final List<String> types = List.of(ResourceType.COURSE.name());
    static JdbcTemplate jdbc;
    static TransactionTemplate transaction;
    static CleanupJobs jobs;

    @BeforeAll
    static void migrate() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        jobs = new CleanupJobs(jdbc);
    }

    @BeforeEach
    void reset() {
        jdbc.update("delete from cleanup_job");
        jdbc.execute("create table if not exists cleanup_fixture (id uuid primary key)");
        jdbc.update("delete from cleanup_fixture");
    }

    @Test
    void expiredLeaseRecoversAfterObjectDeleteAndFencesOldWorker() {
        UUID resource = UUID.randomUUID();
        jdbc.update("insert into cleanup_fixture values (?)", resource);
        UUID id = enqueue(resource);
        var handler = new Handler();
        var old = jobs.claim(lease, 1, types).get(0);
        handler.removeObjects(resource, key -> {});
        jdbc.update("update cleanup_job set locked_until = clock_timestamp() where id = ?", id);
        var current = jobs.claim(lease, 1, types).get(0);
        assertThat(current.token()).isNotEqualTo(old.token());
        assertThat(transaction.<Boolean>execute(status -> jobs.complete(old, handler))).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from cleanup_fixture", Integer.class)).isEqualTo(1);
        handler.removeObjects(resource, key -> {});
        assertThat(transaction.<Boolean>execute(status -> jobs.complete(current, handler))).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from cleanup_fixture", Integer.class)).isZero();
        assertThat(jobs.count("COMPLETED")).isEqualTo(1);
    }

    private UUID enqueue(UUID resource) {
        return transaction.execute(status -> jobs.enqueue(ResourceType.COURSE, resource));
    }

    private static class Handler implements CleanupHandler {
        final AtomicInteger removals = new AtomicInteger();
        boolean available = true;

        public ResourceType type() { return ResourceType.COURSE; }
        public void removeObjects(UUID resourceId, Consumer<String> delete) {
            removals.incrementAndGet();
            if (!available) throw new IllegalStateException("storage unavailable");
        }
        public void removeRows(UUID resourceId) { jdbc.update("delete from cleanup_fixture where id = ?", resourceId); }
    }
}
