package com.enterprise.ai.database;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseSettingsTest {
    @Test
    void mysqlDefaultsRetainExistingDeploymentVariables() {
        var old = DatabaseSettings.from(Map.of("AI_MYSQL_USER","test", "AI_MYSQL_PASSWORD","existing",
                "AI_MYSQL_HOST","db","AI_MYSQL_DATABASE","dev")::get);
        assertEquals(DatabaseVendor.MYSQL, old.vendor());
        assertTrue(old.url().startsWith("jdbc:mysql://db:3306/dev?"));
        assertFalse(old.toString().contains("existing"));
    }

    @Test
    void dmNeverInheritsMysqlCredentialsAndRejectsMismatchedUrls() {
        var dm = DatabaseSettings.from(Map.of("REACHAI_DB_TYPE","DM","REACHAI_DB_USER","app",
                "REACHAI_DB_PASSWORD","example","AI_MYSQL_URL","jdbc:mysql://wrong/legacy")::get);
        assertTrue(dm.url().startsWith("jdbc:dm://localhost:5236?schema=APP&"));
        assertThrows(IllegalArgumentException.class, () -> DatabaseSettings.from(Map.of(
                "REACHAI_DB_TYPE","dm","AI_MYSQL_PASSWORD","example","AI_MYSQL_USER","ignored")::get));
        assertThrows(IllegalArgumentException.class, () -> DatabaseSettings.from(Map.of(
                "REACHAI_DB_TYPE","dm","REACHAI_DB_URL","jdbc:mysql://wrong/db")::get));
    }

    @Test
    void generatedArtifactsMatchCanonicalSqlAndReceipts() {
        String canonical = SchemaManager.resource("initV2.sql");
        String sha = SchemaManager.sha256(canonical);
        String dm = SchemaManager.resource("dm/init.sql");
        assertTrue(dm.lines().findFirst().orElseThrow().endsWith(sha));
        for (String baseline : java.util.List.of(canonical, dm)) {
            int guard = baseline.indexOf("requires_empty_schema");
            int firstCreate = baseline.indexOf("CREATE TABLE");
            assertTrue(guard >= 0 && guard < firstCreate);
            assertTrue(baseline.substring(firstCreate).startsWith("CREATE TABLE `control_schema_history` (")
                    || baseline.substring(firstCreate).startsWith("CREATE TABLE \"CONTROL_SCHEMA_HISTORY\" ("));
        }
        for (var db : DatabaseVendor.values()) {
            var manager = new SchemaManager(db);
            String contract = SchemaManager.sections(SchemaManager.resource("database/upgrade.schema")).get(manager.target());
            assertTrue(contract.startsWith("# sql/initV2.sql " + sha));
            assertEquals(manager.schemaAt(manager.target()).size(),
                    SqlScriptSplitter.split(dm, false).stream().filter(s -> s.startsWith("CREATE TABLE")).count());
            var script = manager.export(new SchemaManager.Report(db.id, "8", null, manager.target(),
                    SchemaManager.State.EMPTY, java.util.List.of(), java.util.List.of(), java.util.List.of()));
            assertFalse(script.lines().anyMatch(line -> line.startsWith("CREATE DATABASE") || line.startsWith("USE ")));
            assertTrue(script.contains(SchemaManager.sha256(manager.migrationSql(manager.target()))));
            assertFalse(script.contains("???"));
        }
    }

    @Test
    void dmQuotesDoNotTreatBackslashAsAnEscape() {
        assertEquals(2, SqlScriptSplitter.split("INSERT INTO t VALUES ('path\\');SELECT '中文;示例';",false).size());
    }
}
