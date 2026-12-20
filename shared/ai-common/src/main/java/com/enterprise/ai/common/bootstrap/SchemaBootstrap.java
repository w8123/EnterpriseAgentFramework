package com.enterprise.ai.common.bootstrap;

import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import com.enterprise.ai.database.SessionLock;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import java.io.IOException;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/** Initialization and shared secret creation run on the same locked physical session. */
final class SchemaBootstrap {
    private static final Log LOG = LogFactory.getLog(SchemaBootstrap.class);
    enum State { CREATED, EXISTING }

    @FunctionalInterface
    interface InsideLock {
        void run(State state) throws IOException;
    }

    private SchemaBootstrap() {}

    static State run(String url, String username, String password, boolean createSchema, InsideLock insideLock)
            throws SQLException, IOException {
        var vendor = DatabaseVendor.forUrl(url);
        var properties = new Properties();
        if (username != null) properties.setProperty("user", username);
        if (password != null) properties.setProperty("password", password);
        properties.setProperty("connectTimeout", "5000");
        if (vendor == DatabaseVendor.MYSQL) properties.setProperty("allowMultiQueries", "false");
        try (var c = DriverManager.getConnection(url, properties)) {
            var manager = new SchemaManager(vendor);
            if (createSchema && !SessionLock.acquire(c, vendor, SchemaManager.LOCK, 300))
                throw new SQLException("等待数据库安装锁超时");
            try {
                var report = manager.inspect(c);
                State state = State.EXISTING;
                if (report.state() == SchemaManager.State.EMPTY && createSchema) {
                    manager.execute(c, report, manager.digest(c, manager.export(report)));
                    state = State.CREATED;
                } else if (report.state() == SchemaManager.State.LEGACY ||
                        (report.state() == SchemaManager.State.DRIFT && report.currentVersion() == null)) {
                    LOG.warn("未登记的旧库，未做任何变更。请按 sql/README.md 核对升级和版本登记，缺失项数 "
                            + report.missing().size());
                } else if (report.state() != SchemaManager.State.READY) {
                    throw new IllegalStateException("数据库未就绪 " + report.state()
                            + "，请用数据库工具 plan 检查。启动不会自动升级已有库。");
                }
                insideLock.run(state);
                return state;
            } finally {
                if (createSchema) SessionLock.release(c, vendor, SchemaManager.LOCK);
            }
        }
    }
}
