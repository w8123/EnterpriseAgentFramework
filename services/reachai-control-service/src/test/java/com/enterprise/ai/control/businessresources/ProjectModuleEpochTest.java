package com.enterprise.ai.control.businessresources;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** Two service instances share only the project epoch in H2. */
class ProjectModuleEpochTest {
    private final DriverManagerDataSource source = new DriverManagerDataSource(
            "jdbc:h2:mem:epoch_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=8000", "sa", "");
    private final JdbcTemplate jdbc = new JdbcTemplate(source);
    private final TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    private final ProjectModuleEpoch writer = new ProjectModuleEpoch(jdbc);
    private final ProjectModuleEpoch archiver = new ProjectModuleEpoch(new JdbcTemplate(source));

    ProjectModuleEpochTest() {
        jdbc.execute("CREATE TABLE control_project_module_epoch(project_id BIGINT PRIMARY KEY, archive_epoch BIGINT NOT NULL)");
        jdbc.execute("CREATE TABLE links(project_id BIGINT PRIMARY KEY)");
    }

    @Test void staleDirectoryCannotWriteAndCancellationCannotReviveAnOldSnapshot() {
        long snapshot = writer.snapshot(7);
        archiver.advance(7);
        var conflict = assertThrows(ResponseStatusException.class, () -> tx.executeWithoutResult(status -> {
            writer.lock(7, snapshot);
            jdbc.update("INSERT INTO links VALUES(7)");
        }));
        assertEquals(409, conflict.getStatusCode().value());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM links", Integer.class));
        assertEquals(snapshot + 1, writer.snapshot(7));
    }

    @Test void archiveWaitsForLocalCommitWithoutBlockingAnotherProject() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        long epoch = writer.snapshot(7);
        try {
            var write = pool.submit(() -> tx.executeWithoutResult(status -> {
                writer.lock(7, epoch);
                jdbc.update("INSERT INTO links VALUES(7)");
                locked.countDown();
                try {
                    assertTrue(release.await(6, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
            }));
            assertTrue(locked.await(3, TimeUnit.SECONDS));
            var archive = pool.submit(() -> {
                archiver.advance(7);
                return jdbc.queryForObject("SELECT COUNT(*) FROM links WHERE project_id=7", Integer.class);
            });
            assertThrows(TimeoutException.class, () -> archive.get(150, TimeUnit.MILLISECONDS));
            archiver.advance(8);
            assertEquals(1, writer.snapshot(8));
            release.countDown();
            write.get(3, TimeUnit.SECONDS);
            assertEquals(1, archive.get(3, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }
}
