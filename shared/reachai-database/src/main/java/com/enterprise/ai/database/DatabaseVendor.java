package com.enterprise.ai.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;

public enum DatabaseVendor {
    MYSQL("mysql", "com.mysql.cj.jdbc.Driver", "initV2.sql"),
    DM("dm", "dm.jdbc.driver.DmDriver", "dm/init.sql");

    public final String id;
    public final String driver;
    public final String baseline;

    DatabaseVendor(String id, String driver, String baseline) {
        this.id = id;
        this.driver = driver;
        this.baseline = baseline;
    }

    public static DatabaseVendor forUrl(String url) {
        for (var vendor : values()) {
            if (url != null && url.startsWith("jdbc:" + vendor.id + "://")) return vendor;
        }
        throw new IllegalArgumentException("数据库连接须使用 jdbc:mysql:// 或 jdbc:dm://");
    }

    public static DatabaseVendor detect(Connection c) throws SQLException {
        String name = c.getMetaData().getDatabaseProductName().toUpperCase(Locale.ROOT);
        if (name.equals("MYSQL")) return MYSQL;
        if (name.equals("DM DBMS") || name.equals("DM") || name.equals("DM8")) return DM;
        throw new SQLException("不支持的数据库产品");
    }

    public void verify(Connection c) throws SQLException {
        if (detect(c) != this || c.getMetaData().getDatabaseMajorVersion() < 8)
            throw new SQLException("数据库类型或版本不匹配，需要 MySQL 8 或 DM8");
        if (this == DM) {
            try (var s = c.createStatement(); var r = s.executeQuery(
                    "SELECT CASE WHEN 'a' = 'A' OR '' IS NULL THEN 0 ELSE 1 END FROM DUAL")) {
                if (!r.next() || r.getInt(1) != 1)
                    throw new SQLException("达梦需要区分大小写并保留空字符串");
            }
        }
    }
}
