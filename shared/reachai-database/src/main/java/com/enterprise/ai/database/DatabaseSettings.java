package com.enterprise.ai.database;

import java.util.Locale;
import java.util.function.Function;

/** Shared by Spring bootstrap and the command line. Never log property values. */
public record DatabaseSettings(DatabaseVendor vendor, String url, String username, String password) {
    public static DatabaseSettings from(Function<String, String> get) {
        String explicitUrl = first(get, "SPRING_DATASOURCE_URL", "REACHAI_DB_URL");
        String type = first(get, "REACHAI_DB_TYPE");
        DatabaseVendor db = type != null ? DatabaseVendor.valueOf(type.trim().toUpperCase(Locale.ROOT))
                : explicitUrl == null ? DatabaseVendor.MYSQL : DatabaseVendor.forUrl(explicitUrl);
        boolean dm = db == DatabaseVendor.DM;
        String user = first(get, "SPRING_DATASOURCE_USERNAME", "REACHAI_DB_USER");
        String password = first(get, "SPRING_DATASOURCE_PASSWORD", "REACHAI_DB_PASSWORD");
        if (!dm) {
            if (user == null) user = fallback(get.apply("AI_MYSQL_USER"), "reach_ai");
            if (password == null) password = first(get, "AI_MYSQL_PASSWORD");
            if (explicitUrl == null && first(get, "REACHAI_DB_HOST", "REACHAI_DB_PORT", "REACHAI_DB_SCHEMA") == null)
                explicitUrl = first(get, "AI_MYSQL_URL");
        }
        if (explicitUrl == null) {
            String host = fallback(get.apply("REACHAI_DB_HOST"), dm ? "localhost" : fallback(get.apply("AI_MYSQL_HOST"), "localhost"));
            String port = fallback(get.apply("REACHAI_DB_PORT"), dm ? "5236" : fallback(get.apply("AI_MYSQL_PORT"), "3306"));
            String schema = fallback(get.apply("REACHAI_DB_SCHEMA"), dm ? user : fallback(get.apply("AI_MYSQL_DATABASE"), "reach_ai"));
            if (schema == null || !schema.matches("[a-zA-Z_][a-zA-Z0-9_$]*") || !port.matches("[0-9]{1,5}")
                    || !host.matches("[a-zA-Z0-9._:\\[\\]-]+"))
                throw new IllegalArgumentException("请核对数据库主机、端口、用户和模式");
            explicitUrl = "jdbc:" + db.id + "://" + host + ":" + port +
                    (dm ? "?schema=" + schema.toUpperCase(Locale.ROOT)
                            : "/" + schema + "?useUnicode=true&characterEncoding=utf-8&serverTimezone=Asia/Shanghai");
        }
        if (DatabaseVendor.forUrl(explicitUrl) != db)
            throw new IllegalArgumentException("数据库类型和连接地址不一致");
        if (dm) {
            if (explicitUrl.toLowerCase(Locale.ROOT).contains("keywords="))
                throw new IllegalArgumentException("达梦关键字映射由 ReachAI 统一配置");
            explicitUrl += (explicitUrl.contains("?") ? "&" : "?") + "keyWords=COMMENT,DIMENSION&columnNameCase=lower";
        }
        if (user == null || password == null)
            throw new IllegalArgumentException("请配置 REACHAI_DB_USER 和 REACHAI_DB_PASSWORD");
        return new DatabaseSettings(db, explicitUrl, user, password);
    }

    private static String first(Function<String, String> get, String... names) {
        for (String name : names) {
            String value = get.apply(name);
            if (value != null && !value.isBlank()) return value;
        }
        return null;
    }

    private static String fallback(String s, String other) {
        return s == null || s.isBlank() ? other : s;
    }

    @Override public String toString() {
        return "DatabaseSettings[" + vendor + "]";
    }
}
