package com.enterprise.ai.capability.registry;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CapabilitySnapshotPrunerTest {
    @Test void preservesCurrentDeclarationsAndSharedReceiptWithoutResurrectingOldMethod() throws Exception {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1"));
        db.execute("create table capability_snapshot (id bigint, project_id bigint, project_code varchar, payload_json clob, received int, added int, changed int, unchanged int, deleted int)");
        db.execute("create table capability_diff_item (snapshot_id bigint, project_id bigint, project_code varchar, change_type varchar)");
        db.execute("create table capability_sync_log (id bigint, project_id bigint, project_code varchar, summary_json clob)");
        String payload = """
                {"capabilities":[{"name":"list"},{"name":"list2","description":"shop:list","value":0.123456789123456789}],
                 "httpApis":[{"name":"list"}]}
                """;
        String log = """
                {"received":2,"added":1,"applied":1,"unchanged":1,"items":[
                {"qualifiedName":"shop:list","changeType":"ADDED","impact":{"automatic":true}},
                {"qualifiedName":"shop:list2","changeType":"UNCHANGED"}]}
                """;
        db.update("insert into capability_snapshot values(1,3,'shop',?,2,1,0,1,0),(2,4,'other',?,2,1,0,1,0)", payload,payload);
        db.update("insert into capability_diff_item values(1,3,'shop','UNCHANGED')");
        db.update("insert into capability_sync_log values(1,3,'shop',?),(2,3,'shop',?),(3,4,'other',?)",log,log,log);
        var pruner = new CapabilitySnapshotPruner(db);
        assertThrows(IllegalArgumentException.class, () -> pruner.prune(3L, "shop", Set.of("other:list")));
        for (int n = 0; n < 2; n++) pruner.prune(3L, "shop", Set.of("shop:list"));
        var json = new ObjectMapper();
        String raw = db.queryForObject("select payload_json from capability_snapshot where id=1", String.class);
        assertTrue(raw.contains("0.123456789123456789"));
        var snapshot = json.readTree(raw);
        assertEquals(1, snapshot.path("capabilities").size());
        assertEquals("list2", snapshot.at("/capabilities/0/name").asText());
        assertEquals("list", snapshot.at("/httpApis/0/name").asText());
        assertEquals(1, db.queryForObject("select received from capability_snapshot where id=1", Integer.class));
        assertEquals(payload, db.queryForObject("select payload_json from capability_snapshot where id=2", String.class));
        assertEquals(log, db.queryForObject("select summary_json from capability_sync_log where project_id=4", String.class));
        for (var value : db.queryForList("select summary_json from capability_sync_log where project_id=3",String.class)) {
            var response = json.readTree(value);
            assertEquals(2,response.path("received").asInt());
            assertEquals(0,response.path("added").asInt());
            assertEquals(0,response.path("applied").asInt());
            assertEquals(1,response.path("items").size());
            assertEquals("shop:list2",response.at("/items/0/qualifiedName").asText());
        }
    }
}
