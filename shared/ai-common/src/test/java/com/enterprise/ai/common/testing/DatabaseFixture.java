package com.enterprise.ai.common.testing;

import com.enterprise.ai.database.DatabaseSettings;
import com.enterprise.ai.database.DatabaseVendor;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Opt-in, dedicated disposable schemas only. Never reads reachai.env. */
public final class DatabaseFixture {
    public static final String SCHEMAS = "(?i)(reachai_test_\\w+|ralab\\w+|reachai_fresh)";

    private DatabaseFixture() {}

    public static DriverManagerDataSource source() throws java.sql.SQLException {
        String schema = System.getenv("REACHAI_DB_TEST_SCHEMA");
        if (schema == null || !schema.matches(SCHEMAS)) throw new IllegalArgumentException("test schema required");
        var cfg = DatabaseSettings.from(System::getenv);
        var source = new DriverManagerDataSource(cfg.url(), cfg.username(), cfg.password());
        try (var c = source.getConnection()) {
            cfg.vendor().verify(c);
            if (!schema.equals(cfg.vendor() == DatabaseVendor.DM ? c.getSchema() : c.getCatalog()))
                throw new IllegalArgumentException("wrong test database");
        }
        return source;
    }
}
