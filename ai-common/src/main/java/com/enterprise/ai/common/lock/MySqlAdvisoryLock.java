package com.enterprise.ai.common.lock;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Coordinates scheduled background jobs across multi-replica deployments using MySQL advisory locks.
 *
 * <p>Unlike calling {@code JdbcTemplate.queryForObject("SELECT GET_LOCK(...)")} and
 * {@code RELEASE_LOCK(...)} in separate calls (which can borrow different pooled connections and leak
 * the session lock in HikariCP), this helper holds a single dedicated {@link Connection} for the full
 * duration of the task and always releases the lock on that exact same connection.</p>
 *
 * <p>When no {@link DataSource} is configured or the backing database does not support MySQL
 * {@code GET_LOCK} (such as H2 in unit tests), the task executes directly without failing.</p>
 */
public final class MySqlAdvisoryLock {

    private MySqlAdvisoryLock() {
    }

    /**
     * Tries to acquire {@code lockName} with a zero-second timeout and runs {@code task} if acquired.
     *
     * @return {@code true} if the task executed (either under the lock or via non-MySQL fallback),
     *         {@code false} if another replica currently holds the lock.
     */
    public static boolean runIfAcquired(DataSource dataSource, String lockName, Runnable task) {
        Objects.requireNonNull(task, "task must not be null");
        if (lockName == null || lockName.isBlank() || lockName.length() > 64) {
            throw new IllegalArgumentException("MySQL advisory lock name must be 1..64 characters");
        }
        if (dataSource == null) {
            task.run();
            return true;
        }
        boolean fallbackWithoutLock = false;
        try (Connection connection = dataSource.getConnection()) {
            Boolean acquired = tryGetLock(connection, lockName);
            if (acquired == null) {
                fallbackWithoutLock = true;
            } else if (!acquired) {
                return false;
            } else {
                try {
                    task.run();
                    return true;
                } finally {
                    releaseLock(connection, lockName);
                }
            }
        } catch (SQLException unavailable) {
            // Connection checkout failure before lock acquisition: fall back only if GET_LOCK is unsupported;
            // rethrow unexpected pool errors? No, for non-critical periodic jobs fall back only on unsupported SQL.
            fallbackWithoutLock = isUnsupportedGetLock(unavailable);
            if (!fallbackWithoutLock) {
                throw new IllegalStateException("Failed to coordinate advisory lock " + lockName, unavailable);
            }
        }
        if (fallbackWithoutLock) {
            task.run();
            return true;
        }
        return false;
    }

    private static Boolean tryGetLock(Connection connection, String lockName) {
        try (PreparedStatement statement = connection.prepareStatement("SELECT GET_LOCK(?, 0)")) {
            statement.setString(1, lockName);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() && rs.getInt(1) == 1;
            }
        } catch (SQLException unsupportedOrFailed) {
            // H2 / PostgreSQL / other engines without MySQL GET_LOCK()
            return null;
        }
    }

    private static void releaseLock(Connection connection, String lockName) {
        try (PreparedStatement statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            statement.setString(1, lockName);
            try (ResultSet ignored = statement.executeQuery()) {
                // released on the exact same session connection
            }
        } catch (SQLException ignored) {
            // Closing the connection also drops any MySQL session advisory lock.
        }
    }

    private static boolean isUnsupportedGetLock(SQLException ex) {
        String state = ex.getSQLState();
        String msg = ex.getMessage();
        return (state != null && (state.startsWith("42") || state.startsWith("0A")))
                || (msg != null && msg.toUpperCase().contains("GET_LOCK"));
    }
}
