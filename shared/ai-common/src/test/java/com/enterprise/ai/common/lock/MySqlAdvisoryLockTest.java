package com.enterprise.ai.common.lock;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MySqlAdvisoryLockTest {

    @Test
    void acquiresRunsAndReleasesOnExactSameConnection() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        var metadata = mock(java.sql.DatabaseMetaData.class);
        when(conn.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("MySQL");
        PreparedStatement getStmt = mock(PreparedStatement.class);
        PreparedStatement releaseStmt = mock(PreparedStatement.class);
        ResultSet getRs = mock(ResultSet.class);
        ResultSet releaseRs = mock(ResultSet.class);

        when(dataSource.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("SELECT GET_LOCK(?, 0)")).thenReturn(getStmt);
        when(conn.prepareStatement("SELECT RELEASE_LOCK(?)")).thenReturn(releaseStmt);
        when(getStmt.executeQuery()).thenReturn(getRs);
        when(getRs.next()).thenReturn(true);
        when(getRs.getInt(1)).thenReturn(1);
        when(releaseStmt.executeQuery()).thenReturn(releaseRs);
        when(releaseRs.next()).thenReturn(true);
        when(releaseRs.getInt(1)).thenReturn(1);

        AtomicInteger runs = new AtomicInteger();
        boolean ran = MySqlAdvisoryLock.runIfAcquired(dataSource, "reachai_test_lock", runs::incrementAndGet);

        assertThat(ran).isTrue();
        assertThat(runs.get()).isEqualTo(1);
        verify(dataSource).getConnection();
        InOrder order = inOrder(conn, getStmt, releaseStmt);
        order.verify(conn).prepareStatement("SELECT GET_LOCK(?, 0)");
        order.verify(getStmt).setString(1, "reachai_test_lock");
        order.verify(getStmt).executeQuery();
        order.verify(conn).prepareStatement("SELECT RELEASE_LOCK(?)");
        order.verify(releaseStmt).setString(1, "reachai_test_lock");
        order.verify(releaseStmt).executeQuery();
        order.verify(conn).close();
    }

    @Test
    void skipsTaskWhenAnotherReplicaHoldsLock() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        var metadata = mock(java.sql.DatabaseMetaData.class);
        when(conn.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("MySQL");
        PreparedStatement getStmt = mock(PreparedStatement.class);
        ResultSet getRs = mock(ResultSet.class);

        when(dataSource.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("SELECT GET_LOCK(?, 0)")).thenReturn(getStmt);
        when(getStmt.executeQuery()).thenReturn(getRs);
        when(getRs.next()).thenReturn(true);
        when(getRs.getInt(1)).thenReturn(0);

        AtomicInteger runs = new AtomicInteger();
        boolean ran = MySqlAdvisoryLock.runIfAcquired(dataSource, "reachai_test_lock", runs::incrementAndGet);

        assertThat(ran).isFalse();
        assertThat(runs.get()).isZero();
        verify(conn, never()).prepareStatement(eq("SELECT RELEASE_LOCK(?)"));
        verify(conn).close();
    }

    @Test
    void stillReleasesLockOnSameConnectionWhenTaskThrows() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        var metadata = mock(java.sql.DatabaseMetaData.class);
        when(conn.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("MySQL");
        PreparedStatement getStmt = mock(PreparedStatement.class);
        PreparedStatement releaseStmt = mock(PreparedStatement.class);
        ResultSet getRs = mock(ResultSet.class);
        ResultSet releaseRs = mock(ResultSet.class);

        when(dataSource.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("SELECT GET_LOCK(?, 0)")).thenReturn(getStmt);
        when(conn.prepareStatement("SELECT RELEASE_LOCK(?)")).thenReturn(releaseStmt);
        when(getStmt.executeQuery()).thenReturn(getRs);
        when(getRs.next()).thenReturn(true);
        when(getRs.getInt(1)).thenReturn(1);
        when(releaseStmt.executeQuery()).thenReturn(releaseRs);
        when(releaseRs.next()).thenReturn(true);
        when(releaseRs.getInt(1)).thenReturn(1);

        assertThatThrownBy(() -> MySqlAdvisoryLock.runIfAcquired(dataSource, "reachai_test_lock", () -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class).hasMessage("boom");

        verify(conn).prepareStatement("SELECT RELEASE_LOCK(?)");
        verify(conn).close();
    }

    @Test
    void neverExecutesUnlockedWhenDatabaseLockFails() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        var metadata = mock(java.sql.DatabaseMetaData.class);
        when(conn.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("MySQL");
        when(dataSource.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("SELECT GET_LOCK(?, 0)"))
                .thenThrow(new SQLException("Function GET_LOCK not found", "42S22"));

        AtomicInteger runs = new AtomicInteger();
        assertThatThrownBy(() -> MySqlAdvisoryLock.runIfAcquired(dataSource, "reachai_test_lock", runs::incrementAndGet))
                .isInstanceOf(IllegalStateException.class);
        assertThat(runs.get()).isZero();
        verify(conn).close();
    }

    @Test
    void runsDirectlyWhenDataSourceIsNull() {
        AtomicInteger runs = new AtomicInteger();
        boolean ran = MySqlAdvisoryLock.runIfAcquired(null, "reachai_test_lock", runs::incrementAndGet);
        assertThat(ran).isTrue();
        assertThat(runs.get()).isEqualTo(1);
    }
}
