package com.enterprise.ai.common.testing;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ClonedDevelopmentMysqlDatabaseTest {
    private static final String SCHEMA = "reachai_test_clones";
    private static final String SERVER = "00000000-0000-4000-8000-000000000001";

    private static Map<String, String> environment() {
        return new HashMap<>(Map.of("REACHAI_DB_TEST_SCHEMA", SCHEMA, "REACHAI_DB_TEST_SERVER_UUID", SERVER,
                "REACHAI_DB_SCHEMA", SCHEMA, "REACHAI_DB_HOST", "mysql.invalid",
                "REACHAI_DB_USER", "fixture", "REACHAI_DB_PASSWORD", "fixture",
                "SPRING_DATASOURCE_URL", "jdbc:mysql://other.invalid/business",
                "AI_MYSQL_URL", "jdbc:mysql://other.invalid/business"));
    }

    @Test void requiresAnExplicitOptInBeforeReadingTheTarget() {
        assertThrows(IllegalStateException.class, () -> new ClonedDevelopmentMysqlDatabase(
                "test.neverEnabled.fixture", "audit_fixture", "runtime_", List.of("runtime_example")));
    }

    @Test void acceptsOnlyTheDedicatedTestTarget() {
        var target = ClonedDevelopmentMysqlDatabase.target(environment()::get);
        assertEquals(SCHEMA, target.schema());
        assertEquals(SERVER, target.serverUuid());
        assertTrue(target.settings().url().startsWith("jdbc:mysql://mysql.invalid:3306/" + SCHEMA + "?"));
    }

    @Test void rejectsMissingOrInvalidIdentityAndNonTestSchemasBeforeConnecting() {
        var env = environment();
        for (String key : List.of("REACHAI_DB_TEST_SCHEMA", "REACHAI_DB_TEST_SERVER_UUID", "REACHAI_DB_SCHEMA",
                "REACHAI_DB_PASSWORD")) {
            String removed = env.remove(key);
            assertThrows(IllegalArgumentException.class, () -> ClonedDevelopmentMysqlDatabase.target(env::get));
            env.put(key, removed);
        }
        env.put("REACHAI_DB_TEST_SERVER_UUID", "1-1-1-1-1");
        assertThrows(IllegalArgumentException.class, () -> ClonedDevelopmentMysqlDatabase.target(env::get));
        env.put("REACHAI_DB_TEST_SERVER_UUID", SERVER);
        env.put("REACHAI_DB_TEST_SCHEMA", "business");
        env.put("REACHAI_DB_SCHEMA", "business");
        assertThrows(IllegalArgumentException.class, () -> ClonedDevelopmentMysqlDatabase.target(env::get));
    }

    @Test void rejectsOtherVendorsMismatchedSchemasAndEmbeddedCredentials() {
        var env = environment();
        for (String url : List.of("jdbc:mysql://mysql.invalid/other", "jdbc:dm://dm.invalid:5236?schema=" + SCHEMA,
                "jdbc:mysql://fixture@mysql.invalid/" + SCHEMA, "jdbc:mysql://mysql.invalid/" + SCHEMA + "?user=x",
                "jdbc:mysql://mysql.invalid/" + SCHEMA + "?a=1&password=x")) {
            env.put("REACHAI_DB_URL", url);
            assertThrows(IllegalArgumentException.class, () -> ClonedDevelopmentMysqlDatabase.target(env::get));
        }
    }
}
