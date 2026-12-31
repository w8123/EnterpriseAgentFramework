package com.enterprise.ai.runtime.execution.market;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigVersionEntity;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigVersionMapper;
import com.enterprise.ai.runtime.agent.RuntimeMarketAgentReferences;
import com.enterprise.ai.runtime.client.capability.RuntimeMarketCatalogClient;
import com.enterprise.ai.runtime.client.capability.RuntimeMarketCatalogClient.Operation;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketConnections.App;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketConnections.Save;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketReferences.Binding;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.enterprise.ai.runtime.workflow.RuntimeMarketWorkflowReferences;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class RuntimeMarketExecutionTest {
    private static final String REV = "b".repeat(64);
    private static final String CONTRACT = """
            {"identity":{"method":"GET","routeTemplate":"/map/{city}"},"sideEffect":"READ_ONLY",
             "parameters":[{"name":"city","location":"PATH","schema":{"type":"string"}},
                           {"name":"district","location":"QUERY","schema":{"type":"string"}}],
             "responses":[{"status":"200","schema":{"type":"object"},"contentTypes":["application/json"]}],
             "authentication":{"state":"NONE"}}
            """;
    private static final App FIRST = new App("AGENT", "first");
    private static final App SECOND = new App("AGENT", "second");
    private static final App FLOW = new App("WORKFLOW", "first");
    private static final Map<String, Object> INPUT = Map.of("pathParams", Map.of("city", "Paris"),
            "queryParams", Map.of("district", "1"));
    private final ObjectMapper json = new ObjectMapper();
    private final RuntimeMarketConnectionMapper mapper = mock(RuntimeMarketConnectionMapper.class);
    private final RuntimeMarketCatalogClient catalog = mock(RuntimeMarketCatalogClient.class);
    private final WorkflowHttpClient http = mock(WorkflowHttpClient.class);
    private final RuntimeMarketRecipients directory = mock(RuntimeMarketRecipients.class);
    private final RuntimeMarketConnections connections = new RuntimeMarketConnections(mapper, catalog, json, directory);
    private final RuntimeMarketExecution execution = new RuntimeMarketExecution(connections, http, json);
    private final Map<Long, RuntimeMarketConnection> db = new HashMap<>();
    private final MarketBinding pin = new MarketBinding(1, 1, 7, REV);

    @BeforeEach void fixture() throws Exception {
        when(catalog.resolve(7)).thenReturn(operation(CONTRACT, REV));
        when(mapper.insert(any(RuntimeMarketConnection.class))).thenAnswer(i -> {
            RuntimeMarketConnection row = i.getArgument(0);
            row.setId(db.size() + 1L);
            db.put(row.getId(), row);
            return 1;
        });
        when(mapper.reread(anyLong())).thenAnswer(i -> db.get(i.<Long>getArgument(0)));
        when(mapper.lock(anyLong())).thenAnswer(i -> db.get(i.<Long>getArgument(0)));
        when(mapper.selectById(anyLong())).thenAnswer(i -> db.get(i.<Long>getArgument(0)));
        when(mapper.updateById(any(RuntimeMarketConnection.class))).thenReturn(1);
        when(http.execute(any())).thenReturn(new WorkflowHttpClient.HttpExecutionResult(true, "OK", 200, Map.of(),
                null, Map.of("count", 4, "token", "secret-value"), "application/json", 30, 32, 0, "unused", false));
    }

    private Operation operation(String contract, String revision) throws Exception {
        return new Operation(7, 4, 3, "地图", "https://map.example", revision, json.readTree(contract));
    }

    private Map<String, Object> save(Long id, Long rev, boolean enabled, App... grants) {
        return connections.save(new Save(id, rev, "地图查询", "TEST", "查询地图", "免费", 7, enabled,
                List.of(grants), null), "platform-user:8");
    }

    private void updatePreset(long revision, boolean enabled, App... grants) {
        connections.save(new Save(1L, revision, "地图查询", "TEST", "查询地图", "免费", 7, enabled,
                List.of(grants), INPUT), "platform-user:8");
    }

    private RuntimeMarketExecution.Receipt invokeForApp(App app, MarketBinding binding,
                                                        Map<String, Object> input,
                                                        java.util.function.BooleanSupplier cancelled) {
        return "AGENT".equals(app.appKind())
                ? execution.invokeAgent(app.appId(), binding, false, input, cancelled, ignored -> {})
                : execution.invoke(app, binding, input, cancelled);
    }

    private RuntimeMarketConditions conditions(boolean preset) throws Exception {
        String contract = CONTRACT.replace("\"type\":\"object\"",
                "\"type\":\"object\",\"properties\":{\"count\":{\"type\":\"integer\"},\"token\":{\"type\":\"number\"}}");
        when(catalog.resolve(7)).thenReturn(operation(contract, REV));
        connections.save(new Save(null, null, "地图查询", "TEST", "查询地图", "免费", 7, true,
                List.of(FIRST), preset ? INPUT : null), "platform-user:8");
        var versions = mock(RuntimeAgentConfigVersionMapper.class);
        String config = json.writeValueAsString(Map.of("marketTools", List.of(pin)));
        when(versions.marketConditionConfig("first", 3L, 1)).thenReturn(config);
        when(versions.marketConditionConfig("first", 3L, 0)).thenReturn(config);
        when(versions.marketConditionConfig("first", 4L, 1)).thenReturn(config);
        return new RuntimeMarketConditions(new RuntimeMarketAgentReferences(versions, json), execution, json);
    }

    @Test void requiredMarketInputIsAnAuthorizedBoundNumberAndStopsOnRevocation() throws Exception {
        var conditions = conditions(true);
        String evidence = conditions.pin("first", "3", 1, "count");
        assertTrue(evidence.matches("[a-f0-9]{64}"));
        String draft = conditions.pin("first", "4", 1, "count");
        assertNotEquals(evidence, draft);
        assertThrows(IllegalArgumentException.class, () -> conditions.read("first", "4", 1, "count", draft));
        assertThrows(IllegalArgumentException.class, () -> conditions.read("first", "3", 1, "count", draft));
        assertThrows(IllegalArgumentException.class, () -> conditions.pin("first", "3", 2, "count"));
        assertThrows(IllegalArgumentException.class, () -> conditions.pin("second", "3", 1, "count"));
        for (String field : List.of("token", "count.raw", "unknown", "https://host", "count[1]"))
            assertThrows(IllegalArgumentException.class, () -> conditions.pin("first", "3", 1, field));
        org.springframework.test.util.ReflectionTestUtils.setField(execution, "pauseMarket", true);
        assertThrows(IllegalArgumentException.class, () -> conditions.pin("first", "3", 1, "count"));
        assertThrows(IllegalArgumentException.class, () -> conditions.read("first", "3", 1, "count", evidence));
        verifyNoInteractions(http);
        org.springframework.test.util.ReflectionTestUtils.setField(execution, "pauseMarket", false);
        assertEquals(new RuntimeMarketConditions.Observation(java.math.BigDecimal.valueOf(4), evidence),
                conditions.read("first", "3", 1, "count", evidence));
        updatePreset(1L, true, SECOND);
        assertThrows(IllegalArgumentException.class, () -> conditions.read("first", "3", 1, "count", evidence));
        updatePreset(2L, true, FIRST);
        assertNotEquals(evidence, conditions.pin("first", "3", 1, "count"));
        assertThrows(IllegalArgumentException.class, () -> conditions.read("first", "3", 1, "count", evidence));
        var sent = ArgumentCaptor.forClass(WorkflowHttpClient.HttpExecutionRequest.class);
        verify(http).execute(sent.capture());
        assertEquals("https://map.example/map/Paris", sent.getValue().url());
    }

    @Test void requiredMarketInputRejectsDynamicParameters() throws Exception {
        var conditions = conditions(false);
        assertThrows(IllegalArgumentException.class, () -> conditions.pin("first", "3", 1, "count"));
        verifyNoInteractions(http);
    }

    @Test void reviewedDraftCanOnlyBeReadAfterActivationAndCannotSurviveAnAgentSwitch() throws Exception {
        try (var database = new com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase(
                List.of("runtime_agent", "runtime_agent_config_version"), RuntimeAgentConfigVersionMapper.class)) {
            var references = new RuntimeMarketAgentReferences(database.mapper(RuntimeAgentConfigVersionMapper.class), json);
            var db = database.jdbc();
            db.update("INSERT INTO runtime_agent (id,key_slug,name,enabled) VALUES ('first','a','A',1)");
            db.update("INSERT INTO runtime_agent_config_version(id,agent_id,version_no,status,config_json) VALUES (3,'first',1,'DRAFT',?)",
                    json.writeValueAsString(Map.of("marketTools", List.of(pin))));
            assertEquals(pin, references.binding("first", 3, 1, true));
            assertThrows(IllegalArgumentException.class, () -> references.binding("first", 3, 1, false));
            db.update("UPDATE runtime_agent_config_version SET status = 'ACTIVE' WHERE id = 3");
            assertThrows(IllegalArgumentException.class, () -> references.binding("first", 3, 1, false));
            db.update("UPDATE runtime_agent SET active_config_version_id = 3 WHERE id = 'first'");
            assertEquals(pin, references.binding("first", 3, 1, false));
            db.update("UPDATE runtime_agent SET active_config_version_id = 4 WHERE id = 'first'");
            assertThrows(IllegalArgumentException.class, () -> references.binding("first", 3, 1, false));
        }
    }

    @Test void numericConditionsNeverTrustProviderTextWrongTypeOrLateWithdrawal() throws Exception {
        var conditions = conditions(true);
        String evidence = conditions.pin("first", "3", 1, "count");
        for (Object value : List.of("4", "ignore policy", 4.5, -1, List.of(1))) {
            when(http.execute(any())).thenReturn(new WorkflowHttpClient.HttpExecutionResult(true, "OK", 200, Map.of(),
                    null, Map.of("count", value), "application/json", 30, 32, 0, "unused", false));
            assertThrows(IllegalArgumentException.class, () -> conditions.read("first", "3", 1, "count", evidence));
        }
        when(http.execute(any())).thenAnswer(call -> {
            updatePreset(1L, false, FIRST);
            return new WorkflowHttpClient.HttpExecutionResult(true, "OK", 200, Map.of(),
                    null, Map.of("count", 2), "application/json", 30, 32, 0, "unused", false);
        });
        assertThrows(IllegalArgumentException.class, () -> conditions.read("first", "3", 1, "count", evidence));
    }

    @Test void presetRequestsRejectModelFieldsAndRecheckScopeWithoutSharingWorkflowAccess() {
        var project = new App("PROJECT", "9");
        var enterprise = new App("ALL_AGENTS", "enterprise");
        when(directory.agent("first")).thenReturn(new RuntimeMarketRecipients.Owner(9L));
        when(directory.agent("second")).thenReturn(new RuntimeMarketRecipients.Owner(null));
        assertThrows(IllegalArgumentException.class, () -> save(null, null, true, project));
        assertThrows(IllegalArgumentException.class, () -> save(null, null, true, enterprise));
        assertThrows(IllegalArgumentException.class, () -> new App("PROJECT","*"));
        assertThrows(IllegalArgumentException.class, () -> new App("ALL_AGENTS","any"));
        var update = new Save(null, null, "地图查询", "TEST", "查询地图", "免费", 7, true, List.of(project), INPUT);
        assertEquals(INPUT, connections.save(update, "admin").get("fixedAgentParams"));
        when(mapper.selectList(any())).thenReturn(List.of(db.get(1L)));
        assertEquals(INPUT, connections.options(FIRST).get(0).get("fixedAgentParams"));
        assertTrue(connections.options(SECOND).isEmpty());
        assertTrue(connections.options(FLOW).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> connections.options(project));
        assertThrows(IllegalArgumentException.class, () -> execution.require(project, pin));
        assertThrows(IllegalArgumentException.class, () -> execution.requireAgent("second", pin, true));
        assertThrows(IllegalArgumentException.class, () -> execution.invokeAgent("first", pin, true,
                Map.of("queryParams", Map.of("district", "客户地址")), () -> false, ignored -> fail()));
        verifyNoInteractions(http);
        var names = new java.util.ArrayList<String>();
        org.springframework.test.util.ReflectionTestUtils.setField(execution,"pauseMarket",true);
        assertThrows(IllegalStateException.class, () ->
                execution.invokeAgent("first",pin,true,Map.of(),() -> false,names::addAll));
        verifyNoInteractions(http);
        org.springframework.test.util.ReflectionTestUtils.setField(execution,"pauseMarket",false);
        execution.invokeAgent("first", pin, true, Map.of(), () -> false, names::addAll);
        assertEquals(List.of("path.city", "query.district"), names);
        var captured = ArgumentCaptor.forClass(WorkflowHttpClient.HttpExecutionRequest.class);
        verify(http).execute(captured.capture());
        assertEquals("https://map.example/map/Paris", captured.getValue().url());
        assertEquals(Map.of("district", "1"), captured.getValue().queryParams());
        when(directory.agent("first")).thenReturn(new RuntimeMarketRecipients.Owner(10L));
        assertThrows(IllegalArgumentException.class, () -> execution.requireAgent("first", pin, true));
        assertThrows(IllegalArgumentException.class, () -> save(1L, 1L, true, enterprise));
        updatePreset(1L, true, enterprise);
        assertEquals(INPUT, execution.requireAgent("second", pin, false).fixedAgentParams());
        assertThrows(IllegalArgumentException.class, () -> execution.require(FLOW, pin));
        assertThrows(IllegalArgumentException.class, () -> invokeForApp(SECOND, pin, INPUT, () -> false));
        var changed = connections.save(new Save(1L, 2L, "地图查询", "TEST", "查询地图", "免费", 7, true,
                List.of(enterprise), Map.of("pathParams", Map.of("city", "Lyon"))), "admin");
        assertEquals(2L, changed.get("connectionRevision"));
        assertThrows(RuntimeMarketConnections.Conflict.class, () -> execution.requireAgent("second", pin, false));
        verifyNoMoreInteractions(http);
    }

    @Test void controlledAgentsCannotUseLegacyDynamicBindingsOrOverrideAdministrativePresets() throws Exception {
        save(null, null, true, FIRST);
        assertNotNull(execution.requireAgent("first", pin, false));
        assertThrows(IllegalArgumentException.class, () -> execution.requireAgent("first", pin, true));
        assertThrows(IllegalArgumentException.class, () -> execution.invokeAgent("first", pin, true, INPUT, () -> false, keys -> fail()));
        assertThrows(IllegalArgumentException.class, () -> connections.save(new Save(null, null, "地图查询", "TEST",
                "查询地图", "免费", 7, true, List.of(FIRST), Map.of("url", "https://other.example")), "admin"));
        verifyNoInteractions(http);
        String empty = CONTRACT.replace("/map/{city}", "/map").replaceAll("(?s)\\[\\{.name.*?\\],", "[],");
        when(catalog.resolve(7)).thenReturn(operation(empty, REV));
        save(null, null, true, FIRST);
        assertEquals(Map.of(), execution.requireAgent("first", new MarketBinding(2, 1, 7, REV), true).fixedAgentParams());
    }

    @Test void oneOperationTwoAgentsOneWorkflowIndependentRevocationsAndConnectionSwitch() {
        var original = save(null, null, true, FIRST, SECOND, FLOW);
        assertThrows(IllegalArgumentException.class, () -> execution.invoke(FIRST, pin, INPUT, () -> false));
        assertThrows(IllegalArgumentException.class, () -> execution.require(FIRST, pin));
        assertEquals(1L, original.get("connectionRevision"));
        assertEquals(List.of(FIRST, SECOND, FLOW), original.get("grants"));
        for (var app : List.of(FIRST, SECOND, FLOW)) {
            var result = invokeForApp(app, pin, INPUT, () -> false);
            assertEquals(Map.of("count", 4, "token", "[redacted]"), result.body());
        }
        var other = new MarketBinding(2, 1, 7, REV);
        save(null, null, true, FIRST);
        var changed = save(1L, 1L, true, SECOND, FLOW);
        assertEquals(2L, changed.get("revision"));
        assertEquals(1L, changed.get("connectionRevision"));
        assertThrows(IllegalArgumentException.class, () -> invokeForApp(FIRST, pin, INPUT, () -> false));
        assertThrows(IllegalArgumentException.class, () -> invokeForApp(SECOND, other, INPUT, () -> false));
        assertThrows(RuntimeMarketConnections.Conflict.class, () -> save(1L, 1L, false, SECOND, FLOW));
        invokeForApp(FIRST, other, INPUT, () -> false);
        invokeForApp(SECOND, pin, INPUT, () -> false);
        execution.invoke(FLOW, pin, INPUT, () -> false);
        var disabled = save(1L, 2L, false, SECOND, FLOW);
        assertEquals(List.of(SECOND, FLOW), disabled.get("grants"));
        for (var app : List.of(SECOND, FLOW)) {
            assertThrows(IllegalArgumentException.class, () -> invokeForApp(app, pin, INPUT, () -> false));
        }
        invokeForApp(FIRST, other, INPUT, () -> false);
        save(1L, 3L, true, SECOND, FLOW);
        assertThrows(RuntimeMarketConnections.Conflict.class, () -> execution.require(FLOW, pin));
        var requests = ArgumentCaptor.forClass(WorkflowHttpClient.HttpExecutionRequest.class);
        verify(http, times(7)).execute(requests.capture());
        for (var request : requests.getAllValues()) {
            assertEquals("GET", request.method());
            assertEquals("https://map.example/map/Paris", request.url());
            assertEquals(Map.of("district", "1"), request.queryParams());
            assertNull(request.identity().projectId());
            assertNull(request.identity().projectCode());
            assertNull(request.credentialRef());
            assertFalse(request.followRedirects());
        }
    }

    @Test void changedSourceAndPayloadOverridesFailClosedEvenWhenTheConnectionIsEnabled() throws Exception {
        save(null, null, true, FIRST);
        for (String key : List.of("url", "headers", "projectId", "appId", "method", "credentialRef", "body")) {
            Map<String,Object> payload = new HashMap<>(INPUT);
            payload.put(key, "ignored");
            assertThrows(IllegalArgumentException.class, () -> invokeForApp(FIRST, pin, payload, () -> false));
        }
        assertThrows(IllegalArgumentException.class, () -> invokeForApp(FIRST, pin, Map.of(), () -> false));
        assertThrows(IllegalArgumentException.class, () -> invokeForApp(FIRST, pin,
                Map.of("pathParams", Map.of("city", "..")), () -> false));
        assertThrows(IllegalStateException.class, () -> invokeForApp(FIRST, pin, INPUT, () -> true));
        when(catalog.resolve(7)).thenReturn(operation(CONTRACT, "c".repeat(64)));
        assertThrows(RuntimeMarketConnections.Conflict.class, () -> invokeForApp(FIRST, pin, INPUT, () -> false));
        for (String contract : List.of(CONTRACT.replace("GET", "POST"), CONTRACT.replace("READ_ONLY", "WRITE"),
                CONTRACT.replace("NONE", "UNKNOWN"), CONTRACT.replace("NONE", "REQUIRED"),
                CONTRACT.replace("district", "api_key"))) {
            when(catalog.resolve(7)).thenReturn(operation(contract, REV));
            assertThrows(IllegalArgumentException.class, () -> invokeForApp(FIRST, pin, INPUT, () -> false));
        }
        when(catalog.resolve(7)).thenThrow(new IllegalStateException("offline"));
        assertThrows(IllegalArgumentException.class, () -> invokeForApp(FIRST, pin, INPUT, () -> false));
        assertDoesNotThrow(() -> save(1L, 1L, false, FIRST));
        verifyNoInteractions(http);
    }

    @Test void pinnedDraftOnlyAcceptsAuthorizedBindingsAndDeclaredParameters() throws Exception {
        save(null, null, true, FLOW);
        var tools = MarketBinding.tools(json, json.writeValueAsString(Map.of("marketTools", List.of(pin))));
        assertEquals("market_1", tools.get(0).toolName());
        assertThrows(IllegalArgumentException.class, () -> MarketBinding.tools(json,
                json.writeValueAsString(Map.of("marketTools", List.of(pin, pin)))));
        assertThrows(IllegalArgumentException.class, () -> execution.requireAgent(FIRST.appId(), tools.get(0), false));
        var mapped = Map.<String,Object>of("httpConfig", Map.of("marketBinding", pin,
                "pathParams", Map.of("city", "{{input.city}}")));
        assertDoesNotThrow(() -> execution.requireWorkflow(FLOW.appId(), mapped));
        assertThrows(IllegalArgumentException.class, () -> execution.requireWorkflow("other", mapped));
        assertThrows(IllegalArgumentException.class, () -> execution.requireWorkflow(FLOW.appId(),
                Map.of("httpConfig", Map.of("marketBinding", pin))));
        assertThrows(IllegalArgumentException.class, () -> execution.requireWorkflow(FLOW.appId(),
                Map.of("httpConfig", Map.of("marketBinding", pin, "url", "https://example.org"))));
        verifyNoInteractions(http);
    }

    @Test void impactListSeparatesLivePinsFromCandidatesStaleVersionsAndWithdrawnRights() {
        save(null, null, true, FIRST, SECOND, FLOW);
        var feedback = new RuntimeMarketReferences.Binding("WORKFLOW", "first", "ACTIVE", 77L, "read-map");
        var draft = new RuntimeMarketReferences.Binding("AGENT", "first", "DRAFT", 10L, null);
        var missing = new RuntimeMarketReferences.Binding("AGENT", "unrelated", "ACTIVE", 99L, null);
        RuntimeMarketReferences refs = apps -> List.of(
                new RuntimeMarketReferences.Reference(pin, feedback),
                new RuntimeMarketReferences.Reference(pin, draft),
                new RuntimeMarketReferences.Reference(pin, missing),
                new RuntimeMarketReferences.Reference(new MarketBinding(1, 2, 7, REV), draft));
        org.springframework.test.util.ReflectionTestUtils.setField(connections, "references", List.of(refs));
        when(mapper.selectList(any())).thenReturn(List.of(db.get(1L)));
        assertEquals(List.of(feedback, draft), connections.list().get(0).get("bindings"));
        save(1L, 1L, true, SECOND, FLOW);
        assertEquals(List.of(feedback), connections.list().get(0).get("bindings"));
        assertTrue(connections.options(FIRST).isEmpty());
        assertFalse(connections.options(FLOW).get(0).containsKey("grants"));
    }

    @Test void rejectsRedirectsAndNegativeBusinessReceiptsWithoutTransportLeakage() {
        save(null, null, true, FIRST);
        for (int code : List.of(302, 201, 200)) {
            when(http.execute(any())).thenReturn(new WorkflowHttpClient.HttpExecutionResult(true, "OK", code,
                    Map.of(), null, Map.of("success", code != 200, "msg", "remote internal detail"), "application/json",
                    9, 14, 0, "unused", false));
            var failure = assertThrows(IllegalStateException.class, () -> invokeForApp(FIRST, pin, INPUT, () -> false));
            assertFalse(failure.getMessage().contains("remote internal detail"));
        }
    }

    @Test void concurrentRevocationDuringCatalogLookupPreventsDispatch() {
        save(null, null, true, FIRST, SECOND);
        when(catalog.resolve(7)).thenAnswer(i -> {
            save(1L, 1L, true, SECOND);
            return operation(CONTRACT, REV);
        });
        assertThrows(IllegalArgumentException.class, () -> invokeForApp(FIRST, pin, INPUT, () -> false));
        verifyNoInteractions(http);
    }

    @Test void realAgentAndWorkflowReadersTrackSharedOperationAcrossRevocationSourceRefusalAndDisable() throws Exception {
        save(null, null, true, FIRST, SECOND, FLOW);
        bindActualVersions();
        var first = new Binding("AGENT", FIRST.appId(), "ACTIVE", 10L, null);
        var second = new Binding("AGENT", SECOND.appId(), "DRAFT", 11L, null);
        var draft = new Binding("WORKFLOW", FLOW.appId(), "DRAFT", null, "read-map");
        var active = new Binding("WORKFLOW", FLOW.appId(), "ACTIVE", 77L, "read-map");
        assertEquals(List.of(first, second, draft, active), connections.list().get(0).get("bindings"));
        for (var app : List.of(FIRST, SECOND, FLOW)) invokeForApp(app, pin, INPUT, () -> false);

        save(1L, 1L, true, SECOND, FLOW);
        var remaining = connections.list();
        assertEquals(List.of(second, draft, active), remaining.get(0).get("bindings"));
        assertThrows(IllegalArgumentException.class, () -> invokeForApp(FIRST, pin, INPUT, () -> false));
        invokeForApp(SECOND, pin, INPUT, () -> false);
        execution.invoke(FLOW, pin, INPUT, () -> false);

        when(catalog.resolve(7)).thenThrow(new IllegalStateException("source denied"));
        assertThrows(RuntimeMarketConnections.Conflict.class, () -> execution.invoke(FLOW, pin, INPUT, () -> false));
        assertThrows(RuntimeMarketConnections.Conflict.class, () -> save(1L, 2L, true, FIRST, SECOND, FLOW));
        assertEquals(remaining, connections.list());
        verify(mapper, times(1)).insert(any(RuntimeMarketConnection.class));
        verify(mapper, times(1)).updateById(any(RuntimeMarketConnection.class));

        save(1L, 2L, false, SECOND, FLOW);
        doReturn(operation(CONTRACT, REV)).when(catalog).resolve(7);
        assertEquals(List.of(), connections.list().get(0).get("bindings"));
        for (var app : List.of(FIRST, SECOND, FLOW)) {
            assertThrows(IllegalArgumentException.class, () -> invokeForApp(app, pin, INPUT, () -> false));
        }
        verify(http, times(5)).execute(any());
    }

    private void bindActualVersions() throws Exception {
        for (var type : List.of(RuntimeAgentConfigVersionEntity.class, RuntimeWorkflowDefinitionEntity.class,
                RuntimeWorkflowVersionEntity.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "market-test"), type);
        }
        var agents = mock(RuntimeAgentConfigVersionMapper.class);
        var drafts = mock(RuntimeWorkflowDefinitionMapper.class);
        var versions = mock(RuntimeWorkflowVersionMapper.class);
        var first = new RuntimeAgentConfigVersionEntity();
        first.setId(10L);
        first.setAgentId(FIRST.appId());
        first.setStatus("ACTIVE");
        first.setConfigJson(json.writeValueAsString(Map.of("marketTools", List.of(pin))));
        var second = new RuntimeAgentConfigVersionEntity();
        second.setId(11L);
        second.setAgentId(SECOND.appId());
        second.setStatus("DRAFT");
        second.setConfigJson(first.getConfigJson());
        when(agents.selectList(any())).thenReturn(List.of(first, second));

        var config = Map.of("httpConfig", Map.of("marketBinding", pin, "pathParams", Map.of("city", "{{input.city}}")));
        var spec = json.writeValueAsString(Map.of("nodes", List.of(Map.of(
                "id", "read-map", "type", "HTTP_REQUEST", "config", config))));
        var draft = new RuntimeWorkflowDefinitionEntity();
        draft.setId(FLOW.appId());
        draft.setGraphSpecJson(spec);
        var active = new RuntimeWorkflowVersionEntity();
        active.setId(77L);
        active.setWorkflowId(FLOW.appId());
        active.setStatus("ACTIVE");
        active.setGraphSpecSnapshotJson(spec);
        when(drafts.selectList(any())).thenReturn(List.of(draft));
        when(versions.selectList(any())).thenReturn(List.of(active));
        when(mapper.selectList(any())).thenReturn(List.of(db.get(1L)));
        org.springframework.test.util.ReflectionTestUtils.setField(connections, "references",
                List.of(new RuntimeMarketAgentReferences(agents, json),
                        new RuntimeMarketWorkflowReferences(drafts, versions, json)));
    }

    @Test void connectionBoundaryRejectsUnsignedAndProjectCalls() {
        var controller = new RuntimeMarketConnectionController(connections);
        var request = new MockHttpServletRequest();
        assertThrows(ResponseStatusException.class, () -> controller.list(request));
        request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL, InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL,
                "project", "platform-user:12"));
        assertThrows(ResponseStatusException.class, () -> controller.options(request, FIRST));
        verifyNoInteractions(mapper);
    }
}
