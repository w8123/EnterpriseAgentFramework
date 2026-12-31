package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.runtime.internal.RuntimeProjectRemovalImpact.Query;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeProjectRemovalImpactTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Query erp = new Query(11L, "erp");
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1"));
    private final RuntimeProjectRemovalImpact subject = new RuntimeProjectRemovalImpact(db, json);

    @BeforeEach void tables() {
        db.execute("create table runtime_agent(id varchar primary key,project_id bigint,project_code varchar)");
        db.execute("create table runtime_agent_config_version(id bigint primary key,agent_id varchar,status varchar,config_json text)");
        db.execute("create table runtime_agent_workflow_tool(agent_id varchar,agent_config_version_id bigint,workflow_id varchar,workflow_version_id bigint)");
        db.execute("create table runtime_workflow(id varchar primary key,project_id bigint,project_code varchar,graph_spec_json text)");
        db.execute("create table runtime_workflow_version(id bigint primary key,workflow_id varchar,status varchar,graph_spec_snapshot_json text)");
        db.execute("create table runtime_automation(id bigint primary key,project_id bigint,project_code varchar,status varchar)");
    }

    @Test void ownedAssetsAndEveryPlanStateRemainIntact() {
        db.update("insert into runtime_agent values ('native',11,'erp'),('sibling',22,'wms')");
        db.update("insert into runtime_workflow values ('owned',11,'erp',null),('other',22,'wms',null)");
        db.update("""
            insert into runtime_automation values (1,11,'erp','ACTIVE'),(2,11,'erp','PAUSED'),(3,11,'erp','DRAFT'),
            (4,11,'erp','ARCHIVED'),(5,11,'erp','COMPLETED'),(6,22,'wms','ACTIVE')
            """);
        var result = subject.inspect(erp);
        assertTrue(result.complete());
        assertEquals(Map.of("AGENT_OWNED",1L,"WORKFLOW_OWNED",1L,"AUTOMATION_ACTIVE",1L,
                "AUTOMATION_DISABLED",2L,"AUTOMATION_HISTORY",2L), result.counts());
        assertEquals(result, subject.inspect(erp));
        assertEquals(6, db.queryForObject("select count(*) from runtime_automation", Integer.class));
        assertTrue(subject.inspect(new Query(33L,"crm")).counts().isEmpty());
        assertFalse(subject.inspect(new Query(33L,"erp")).complete());
        assertFalse(subject.inspect(new Query(11L,"crm")).complete());
    }

    @Test void directAndIndirectMountsUseExactImmutablePinsAndDeduplicateEachVersion() throws Exception {
        db.update("insert into runtime_workflow values ('child',null,null,?),('parent',null,null,?)",
                graph(read("erp",11), read("erp",11), read("wms",22)), graph(subFlow(10L)));
        db.update("""
            insert into runtime_workflow_version values (10,'child','RETIRED',?),(11,'child','ACTIVE',?),
            (12,'parent','ACTIVE',?)
            """, graph(read("erp",11)), graph(read("wms",22)), graph(subFlow(10L)));
        db.update("insert into runtime_agent values ('bot',null,null),('unrelated',null,null)");
        db.update("""
            insert into runtime_agent_config_version values (1,'bot','DRAFT',?),(2,'bot','ACTIVE',?),
            (3,'bot','ARCHIVED',null),(4,'unrelated','ACTIVE',null)
            """, config(11,"erp"), config(11,"erp"));
        db.update("""
            insert into runtime_agent_workflow_tool values ('bot',2,'child',10),('bot',2,'parent',12),
            ('bot',3,'parent',12),('unrelated',4,'child',11)
            """);
        var result = subject.inspect(erp);
        assertTrue(result.complete());
        assertEquals(Map.of("AGENT_DRAFT",1L,"AGENT_PUBLISHED",1L,"AGENT_HISTORY",1L,
                "WORKFLOW_DRAFT",2L,"WORKFLOW_PUBLISHED",1L,"WORKFLOW_HISTORY",1L), result.counts());
        String wire = json.writeValueAsString(result);
        assertFalse(wire.contains("bot") || wire.contains("child") || wire.contains("wms"));
        assertEquals(3, db.queryForObject("select count(*) from runtime_workflow_version",Integer.class));
        assertEquals(1L, subject.inspect(new Query(22L,"wms")).counts().get("AGENT_PUBLISHED"));
    }

    @Test void staleRecreatedSourceIsNeitherAnEmptyResultNorANewBinding() throws Exception {
        db.update("insert into runtime_agent values ('bot',null,null)");
        db.update("insert into runtime_agent_config_version values (1,'bot','DRAFT',?)", config(111,"erp"));
        db.update("insert into runtime_workflow values ('flow',null,null,?)", graph(read("before",11)));
        var report = subject.inspect(erp);
        assertFalse(report.complete());
        assertTrue(report.counts().isEmpty());
    }

    @Test void unreadableOrMissingEvidenceFailsClosed() throws Exception {
        db.update("insert into runtime_workflow values ('draft',null,null,?)", graph(subFlow(10L)));
        assertFalse(subject.inspect(erp).complete());
        db.update("update runtime_workflow set graph_spec_json=null");
        assertTrue(subject.inspect(erp).complete());
        db.update("insert into runtime_workflow_version values (1,'draft','RETIRED',null)");
        assertFalse(subject.inspect(erp).complete());
        db.update("update runtime_workflow_version set graph_spec_snapshot_json=?",graph(read("wms",22)));
        assertTrue(subject.inspect(erp).complete());
        db.update("insert into runtime_agent_config_version values (1,'bot','DRAFT','{')");
        assertFalse(subject.inspect(erp).complete());
        assertThrows(IllegalArgumentException.class, () -> subject.inspect(new Query(-1L,"erp")));
        assertThrows(IllegalArgumentException.class, () -> subject.inspect(new Query(11L," ")));
    }

    @Test void latePageAndUnrelatedPropertiesAreNotLostOrCounted() throws Exception {
        db.update("insert into runtime_agent values ('bot',null,null)");
        for (int i=1; i<=64; i++) {
            db.update("insert into runtime_agent_config_version values (?,'bot','ARCHIVED',?)",i,"{\"notes\":\"erp\"}");
        }
        db.update("insert into runtime_agent_config_version values (65,'bot','ACTIVE',?)",config(11,"erp"));
        assertEquals(Map.of("AGENT_PUBLISHED",1L),subject.inspect(erp).counts());
    }

    @Test void brokenUnrelatedProjectDraftsDoNotHidePinsOrBlockEmptyProjects() throws Exception {
        db.update("insert into runtime_agent values ('foreign',22,'wms')");
        db.update("insert into runtime_agent_config_version values (1,'foreign','DRAFT','{')");
        db.update("insert into runtime_workflow values ('other',22,'wms','{'),('child',null,null,null)");
        db.update("insert into runtime_workflow_version values (10,'child','RETIRED',?)", graph(read("erp",11)));
        db.update("insert into runtime_agent_workflow_tool values ('foreign',1,'child',10)");
        var unrelated = subject.inspect(new Query(33L, "crm"));
        assertTrue(unrelated.complete());
        assertTrue(unrelated.counts().isEmpty());
        var pinned = subject.inspect(erp);
        assertTrue(pinned.complete());
        assertEquals(Map.of("WORKFLOW_HISTORY",1L,"AGENT_DRAFT",1L), pinned.counts());
        db.update("update runtime_agent set project_id=null,project_code=null");
        assertFalse(subject.inspect(erp).complete());
    }

    private String config(long id,String code) throws Exception {
        var s = new AgentBusinessSystem(id,code,new AgentCapabilityScope(code,"CUSTOM","READ",Map.of(),
                Set.of("CAPABILITY:query"),Set.of()));
        return json.writeValueAsString(Map.of("businessDiscovery",Map.of("sourceVersion", 2, "ownerEnabled", false, "systems", List.of(s))));
    }

    private String graph(GraphSpec.Node... nodes) throws Exception {
        return json.writeValueAsString(GraphSpec.builder().nodes(List.of(nodes)).build());
    }

    private GraphSpec.Node read(String code,long id) {
        String digest = "a".repeat(64);
        return GraphSpec.Node.builder().id(UUID.randomUUID().toString()).type("TOOL")
                .ref(GraphSpec.CapabilityRef.builder().projectCode(code).kind("TOOL")
                        .qualifiedName("internal-read:" + code + ":CAPABILITY:query")
                        .assetType("INTERNAL_READ").contractHash(digest).build())
                .config(Map.of("businessBinding",Map.of("projectId",id,"projectCode",code,"version",digest,
                        "key","CAPABILITY:query"),"inputMapping",Map.of())).build();
    }

    private GraphSpec.Node subFlow(Long versionId) {
        return GraphSpec.Node.builder().id("ref").type("SUB_WORKFLOW").config(Map.of("workflowId","child","versionId",versionId)).build();
    }
}
