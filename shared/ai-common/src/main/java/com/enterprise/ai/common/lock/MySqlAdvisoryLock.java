package com.enterprise.ai.common.lock;

import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SessionLock;
import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Objects;

/** Keeps the historical API for scheduled jobs. A failed lock on a real database never runs the job. */
public final class MySqlAdvisoryLock {
    private MySqlAdvisoryLock() {}

    public static boolean runIfAcquired(DataSource dataSource, String lockName, Runnable task) {
        Objects.requireNonNull(task);
        if (lockName == null || lockName.isBlank() || lockName.length() > 64)
            throw new IllegalArgumentException("Lock name must be 1..64 characters");
        if (dataSource == null) {
            task.run();
            return true;
        }
        try (var connection = dataSource.getConnection()) {
            if ("H2".equals(connection.getMetaData().getDatabaseProductName())) {
                task.run();
                return true;
            }
            var vendor = DatabaseVendor.detect(connection);
            if (!SessionLock.acquire(connection, vendor, lockName, 0)) return false;
            try {
                task.run();
                return true;
            } finally {
                SessionLock.release(connection, vendor, lockName);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Failed to coordinate background task", failure);
        }
    }
}
