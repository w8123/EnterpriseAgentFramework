package com.enterprise.ai.capability.internal;

import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.common.capability.HttpApiConsoleContracts.McpContractView;
import com.enterprise.ai.common.capability.InputDefaultPolicy.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InputDefaultPolicyServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final CapabilityToolLookupService methods = mock(CapabilityToolLookupService.class);
    private final HttpApiCatalogService apis = mock(HttpApiCatalogService.class);
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:input_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
    private final InputDefaultPolicyService service = new InputDefaultPolicyService(methods,apis,json,db);
    private final String hash = "f".repeat(64);
    private final Request method = new Request("engineering","CAPABILITY","engineering.summary",null);

    InputDefaultPolicyServiceTest() {
        db.execute("create table capability_scan_project(project_code varchar(96) primary key)");
        db.execute("insert into capability_scan_project values('engineering')");
        db.execute("""
                create table capability_input_default_policy (
                    project_code varchar(96), source_kind varchar(24),source_ref varchar(768),
                    source_key char(64) unique,contract_hash char(64),environment varchar(128),
                    revision bigint, fields_json text, updated_at datetime)
                """);
    }

    @Test void staleEditorCannotInsertAPolicyAfterOwnerDisappears() {
        sdk("READ_ONLY", hash);
        var old = select(method, "period");
        db.update("delete from capability_scan_project");
        clearInvocations(methods);
        assertThrows(ResponseStatusException.class, () -> service.replace(old));
        verifyNoInteractions(methods);
        assertEquals(0, db.queryForObject("select count(*) from capability_input_default_policy", Integer.class));
    }

    private void sdk(String risk, String revision) {
        when(methods.getToolDefinition(method.sourceRef())).thenReturn(Map.of(
                "projectCode",method.projectCode(),"qualifiedName",method.sourceRef(),"enabled",true,
                "sourceAvailability","READY","assetType","BUSINESS_METHOD","contractHash",hash,
                "executionRevision",revision,"sideEffect",risk,"parametersJson","""
                [{"name":"period","type":"string","location":"BODY","metadata":{"enum":["DAY","MONTH"]}},
                 {"name":"details","type":"boolean","location":"QUERY"},
                 {"name":"maxItems","type":"integer","location":"BODY","metadata":{"minimum":1,"maximum":3}},
                 {"name":"userId","type":"boolean","location":"BODY"},
                 {"name":"access_token","type":"boolean","location":"QUERY"},
                 {"name":"secretFlag","type":"boolean","location":"BODY"},
                 {"name":"hide","type":"boolean","location":"BODY","metadata":{"sensitive":true}},
                 {"name":"hidden","type":"boolean","location":"BODY","metadata":{"sensitive":"TRUE"}},
                 {"name":"itemId","type":"integer","location":"QUERY","metadata":{"minimum":1,"maximum":5}},
                 {"name":"region","type":"string","location":"QUERY","metadata":{"enum":["A","B"],"dictType":"places"}},
                 {"name":"must","type":"boolean","location":"QUERY","required":true},
                 {"name":"send","type":"boolean","location":"HEADER"},
                 {"name":"blob","type":"object","location":"BODY"},
                 {"name":"note","type":"string","location":"BODY"}]
                """));
    }

    private Request select(Request r, String key) {
        var policy = service.read(r);
        return new Request(r.projectCode(),r.sourceKind(),r.sourceRef(),
                new Change(policy.revision(),policy.contractHash(),List.of(new Selection(key,"统计粒度",true))));
    }

    @Test void onlyCanonicalReadOnlyMethodFactsCanEnableDefaults() {
        for (String effect : List.of("NONE", "READ", "WRITE")) {
            sdk(effect, hash);
            assertTrue(service.read(method).fields().isEmpty());
            assertThrows(ResponseStatusException.class, () -> service.replace(select(method, "period")));
        }
    }

    @Test void sdkOnlyAcceptsExplicitFiniteSafeOptionalFieldsAndPinsExecutionRevision() {
        sdk("READ_ONLY", hash);
        var policy = service.read(method);
        assertNull(policy.enabledOnly());
        assertEquals(List.of("period","details","maxItems"),policy.fields().stream().map(Field::key).toList());
        assertEquals(List.of(1,2,3),policy.fields().get(2).values());
        assertThrows(ResponseStatusException.class, () -> service.replace(select(method,"userId")));
        var first = select(method,"period");
        assertEquals(1,service.replace(first).revision());
        var batch = Map.of(method.sourceRef(), methods.getToolDefinition(method.sourceRef()));
        assertEquals(List.of(service.read(method).enabledOnly()), service.enabledDefaults("engineering", batch, Map.of()));
        assertTrue(service.enabledDefaults("other", batch, Map.of()).isEmpty());
        assertEquals(List.of("DAY","MONTH"),service.read(method).enabledOnly().fields().get(0).values());
        assertThrows(ResponseStatusException.class, () -> service.replace(first));
        var old = select(method,"details");
        sdk("READ_ONLY","b".repeat(64));
        assertNull(service.read(method).enabledOnly());
        assertTrue(service.enabledDefaults("engineering",
                Map.of(method.sourceRef(),methods.getToolDefinition(method.sourceRef())), Map.of()).isEmpty());
        assertThrows(ResponseStatusException.class, () -> service.replace(old));
        sdk("WRITE",hash);
        assertTrue(service.read(method).fields().isEmpty());
        assertThrows(ResponseStatusException.class, () -> service.replace(select(method,"details")));
    }

    @Test void acceptedApiHasIndependentSourceAndDoesNotOfferPathParameters() throws Exception {
        var api = new Request("courses","HTTP_API","http-api:courses:test:list",null);
        var schema = json.readTree("""
                {"identity":{"method":"GET","routeTemplate":"/v1/{code}"},"sideEffect":"READ_ONLY",
                 "parameters":[{"name":"code","location":"PATH","schema":{"type":"boolean"}},
                 {"name":"period","location":"QUERY","schema":{"type":"string","enum":["DAY","MONTH"]}}],
                 "authentication":{"state":"NONE"},
                 "responses":[{"contentTypes":["application/json"],"schema":{"type":"object"}}]}
                """);
        when(apis.mcpContract(api.sourceRef())).thenReturn(new McpContractView(1,9L,api.sourceRef(),11L,
                api.projectCode(),"test","GET","/v1/{code}",true,"ACCEPTED",null,hash,hash,"r1",schema,
                true,null,false,null,null,Map.of()));
        sdk("READ_ONLY", hash);
        service.replace(select(method,"period"));
        assertNull(service.read(api).enabledOnly());
        assertThrows(ResponseStatusException.class, () -> service.replace(select(api,"code")));
        var saved = service.replace(select(api,"period"));
        assertEquals(List.of(saved.enabledOnly()), service.enabledDefaults(api.projectCode(), Map.of(),
                Map.of(api.sourceRef(), apis.mcpContract(api.sourceRef()))));
        assertEquals("test",saved.environment());
        assertEquals(1,saved.enabledOnly().fields().size());
        assertNotEquals(saved.contractHash(),service.read(method).contractHash());
        assertTrue(service.read(new Request("other","HTTP_API",api.sourceRef(),null)).fields().isEmpty());
        var reset = new Request("courses","HTTP_API",api.sourceRef(),new Change(1L,saved.contractHash(),List.of()));
        assertNull(service.replace(reset).enabledOnly());
        assertNotNull(service.read(method).enabledOnly());
    }
}
