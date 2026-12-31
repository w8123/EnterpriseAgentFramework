package com.enterprise.ai.control.compat;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectRemovalGuardTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ProjectRemovalGuard.Target target = new ProjectRemovalGuard.Target(5,"orders");

    @Test void refusesWrongSourceIncompleteOrMalformedCounts() throws Exception {
        for (String bad : List.of(
                "{\"projectId\":5,\"projectCode\":\"orders\",\"complete\":false,\"counts\":{}}",
                "{\"projectId\":6,\"projectCode\":\"orders\",\"complete\":true,\"counts\":{}}",
                "{\"projectId\":5,\"projectCode\":\"stock\",\"complete\":true,\"counts\":{}}",
                "{\"projectId\":5,\"projectCode\":\"orders\",\"complete\":true}",
                "{\"projectId\":5,\"projectCode\":\"orders\",\"complete\":true,\"counts\":{\"AGENT_DRAFT\":-1}}",
                "{\"projectId\":5,\"projectCode\":\"orders\",\"complete\":true,\"counts\":{\"SECRET_ID\":7}}")) {
            assertThrows(IllegalStateException.class, () -> ProjectRemovalGuard.verifiedCounts(target,json.readTree(bad)));
        }
    }

    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final ProjectRemovalGuard service = new ProjectRemovalGuard(runtime,mock(InternalServiceAuthSigner.class),db,json);

    @BeforeEach void setUp() throws Exception {
        for (String table : List.of("internal_tool_release","mcp_client","mcp_employee_access","mcp_write_approval",
                "a2a_publication","external_user_binding","embed_session","project_access_rule","project_resource_grant",
                "platform_user_role","tool_acl","project_page","business_write_target","embed_app_grant")) {
            db.execute("create table control_"+table+"(project_id bigint,project_code varchar(96),enabled int,"
                    +"app_id varchar,status varchar,lifecycle_status varchar,state varchar,expires_at timestamp,"
                    +"scope_type varchar,scope_value varchar,pending_key varchar,systems_json varchar)");
        }
        db.execute("""
                create table control_prompt_template(project_id bigint, project_code varchar(96),
                  resource_mode varchar(16) not null, status varchar(32) not null, latest_version int not null)
                """);
        when(runtime.projectRemovalImpact(any(),any())).thenReturn(json.readTree(
                "{\"projectId\":5,\"projectCode\":\"orders\",\"complete\":true,\"counts\":{}}"));
    }

    @Test void projectPromptsProtectBothIdentitiesWithoutCountingVersionsIndependentOrArchivedTemplates() throws Exception {
        db.update("""
                insert into control_prompt_template values
                  (null,null,'INDEPENDENT','ACTIVE',1), (5,'orders','PROJECT','ARCHIVED',6),
                  (6,'stock','PROJECT','ACTIVE',2)
                """);
        assertTrue(service.inspect(target,7).isEmpty());
        db.update("insert into control_prompt_template values(5,'orders','PROJECT','ACTIVE',9)");
        assertEquals(Map.of("PROJECT_PROMPT",1L), service.inspect(target,7));
        db.update("""
                insert into control_prompt_template values
                  (null,'orders','PROJECT','ACTIVE',2), (5,'conflicting','PROJECT','ACTIVE',3)
                """);
        assertEquals(Map.of("PROJECT_PROMPT",3L), service.inspect(target,7));
        assertEquals(6, db.queryForObject("select count(*) from control_prompt_template", Integer.class));
    }

    @Test void pendingExecutingAndUnrecognizedWriteReceiptsBlockButTerminalStatesReleaseTheProject() throws Exception {
        db.update("""
                insert into control_mcp_write_approval(project_id,project_code,state) values
                (5,'other','PENDING'),(7,'orders','EXECUTING'),(5,'orders','APPROVED'),
                (5,'orders','UNKNOWN'),(5,'orders',null),(5,'orders','FUTURE_STATE'),
                (7,'other','PENDING'),(5,'orders','SUCCEEDED'),(5,'orders','FAILED'),
                (5,'orders','REJECTED'),(5,'orders','EXPIRED')
                """);
        assertEquals(Map.of("MCP", 6L), service.inspect(target, 7));
        db.update("update control_mcp_write_approval set state='FAILED' where project_id=5 or project_code='orders'");
        assertTrue(service.inspect(target, 7).isEmpty());
    }

    @Test void indirectHostAndUnresolvedReceiptsBlockWithoutExposingOtherOwners() throws Exception {
        grant(8, "host", "ACTIVE", "{\"read\":[\"orders\",\"stock\"],\"write\":[]}");
        db.update("insert into control_business_write_target(project_code,pending_key) values('orders','pending'),('orders',null)");
        db.update("insert into control_project_access_rule(project_code,enabled) values('other',1),('orders',0)");
        db.update("insert into control_mcp_employee_access(project_id,project_code,enabled) values(5,'orders',1)");
        db.update("insert into control_project_page(project_code,lifecycle_status) values('orders','ARCHIVED')");
        assertEquals(Map.of("BUSINESS_WRITE",1L,"HOST_GRANT",1L,"MCP",1L), service.inspect(target,7));
        db.update("update control_embed_app_grant set status='REVOKED'");
        db.update("update control_business_write_target set pending_key=null");
        db.update("update control_mcp_employee_access set enabled=0");
        assertTrue(service.inspect(target,7).isEmpty());
        assertEquals(2,db.queryForObject("select count(*) from control_business_write_target",Integer.class));
    }

    @Test void countsEachLiveGrantOnceAcrossHostReadAndWrite() throws Exception {
        String other = "{\"read\":[\"stock\"],\"write\":[\"orders-archive\"]}";
        grant(8, "host", "ACTIVE", other);
        grant(9, "another", "PENDING", other);
        grant(5, "orders", "REVOKED", "[\"orders\"]");
        assertTrue(service.inspect(target, 7).isEmpty());

        grant(8, "host", "PENDING", "{\"read\":[],\"write\":[\"orders\"]}");
        assertEquals(Map.of("HOST_GRANT", 1L), service.inspect(target, 7));
        grant(5, "renamed", "ACTIVE", other);
        grant(9, "orders", "PENDING", other);
        assertEquals(Map.of("HOST_GRANT", 3L), service.inspect(target, 7));
        grant(5, "orders", "ACTIVE", "{\"read\":[\"orders\"],\"write\":[\"orders\"]}");
        grant(8, "host", "ACTIVE", "{\"read\":[\"orders\"],\"write\":[\"orders\"]}");
        assertEquals(Map.of("HOST_GRANT", 5L), service.inspect(target, 7));
    }

    @Test void refusesUnverifiableScopesEvenAfterAMatchWithoutLeakingGrantDetails() {
        grant(8, "private-host", "PENDING", null);
        for (String invalid : Arrays.asList(null, "", "null", "bad", "[\"orders\"]", "{}",
                "{\"read\":[\"orders\"]}", "{\"write\":[\"orders\"]}",
                "{\"read\":[\"stock\"],\"write\":[],\"other\":[\"orders\"]}",
                "{\"read\":[],\"write\":[]}", "{\"read\":false,\"write\":[\"orders\"]}",
                "{\"read\":[\"orders\"],\"write\":\"stock\"}",
                "{\"read\":[1],\"write\":[]}", "{\"read\":[\"orders\"],\"write\":[null]}",
                "{\"read\":[\"orders\",{}],\"write\":[]}", "{\"read\":[],\"write\":[\" \"]}",
                "{\"read\":[\"bad/code\"],\"write\":[]}", "{\"read\":[\"a\",\"a\"],\"write\":[]}",
                "{\"read\":[\"" + "x".repeat(97) + "\"],\"write\":[]}",
                "{\"read\":[],\"write\":[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\",\"g\",\"h\",\"i\"]}",
                "{\"read\":[\"private-system\"],\"read\":[],\"write\":[\"stock\"]}",
                "{\"read\":[\"stock\"],\"write\":[]} {}")) {
            db.update("update control_embed_app_grant set systems_json=?", invalid);
            assertInvalidScope();
        }
        db.update("update control_embed_app_grant set project_id=5, status='ACTIVE', systems_json='[]'");
        assertInvalidScope();
    }

    private void assertInvalidScope() {
        var error = assertThrows(IllegalStateException.class, () -> service.inspect(target, 7));
        assertEquals("宿主授权范围无法核对", error.getMessage());
        assertNull(error.getCause());
    }

    private void grant(long id, String code, String status, String scope) {
        db.update("insert into control_embed_app_grant(project_id,project_code,status,systems_json) values(?,?,?,?)",
                id, code, status, scope);
    }
}
