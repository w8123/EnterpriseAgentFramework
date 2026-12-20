package com.enterprise.ai.database;

import java.sql.Connection;
import java.sql.SQLException;

/** Connection-scoped exclusive lock. The same physical session owns acquisition and release. */
public final class SessionLock {
    private SessionLock() {}

    public static boolean acquire(Connection c, DatabaseVendor vendor, String name, int seconds) throws SQLException {
        if (vendor == DatabaseVendor.DM) {
            int code = dm(c, name, seconds);
            if (code == 0) return true;
            if (code == 1) return false;
            throw new SQLException("DM DBMS_LOCK.REQUEST failed (" + code + ")");
        }
        try (var s = c.prepareStatement(seconds == 0 ? "SELECT GET_LOCK(?, 0)" : "SELECT GET_LOCK(?, ?)")) {
            s.setString(1, name);
            if (seconds != 0) s.setInt(2, seconds);
            try (var r = s.executeQuery()) {
                if (!r.next()) throw new SQLException("GET_LOCK returned no result");
                int code = r.getInt(1);
                if (r.wasNull()) throw new SQLException("GET_LOCK failed");
                return code == 1;
            }
        }
    }

    public static void release(Connection c, DatabaseVendor vendor, String name) throws SQLException {
        try {
            if (vendor == DatabaseVendor.DM) {
                if (dm(c, name, null) != 0) throw new SQLException("DM DBMS_LOCK.RELEASE failed");
            } else {
                try (var s = c.prepareStatement("SELECT RELEASE_LOCK(?)")) {
                    s.setString(1, name);
                    try (var r = s.executeQuery()) {
                        if (!r.next() || r.getInt(1) != 1) throw new SQLException("RELEASE_LOCK failed");
                    }
                }
            }
        } catch (SQLException failure) {
            // A pooled session may otherwise keep the advisory lock indefinitely.
            try { c.abort(Runnable::run); } catch (SQLException aborted) { failure.addSuppressed(aborted); }
            throw failure;
        }
    }

    private static int dm(Connection c, String name, Integer timeout) throws SQLException {
        // DM reserves IDs above 2^30-1 for ALLOCATE_UNIQUE. Collisions only serialize unrelated jobs.
        String query = timeout == null ? "SELECT DBMS_LOCK.RELEASE(?) FROM DUAL"
                : "SELECT DBMS_LOCK.REQUEST(?,6,?) FROM DUAL";
        try (var s = c.prepareStatement(query)) {
            s.setInt(1, name.hashCode() & 0x3fffffff);
            if (timeout != null) s.setInt(2, timeout);
            try (var r = s.executeQuery()) {
                if (!r.next()) throw new SQLException("DBMS_LOCK returned no result");
                int code = r.getInt(1);
                if (r.wasNull()) throw new SQLException("DBMS_LOCK failed");
                return code;
            }
        }
    }
}
