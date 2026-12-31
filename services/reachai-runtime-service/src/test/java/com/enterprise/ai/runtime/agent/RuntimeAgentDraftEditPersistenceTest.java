package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.runtime.decision.DecisionEngines;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigDraftRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftEditCommand;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentDraftVersionCommand;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.enterprise.ai.runtime.internalauth.*;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.runtime.RuntimeAgentDraftGateway;
import com.enterprise.ai.control.runtime.AgentBusinessPublication;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.aiassist.ControlAiCodingAgentDraftGateway;
import com.enterprise.ai.control.aiassist.VerifiedAiCodingProject;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Real H2 transactions exercise the shared Agent lock and persisted draft contents. */
class RuntimeAgentDraftEditPersistenceTest {
    private RuntimeQueryTestDatabase database;
    private RuntimeAgentConfigService configs;
    private RuntimeWorkflowToolCatalogQuery catalog;

    @BeforeEach void setUp() throws Exception {
        database = new RuntimeQueryTestDatabase(List.of("runtime_agent", "runtime_agent_config_version",
                "runtime_agent_workflow_tool", "runtime_agent_skill_binding", "runtime_agent_remote_agent_binding"),
                RuntimeAgentMapper.class, RuntimeAgentConfigVersionMapper.class, RuntimeAgentWorkflowToolMapper.class,
                RuntimeAgentSkillBindingMapper.class, RuntimeAgentRemoteBindingMapper.class);
        var mapper = new ObjectMapper().findAndRegisterModules();
        catalog = mock(RuntimeWorkflowToolCatalogQuery.class);
        var target = new RuntimeAgentConfigService(database.mapper(RuntimeAgentConfigVersionMapper.class),
                database.mapper(RuntimeAgentWorkflowToolMapper.class), database.mapper(RuntimeAgentSkillBindingMapper.class),
                database.mapper(RuntimeAgentRemoteBindingMapper.class), database.mapper(RuntimeAgentMapper.class),
                catalog, mapper);
        target.setDependencyGuard(new RuntimeAgentDependencyGuard(mock(com.enterprise.ai.runtime.client.ResourceUseClient.class)));
        target.setDraftRevision(new RuntimeAgentDraftRevision(mapper, "fixture-revision-key-at-least-32-bytes"));
        var proxy = new ProxyFactory(target); proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(database.jdbc().getDataSource()),
                new AnnotationTransactionAttributeSource()));
        configs = (RuntimeAgentConfigService) proxy.getProxy();
        database.jdbc().update("INSERT INTO runtime_agent (id,key_slug,name,project_id,project_code,enabled) VALUES (?,?,?,?,?,?)",
                "agent-1", "orders-agent", "订单助手", 7L, "orders", true);
    }

    @AfterEach void close() { if (database != null) database.close(); }

    private void plannerOptions(AgentPlannerProfiles profiles) {
        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("profiles", profiles);
        configs.setPlannerProfiles(beans.getBeanProvider(AgentPlannerProfiles.class));
    }

    @Test void engineBindingIsIssuedByRuntimeAndRevalidatedAtPublication() throws Exception {
        var engines = mock(DecisionEngines.class);
        var profile = new DecisionEngines.Option("trusted", "受控决策", "CODEX_CLI", "server-pin", 5, 8192, 1024, 30000);
        when(engines.choices("orders", "orders-agent")).thenReturn(List.of(profile));
        when(engines.require("trusted", "orders", "orders-agent")).thenReturn(profile);
        var target = ((org.springframework.aop.framework.Advised) configs).getTargetSource().getTarget();
        org.springframework.test.util.ReflectionTestUtils.setField(target, "engines", engines);
        var draft = AgentDraftFixture.orders(configs, "agent-1").initialize("查订单", "model-1", """
                {"engineProfile":"trusted","engineBinding":"client-supplied"}
                """);
        var saved = configs.readEditableDraft(read());
        assertEquals("trusted", saved.engineProfiles().get(0).id());
        assertEquals("server-pin", AgentExecutionPolicies.parse(new ObjectMapper(), saved.base().configJson()).binding());
        when(engines.require("trusted", "orders", "orders-agent")).thenReturn(
                new DecisionEngines.Option("trusted", "受控决策", "CODEX_CLI", "different", 5, 8192, 1024, 30000));
        assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.orders(configs, "agent-1").approve(draft.id(), "operator"));
        assertTrue(configs.resolveActive("agent-1").isEmpty());
        when(engines.require("trusted", "orders", "orders-agent")).thenReturn(profile);
        AgentDraftFixture.orders(configs, "agent-1").approve(draft.id(), "operator");
        assertEquals("server-pin", AgentExecutionPolicies.parse(new ObjectMapper(),
                configs.resolveActive("agent-1").orElseThrow().getConfigJson()).binding());
    }

    @Test void onlyGrantedProfilesCanBeSavedAndPublicationChecksAgainAfterRevocation() {
        var choice = new AgentPlannerProfiles.Option("approved", "受控只读", "PLATFORM_MODEL", false,
                5, 10_000L, 1_000L, 30_000);
        var initial = configs.readEditableDraft(read());
        assertTrue(initial.plannerProfiles().isEmpty());
        String selected = "{\"interactivePlanner\":\"approved\"}";
        assertThrows(IllegalArgumentException.class,
                () -> AgentDraftFixture.orders(configs, "agent-1").initialize("查订单", "model-1", selected));
        plannerOptions((project, key) -> "orders".equals(project) && "orders-agent".equals(key)
                ? List.of(choice) : List.of());
        var context = configs.readEditableDraft(read());
        assertEquals(List.of(choice), context.plannerProfiles());
        assertNotEquals(initial.revision(), context.revision());
        assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.orders(configs, "agent-1").initialize("查订单", "model-1", "{\"interactivePlanner\":\"other\"}"));
        var draft = AgentDraftFixture.orders(configs, "agent-1").initialize("查订单", "model-1", selected);
        var saved = configs.readEditableDraft(read());
        assertEquals(selected, saved.base().configJson());
        plannerOptions((project, key) -> List.of());
        assertThrows(RuntimeAgentDraftConflictException.class,
                () -> configs.publishEditableDraft(version(saved.revision(), draft.id()), "operator"));
        assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.orders(configs, "agent-1").approve(draft.id(), "operator"));
        assertTrue(configs.resolveActive("agent-1").isEmpty());
        assertEquals(selected, configs.readEditableDraft(read()).base().configJson());
        plannerOptions((project, key) -> List.of(choice));
        var published = configs.publishEditableDraft(version(configs.readEditableDraft(read()).revision(), draft.id()), "operator");
        assertEquals(selected, published.active().configJson());
    }

    @Test void projectSignedGatewayPersistsUtf8RejectsHumanDriftAndPublishesWithCredentialIdentity() throws Exception {
        String secret = "fixture-project-signing-secret-at-least-32bytes";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1_048_576, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties, new InMemoryInternalAuthNonceStore()), properties);
        var json = new ObjectMapper().findAndRegisterModules();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new RuntimeProjectAgentDraftEditController(configs))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json)).addFilters(filter).build();
        var runtime = mock(RuntimeProxyClient.class);
        when(runtime.projectAgentDraftContext(any(), any())).thenAnswer(call -> forward(mvc, json,
                "/internal/runtime/project-agent-config-drafts/context", call.getArgument(0), call.getArgument(1)));
        when(runtime.projectAgentConfigVersions(any(), any())).thenAnswer(call -> forward(mvc, json,
                "/internal/runtime/project-agent-config-drafts/versions", call.getArgument(0), call.getArgument(1)));
        when(runtime.saveProjectAgentDraft(any(), any())).thenAnswer(call -> forward(mvc, json,
                "/internal/runtime/project-agent-config-drafts/save", call.getArgument(0), call.getArgument(1)));
        when(runtime.publishProjectAgentDraft(any(), any())).thenAnswer(call -> forward(mvc, json,
                "/internal/runtime/project-agent-config-drafts/publish", call.getArgument(0), call.getArgument(1)));
        var gateway = new ControlAiCodingAgentDraftGateway(runtime, new InternalServiceAuthSigner(secret), json,
                new AgentBusinessPublication(mock(EmployeeOperationService.class), null, null, null, json));
        var incoming = new org.springframework.mock.web.MockHttpServletRequest();
        String actor = "ai-coding-" + "c".repeat(64);
        incoming.setAttribute(VerifiedAiCodingProject.REQUEST_ATTRIBUTE, new VerifiedAiCodingProject(7L, actor));
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(incoming));
        try {
            var context = gateway.context(7L, "orders", "agent-1");
            var saved = gateway.save(7L, "orders", "agent-1", (String) context.get("revision"),
                    Map.of("systemPrompt", "项目 AI 草稿", "modelInstanceId", "model-1"));
            var base = (Map<?, ?>) saved.get("base");
            long id = ((Number) base.get("id")).longValue();
            assertEquals("项目 AI 草稿", database.jdbc().queryForObject(
                    "SELECT system_prompt FROM runtime_agent_config_version WHERE id=?", String.class, id));
            AgentDraftFixture.orders(configs, "agent-1").edit(changes("人工继续编辑"));
            assertEquals(409, assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> gateway.save(7L, "orders", "agent-1", (String) saved.get("revision"), Map.of("systemPrompt", "覆盖人工")))
                    .getStatusCode().value());
            assertEquals(409, assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> gateway.publish(7L, "orders", "agent-1", (String) saved.get("revision"), id)).getStatusCode().value());
            var current = gateway.context(7L, "orders", "agent-1");
            assertEquals("人工继续编辑", ((Map<?, ?>) current.get("base")).get("systemPrompt"));
            var published = gateway.publish(7L, "orders", "agent-1", (String) current.get("revision"), id);
            assertEquals("ACTIVE", ((Map<?, ?>) published.get("base")).get("status"));
            String fingerprint = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                    java.util.HexFormat.of().parseHex("c".repeat(64)));
            assertEquals("project-key:" + fingerprint, database.jdbc().queryForObject(
                    "SELECT published_by FROM runtime_agent_config_version WHERE id=?", String.class, id));
            assertEquals(409, assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> gateway.context(7L, "billing", "agent-1")).getStatusCode().value());
            assertEquals(1, ((List<?>) gateway.versions(7L, "orders", "agent-1").get("versions")).size());
            database.jdbc().update("UPDATE runtime_agent SET project_code='billing' WHERE id='agent-1'");
            assertEquals(409, assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> gateway.versions(7L, "orders", "agent-1")).getStatusCode().value());
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test void editorCommitsIdentityAndDraftTogetherAndRejectsStaleActivation() {
        var changed = new RuntimeAgentConfigViews.AgentIdentityEdit("新名称", "描述", java.util.List.of("staff"), 7L, "orders");
        var saved = configs.saveEditableDraft(new AgentDraftEditCommand("agent-1", 7L, "orders",
                configs.readEditableDraft(read()).revision(), editorChanges("提示", "model-A", "STANDARD"), changed));
        assertEquals("新名称", saved.identity().name());
        var clear = new RuntimeAgentConfigViews.AgentIdentityEdit("新名称", "", java.util.List.of(), 7L, "orders");
        configs.saveEditableDraft(new AgentDraftEditCommand("agent-1", 7L, "orders", saved.revision(),
                editorChanges("", "", "STANDARD"), clear));
        var current = configs.readEditableDraft(read());
        assertNull(current.identity().allowedRolesJson());
        assertNull(current.base().modelInstanceId());
        assertEquals("", current.base().systemPrompt());
        var invalid = new RuntimeAgentConfigViews.AgentIdentityEdit("不应写入", "描述", java.util.List.of(), 7L, "orders");
        assertThrows(IllegalArgumentException.class, () -> configs.saveEditableDraft(new AgentDraftEditCommand(
                "agent-1", 7L, "orders", current.revision(), editorChanges("丢弃", "model-A", "STRICT"), invalid)));
        assertEquals(current.revision(), configs.readEditableDraft(read()).revision());
        database.jdbc().update("UPDATE runtime_agent SET enabled=false WHERE id='agent-1'");
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.saveEditableDraft(new AgentDraftEditCommand(
                "agent-1", 7L, "orders", current.revision(), changes("丢弃"), invalid)));
        var disabled = configs.readEditableDraft(read());
        assertFalse(disabled.identity().enabled());
        assertEquals("新名称", disabled.identity().name());
        assertEquals("", disabled.base().systemPrompt());
    }

    private static AgentConfigDraftRequest editorChanges(String prompt, String model, String policy) {
        return new AgentConfigDraftRequest(prompt, model, null, null, null, null, null, null,
                null, policy, null, null, null, null, null, null);
    }

    @Test void historyUsesBoundedBatchQueriesAndReturnsTheRequestedPage() {
        for (int i = 1; i <= 10; i++) {
            var saved = configs.saveEditableDraft(new AgentDraftEditCommand("agent-1", 7L, "orders",
                    configs.readEditableDraft(read()).revision(), editorChanges("v" + i, "model-A", "STANDARD"), null));
            configs.publishEditableDraft(version(saved.revision(), saved.base().id()), "publisher");
            if (i == 1 || i == 10) {
                database.jdbc().execute("SET QUERY_STATISTICS FALSE");
                database.jdbc().execute("SET QUERY_STATISTICS TRUE");
                assertEquals(i, configs.list("agent-1").size());
                Long queries = database.jdbc().queryForObject("select sum(execution_count) from information_schema.query_statistics "
                        + "where lower(sql_statement) like 'select%runtime_agent%'", Long.class);
                assertTrue(queries > 0 && queries <= 5, "Agent SELECT count: " + queries);
            }
        }
        var page = configs.history("agent-1", 2, 4);
        assertEquals(10, page.total());
        assertEquals(4, page.items().size());
        assertEquals(6, page.items().get(0).versionNo());
        assertEquals("publisher", page.items().get(0).publishedBy());
    }

    @Test void detectsHumanChangesAndProjectMovesWithoutOverwritingThem() {
        var empty = configs.readEditableDraft(read());
        assertNull(empty.base());
        var first = configs.saveEditableDraft(save(empty.revision(), "AI 草稿"));
        assertEquals("AI 草稿", first.base().systemPrompt());
        assertNotEquals(empty.revision(), first.revision());
        AgentDraftFixture.orders(configs, "agent-1").edit(changes("人工修改"));
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.saveEditableDraft(save(first.revision(), "覆盖人工")));
        assertEquals("人工修改", configs.readEditableDraft(read()).base().systemPrompt());
        database.jdbc().update("UPDATE runtime_agent SET project_code='billing' WHERE id='agent-1'");
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.saveEditableDraft(save(first.revision(), "跨项目")));
    }

    @Test void concurrentWritersWithTheSameRevisionHaveOnlyOneWinner() throws Exception {
        String revision = configs.readEditableDraft(read()).revision();
        var ready = new CountDownLatch(2); var start = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var results = java.util.stream.IntStream.range(0, 2).mapToObj(i -> workers.submit(() -> {
                ready.countDown(); start.await();
                try { configs.saveEditableDraft(save(revision, "编辑 " + i)); return true; }
                catch (RuntimeAgentDraftConflictException conflict) { return false; }
            })).toList();
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown();
            int winners = 0;
            for (var result : results) if (result.get(15, TimeUnit.SECONDS)) winners++;
            assertEquals(1, winners);
            assertTrue(List.of("编辑 0", "编辑 1").contains(configs.readEditableDraft(read()).base().systemPrompt()));
        } finally { workers.shutdownNow(); }
    }

    @Test void stalePublishAndCopyDoNotOverwriteAConcurrentEdit() {
        var initial = AgentDraftFixture.orders(configs, "agent-1").initialize("线上配置", "model-1", null);
        AgentDraftFixture.orders(configs, "agent-1").approve(initial.id(), "reviewer");
        AgentDraftFixture.orders(configs, "agent-1").edit(changes("待发布的草稿"));
        var reviewed = configs.readEditableDraft(read());
        AgentDraftFixture.orders(configs, "agent-1").edit(changes("其他人更新后的草稿"));
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.publishEditableDraft(
                version(reviewed.revision(), reviewed.base().id()), "reviewer"));
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.copyEditableDraft(
                version(reviewed.revision(), initial.id())));
        assertEquals("其他人更新后的草稿", configs.readEditableDraft(read()).base().systemPrompt());

        var latest = configs.readEditableDraft(read());
        var published = configs.publishEditableDraft(version(latest.revision(), latest.base().id()), "reviewer");
        assertEquals("ACTIVE", published.base().status());
        assertEquals("其他人更新后的草稿", published.base().systemPrompt());
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.copyEditableDraft(
                version(latest.revision(), initial.id())));
        var copied = configs.copyEditableDraft(version(published.revision(), initial.id()));
        assertEquals("DRAFT", copied.base().status());
        assertEquals("线上配置", copied.base().systemPrompt());
    }

    @Test void signedControlGatewayReachesRuntimeAndRejectsAStaleEdit() throws Exception {
        plannerOptions((project, key) -> List.of(new AgentPlannerProfiles.Option("read-v1", "只读", "PLATFORM_MODEL",
                true, 4, 1_000L, 500L, 10_000)));
        String secret = "fixture-internal-signing-secret-32-bytes";
        var properties = new InternalServiceAuthProperties(secret, "", 300, 600, 1000, 1_048_576, new org.springframework.mock.env.MockEnvironment());
        var filter = new InternalServiceAuthFilter(new InternalServiceAuthVerifier(properties, new InMemoryInternalAuthNonceStore()), properties);
        var json = new ObjectMapper().findAndRegisterModules();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new RuntimeAgentDraftEditController(configs))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json)).addFilters(filter).build();
        var runtime = mock(RuntimeProxyClient.class);
        when(runtime.readAgentDraftContext(any(), any())).thenAnswer(invocation -> forward(mvc, json,
                "/internal/runtime/agent-config-drafts/context", invocation.getArgument(0), invocation.getArgument(1)));
        when(runtime.readAgentConfigVersionsForProject(any(), any())).thenAnswer(invocation -> forward(mvc, json,
                "/internal/runtime/agent-config-drafts/versions", invocation.getArgument(0), invocation.getArgument(1)));
        when(runtime.saveAgentDraftIfUnchanged(any(), any())).thenAnswer(invocation -> forward(mvc, json,
                "/internal/runtime/agent-config-drafts/save", invocation.getArgument(0), invocation.getArgument(1)));
        when(runtime.copyAgentDraftIfUnchanged(any(), any())).thenAnswer(invocation -> forward(mvc, json,
                "/internal/runtime/agent-config-drafts/copy", invocation.getArgument(0), invocation.getArgument(1)));
        when(runtime.readAgentDraftPublicationContext(any(), any())).thenAnswer(invocation -> forward(mvc, json,
                "/internal/runtime/agent-config-drafts/publication-context", invocation.getArgument(0), invocation.getArgument(1)));
        when(runtime.publishApprovedAgentDraft(any(), any())).thenAnswer(invocation -> forward(mvc, json,
                "/internal/runtime/agent-config-drafts/publish-approved", invocation.getArgument(0), invocation.getArgument(1)));
        var employees = mock(EmployeeOperationService.class);
        var gateway = new RuntimeAgentDraftGateway(runtime, new InternalServiceAuthSigner(secret), json,
                new AgentBusinessPublication(employees, new AssistantCapabilityService(employees, json, null, null, null),
                        null, null, json));
        var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "operator", "Operator"), "session",
                null, List.of("OPERATOR"), List.of(), List.of());
        var context = gateway.context("agent-1", 7L, "orders", actor);
        assertEquals(200, context.getStatusCode().value());
        var profile = json.valueToTree(context.getBody()).at("/plannerProfiles/0");
        assertEquals("read-v1", profile.path("id").textValue());
        assertEquals(8, profile.size());
        String revision = (String) ((Map<?, ?>) context.getBody()).get("revision");
        String selected = "{\"interactivePlanner\":\"read-v1\"}";
        var saved = gateway.save("agent-1", 7L, "orders", revision, Map.of("systemPrompt", "审核订单",
                "modelInstanceId", "model-1", "configJson", selected), actor);
        assertEquals(200, saved.getStatusCode().value());
        assertEquals(selected, json.valueToTree(saved.getBody()).at("/base/configJson").textValue());
        assertEquals("审核订单", ((Map<?, ?>) ((Map<?, ?>) saved.getBody()).get("base")).get("systemPrompt"));
        var versions = gateway.versions("agent-1", 7L, "orders", actor);
        assertEquals(200, versions.getStatusCode().value());
        assertEquals("orders", ((Map<?, ?>) versions.getBody()).get("projectCode"));
        assertEquals("审核订单", ((Map<?, ?>) ((List<?>) ((Map<?, ?>) versions.getBody()).get("versions")).get(0)).get("systemPrompt"));
        var stale = gateway.save("agent-1", 7L, "orders", revision, Map.of("systemPrompt", "过期编辑"), actor);
        assertEquals(409, stale.getStatusCode().value());
        assertEquals("AGENT_DRAFT_CHANGED", ((Map<?, ?>) stale.getBody()).get("code"));
        assertEquals("审核订单", configs.readEditableDraft(read()).base().systemPrompt());
        var savedBody = (Map<?, ?>) saved.getBody();
        long versionId = ((Number) ((Map<?, ?>) savedBody.get("base")).get("id")).longValue();
        assertEquals(409, assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> gateway.publishApproved("agent-1", 7L, "orders", revision, versionId, Map.of(), actor))
                .getStatusCode().value());
        var preview = gateway.publicationContext("agent-1", 7L, "orders", (String) savedBody.get("revision"), versionId, actor);
        assertEquals(200, preview.getStatusCode().value());
        assertEquals(Map.of(), ((Map<?, ?>) preview.getBody()).get("workflowVersions"));
        var published = gateway.publishApproved("agent-1", 7L, "orders", (String) savedBody.get("revision"), versionId, Map.of(), actor);
        assertEquals(200, published.getStatusCode().value());
        assertEquals("platform-user:42", ((Map<?, ?>) ((Map<?, ?>) published.getBody()).get("base")).get("publishedBy"));
        var copied = gateway.copy("agent-1", 7L, "orders", (String) ((Map<?, ?>) published.getBody()).get("revision"), versionId, actor);
        assertEquals(200, copied.getStatusCode().value());
        assertEquals("DRAFT", ((Map<?, ?>) ((Map<?, ?>) copied.getBody()).get("base")).get("status"));
        var business = gateway.save("agent-1", 7L, "orders", json.valueToTree(copied.getBody()).path("revision").asText(),
                Map.of("toolCatalogMode", "PROJECT_CAPABILITIES"), actor);
        var draft = json.valueToTree(business.getBody());
        long businessVersion = draft.at("/base/id").asLong();
        String reviewed = draft.path("revision").asText();
        assertEquals(409, assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> gateway.publishApproved("agent-1", 7L, "orders", reviewed, businessVersion, Map.of(), actor))
                .getStatusCode().value());
        var access = new EmployeeOperationService.Access(7L, "orders", "订单", true, 0L);
        var query = new McpToolProjection("query", "查询", "{}", McpPublicationItemKind.CAPABILITY,
                "orders:query", null, "READ", "1".repeat(64), "READ", 1);
        var write = new McpToolProjection("close", "关闭", "{}", McpPublicationItemKind.CAPABILITY,
                "orders:close", null, "WRITE", "2".repeat(64), "WRITE", 1);
        when(employees.assistantDirectory("orders")).thenReturn(java.util.Optional.of(
                new EmployeeOperationService.AssistantDirectory(access, 8L, List.of(query, write), false)));
        var review = gateway.publicationContext("agent-1", 7L, "orders", reviewed, businessVersion, actor);
        var summary = json.valueToTree(review.getBody()).path("businessReview");
        assertEquals(1, summary.path("selected").size());
        assertTrue(summary.path("writes").isEmpty());
        String digest = summary.path("digest").asText();
        when(employees.assistantDirectory("orders")).thenReturn(java.util.Optional.of(
                new EmployeeOperationService.AssistantDirectory(access, 9L, List.of(query, write), false)));
        assertEquals(409, assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> gateway.publishReviewed("agent-1", 7L, "orders", reviewed, businessVersion, Map.of(), actor, digest))
                .getStatusCode().value());
        assertEquals(versionId, configs.resolveActive("agent-1").orElseThrow().getId());
        var fresh = gateway.publicationContext("agent-1", 7L, "orders", reviewed, businessVersion, actor);
        var activated = gateway.publishReviewed("agent-1", 7L, "orders", reviewed, businessVersion, Map.of(), actor,
                json.valueToTree(fresh.getBody()).at("/businessReview/digest").asText());
        assertEquals(200, activated.getStatusCode().value());
        var stored = json.readTree(configs.resolveActive("agent-1").orElseThrow().getConfigJson());
        assertEquals("read-v1", stored.path("interactivePlanner").asText());
        var pins = stored.at("/businessDiscovery/scope/pins");
        assertEquals(1, pins.size());
        assertTrue(pins.has("CAPABILITY:orders:query"));
        var forged = stored.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) forged.at("/businessDiscovery/scope/pins"))
                .putArray("CAPABILITY:orders:other").add("b".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.orders(configs, "agent-1").edit(new AgentConfigDraftRequest(
                null, null, null, null, null, null, null, null, null, null, null, forged.toString(), null, null, null, null)));
        assertEquals(stored, json.readTree(configs.readEditableDraft(read()).base().configJson()));
        assertEquals(stored, json.readTree(AgentDraftFixture.orders(configs, "agent-1").copy(businessVersion).configJson()));
        database.jdbc().update("UPDATE runtime_agent SET project_code='billing' WHERE id='agent-1'");
        var moved = gateway.versions("agent-1", 7L, "orders", actor);
        assertEquals(409, moved.getStatusCode().value());
        assertFalse(((Map<?, ?>) moved.getBody()).containsKey("versions"));
    }

    @Test void archivingBlocksAStaleAgentDraftAndCurrentLinksAreReadFromTheRuntimeDatabase() throws Exception {
        var client = mock(com.enterprise.ai.runtime.client.capability.RuntimeModuleClient.class);
        var mapper = new ObjectMapper();
        var refs = new RuntimeModuleReferences(database.mapper(RuntimeAgentConfigVersionMapper.class), client, mapper);
        configs.setModuleReferences(refs);
        var key = "m_" + "a".repeat(32);
        var query = new com.enterprise.ai.common.capability.ProjectModuleCatalog.ReferenceQuery(7L, "orders", key);
        var scope = new AgentCapabilityScope("orders", "CUSTOM", "READ", Map.of("project-module:"+key, "READ"), Set.of(), Set.of());
        var body = new AgentConfigDraftRequest("订单助手", "model-1", null, null, null, null, null, null, null, null,
                "PROJECT_CAPABILITIES", mapper.writeValueAsString(Map.of("businessDiscovery", Map.of("scope", scope))),
                null, null, null, null);
        when(client.activeModuleKeys(7L)).thenReturn(
                new com.enterprise.ai.common.capability.ProjectModuleCatalog.ActiveKeys(7L, List.of()),
                new com.enterprise.ai.common.capability.ProjectModuleCatalog.ActiveKeys(7L, List.of(key)));
        assertThrows(RuntimeAgentDraftConflictException.class, () -> AgentDraftFixture.orders(configs, "agent-1").edit(body));
        assertFalse(refs.inspect(query).inUse());
        AgentDraftFixture.orders(configs, "agent-1").edit(body);
        assertTrue(refs.inspect(query).inUse());
    }

    @Test void theSameWriteSelectionRequiresReviewedConsolePublicationEvenIfTheProjectCommandCarriesPins() throws Exception {
        var mapper = new ObjectMapper();
        String key = "CAPABILITY:orders:close", token = "f".repeat(64);
        var scope = new AgentCapabilityScope("orders", "CUSTOM", "ALL", Map.of(), Set.of(key), Set.of(),
                Map.of(key, token), null);
        String config = mapper.writeValueAsString(Map.of("businessDiscovery", Map.of("scope", scope)));
        var draft = AgentDraftFixture.orders(configs, "agent-1").edit(new AgentConfigDraftRequest("订单助手", "model-1", null, null,
                null, null, null, null, null, null, "PROJECT_CAPABILITIES", config, null, null, null, null));
        var revision = configs.readEditableDraft(read()).revision();
        var pins = scope.withPins(Map.of(key, List.of(token)));
        var command = new AgentDraftVersionCommand("agent-1", 7L, "orders", revision, draft.id(), pins);
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.publishEditableDraft(command, "project-key:demo"));
        assertTrue(configs.resolveActive("agent-1").isEmpty());
        var approved = new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand(
                "agent-1", 7L, "orders", revision, draft.id(), Map.of(), pins);
        var active = configs.publishApprovedDraft(approved, "platform-user:42").active();
        assertEquals(pins, AgentCapabilityScope.parse(mapper.readTree(active.configJson()).at("/businessDiscovery/scope")));
    }

    @Test void candidatePublishesOwnerAndLinkedPinsAtomicallyWithoutReorderingTheWriteGrantInputs() throws Exception {
        var mapper = new ObjectMapper();
        String raw = """
                {"businessDiscovery":{"sourceVersion":2,"pages":true,"actions":true,
                  "systems":[{"projectCode":"wms","projectId":8,
                    "scope":{"projectCode":"wms","mode":"CUSTOM","follow":"READ","include":["HTTP_API:z","CAPABILITY:a"]}}],
                  "writeRequests":[{"projectId":9,"projectCode":"purchase","sourceKind":"CAPABILITY","sourceRef":"create"}]}}
                """;
        var request = new AgentConfigDraftRequest("订单助手","model-1",null,null,null,null,null,null,null,null,
                "PROJECT_CAPABILITIES",raw,null,null,null,null);
        var review = configs.saveEditableDraft(new AgentDraftEditCommand("agent-1",7L,"orders",
                configs.readEditableDraft(read()).revision(), request, null));
        var candidate = review.base();
        var owner = AgentCapabilityScope.selection(mapper.readTree(candidate.configJson()).get("businessDiscovery"),"orders")
                .withPins(Map.of("PAGE:orders",List.of("a".repeat(64))));
        var scope = AgentCapabilityScope.parse(mapper.readTree(raw).at("/businessDiscovery/systems/0/scope"))
                .withPins(Map.of("HTTP_API:z",List.of("b".repeat(64)), "CAPABILITY:a",List.of("c".repeat(64))));
        assertThrows(RuntimeAgentDraftConflictException.class,()->configs.publishApprovedDraft(
                new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand("agent-1",7L,"orders",
                        review.revision(),candidate.id(),Map.of(),owner,List.of()), "operator"));
        assertTrue(configs.resolveActive("agent-1").isEmpty());
        var approved = new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand("agent-1",7L,"orders",
                review.revision(),candidate.id(),Map.of(),owner,
                List.of(new com.enterprise.ai.common.agent.AgentBusinessSystem(8,"wms",scope)));
        org.springframework.test.util.ReflectionTestUtils.setField(configs,"pauseActivation",true);
        try {
            assertThrows(IllegalArgumentException.class, () -> configs.publishApprovedDraft(approved,"operator"));
            assertTrue(configs.resolveActive("agent-1").isEmpty());
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(configs,"pauseActivation",false);
        }
        var active = configs.publishApprovedDraft(approved,"operator").active();
        assertEquals(candidate.id(),active.id());
        var stored = mapper.readTree(active.configJson());
        assertEquals(scope,AgentCapabilityScope.parse(stored.at("/businessDiscovery/systems/0/scope")));
        assertEquals(owner,AgentCapabilityScope.parse(stored.at("/businessDiscovery/scope")));
        for (String path : List.of("/businessDiscovery/scope","/businessDiscovery/systems/0/scope"))
            ((com.fasterxml.jackson.databind.node.ObjectNode)stored.at(path)).remove("pins");
        assertEquals(mapper.readTree(candidate.configJson()),stored);
    }

    private void setEnabled(boolean enabled) {
        var service = new RuntimeAgentService(database.mapper(RuntimeAgentMapper.class), configs);
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                new DataSourceTransactionManager(database.jdbc().getDataSource()));
        tx.executeWithoutResult(ignored -> service.update("agent-1", new RuntimeAgentIdentityRequest(
                null, null, null, null, null, null, null, null, enabled)));
    }

    @Test void disablingAndReenablingDoesNotChangeAnOrdinaryPublication() {
        var draft = AgentDraftFixture.orders(configs, "agent-1").initialize("只读查询","model-1",null);
        AgentDraftFixture.orders(configs, "agent-1").approve(draft.id(),"reviewer");
        var before = configs.readEditableDraft(read()).active();
        setEnabled(false);
        setEnabled(true);
        assertEquals(before,configs.readEditableDraft(read()).active());
    }

    @Test void disableAdvancesBothWriteRevisionsWithoutLosingReadsOrRestoringStaleApproval() {
        String raw = """
                {"businessDiscovery":{"sourceVersion":2,"ownerEnabled":false,
                  "systems":[{"projectId":8,"projectCode":"wms","scope":{"projectCode":"wms","mode":"ALL","follow":"READ"}}],
                  "writeRequests":[{"projectId":9,"projectCode":"purchase","sourceKind":"CAPABILITY","sourceRef":"create"}]}}
                """;
        var request = new AgentConfigDraftRequest("办理采购","model-1",null,null,null,null,null,null,null,null,
                "PROJECT_CAPABILITIES",raw,null,null,null,null);
        var original = configs.saveEditableDraft(new AgentDraftEditCommand("agent-1",7L,"orders",
                configs.readEditableDraft(read()).revision(),request,null));
        database.jdbc().update("UPDATE runtime_agent_config_version SET updated_at=? WHERE id=?",
                java.time.LocalDateTime.of(2025,1,1,0,0),original.base().id());
        var review = configs.readEditableDraft(read());
        var scope = new AgentCapabilityScope("wms","ALL","READ",Map.of(),Set.of(),Set.of())
                .withPins(Map.of("CAPABILITY:stock", List.of("b".repeat(64))));
        var systems = List.of(new com.enterprise.ai.common.agent.AgentBusinessSystem(8,"wms",scope));
        var approved = new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand("agent-1",7L,"orders",
                review.revision(),review.base().id(),Map.of(),null,systems);
        var active = configs.publishApprovedDraft(approved,"operator").active();
        assertEquals(review.base().updatedAt(), active.updatedAt());
        assertTrue(active.publishedAt().isAfter(active.updatedAt()));
        var draft = AgentDraftFixture.orders(configs, "agent-1").copy(active.id());
        var pending = configs.readEditableDraft(read());
        assertNotEquals(active.id(),draft.id());
        setEnabled(false);
        var disabled = configs.readEditableDraft(read());
        assertTrue(disabled.active().updatedAt().isAfter(active.updatedAt()));
        assertTrue(disabled.base().updatedAt().isAfter(pending.base().updatedAt()));
        setEnabled(true);
        var resumed = configs.readEditableDraft(read());
        assertEquals(active.id(),resumed.active().id());
        assertEquals(active.configJson(),resumed.active().configJson());
        assertEquals(active.publishedAt(),resumed.active().publishedAt());
        assertEquals(disabled.active().updatedAt(),resumed.active().updatedAt());
        assertEquals(disabled.base().updatedAt(),resumed.base().updatedAt());
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.publishApprovedDraft(
                new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand("agent-1",7L,"orders",
                        pending.revision(),draft.id(),Map.of(),null,systems),"operator"));
        setEnabled(false);
        setEnabled(true);
        var again = configs.readEditableDraft(read());
        assertTrue(again.active().updatedAt().isAfter(resumed.active().updatedAt()));
        assertTrue(again.base().updatedAt().isAfter(resumed.base().updatedAt()));
    }

    @Test void rollingBackAWriteDeclarationOnTheSameDraftCannotRestoreItsOriginalApproval() {
        var request = new AgentConfigDraftRequest("办理采购","model-1",null,null,null,null,null,null,null,null,
                "PROJECT_CAPABILITIES","""
                {"businessDiscovery":{"sourceVersion":2,"ownerEnabled":false,
                "writeRequests":[{"projectId":9,"projectCode":"purchase","sourceKind":"CAPABILITY","sourceRef":"create"}]}}
                """,null,null,null,null);
        var before = configs.saveEditableDraft(new AgentDraftEditCommand("agent-1",7L,"orders",
                configs.readEditableDraft(read()).revision(),request,null));
        var withoutWrites = new AgentConfigDraftRequest("办理采购","model-1",null,null,null,null,null,null,null,null,
                "ALLOW_LIST","{}",null,null,null,null);
        var removed = configs.saveEditableDraft(new AgentDraftEditCommand("agent-1",7L,"orders",
                before.revision(),withoutWrites,null));
        var restored = configs.saveEditableDraft(new AgentDraftEditCommand("agent-1",7L,"orders",
                removed.revision(),request,null));
        assertEquals(before.base().id(),restored.base().id());
        assertEquals(before.base().configJson(),restored.base().configJson());
        assertTrue(restored.base().updatedAt().isAfter(before.base().updatedAt()));
        assertNotEquals(before.revision(),restored.revision());
    }

    @Test void reviewedWriteOnlyCandidatePublishesWithoutGrantingAnyReadOrPage() throws Exception {
        String raw = """
                {"businessDiscovery":{"sourceVersion":2,"ownerEnabled":false,
                  "writeRequests":[{"projectId":9,"projectCode":"purchase","sourceKind":"HTTP_API","sourceRef":"create"}]}}
                """;
        var request = new AgentConfigDraftRequest("办理采购","model-1",null,null,null,null,null,null,null,null,
                "PROJECT_CAPABILITIES",raw,null,null,null,null);
        var review = configs.saveEditableDraft(new AgentDraftEditCommand("agent-1",7L,"orders",
                configs.readEditableDraft(read()).revision(),request,null));
        assertThrows(IllegalArgumentException.class,()->configs.publishEditableDraft(
                version(review.revision(),review.base().id()),"project-key:demo"));
        assertTrue(configs.resolveActive("agent-1").isEmpty());
        var approved = new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand("agent-1",7L,"orders",
                review.revision(),review.base().id(),Map.of(),null,List.of());
        var active = configs.publishApprovedDraft(approved,"operator").active();
        var settings = new ObjectMapper().readTree(active.configJson()).path("businessDiscovery");
        assertFalse(settings.has("scope"));
        assertFalse(settings.has("systems"));
        assertEquals("purchase",settings.at("/writeRequests/0/projectCode").asText());
    }

    @Test void approvedPublicationPinsExactlyTheReviewedWorkflowVersionsAndRejectsDrift() {
        var draft = AgentDraftFixture.orders(configs, "agent-1").initialize("待上线配置", "model-1", null);
        database.jdbc().update("INSERT INTO runtime_agent_workflow_tool (agent_id,agent_config_version_id,workflow_id,workflow_version_id,tool_name) VALUES (?,?,?,?,?)",
                "agent-1", draft.id(), "wf-1", 91L, "lookup_order");
        var activeVersion = new java.util.concurrent.atomic.AtomicLong(100L);
        when(catalog.current(org.mockito.ArgumentMatchers.anyList())).thenAnswer(call -> Map.of("wf-1", workflowEntry(activeVersion.get())));
        when(catalog.pinned(org.mockito.ArgumentMatchers.anyList())).thenAnswer(call -> Map.of(
                new RuntimeWorkflowToolCatalogQuery.Reference("wf-1", 91L), workflowEntry(91L),
                new RuntimeWorkflowToolCatalogQuery.Reference("wf-1", 100L), workflowEntry(100L),
                new RuntimeWorkflowToolCatalogQuery.Reference("wf-1", 101L), workflowEntry(101L)));
        var current = configs.readEditableDraft(read());
        var preview = configs.previewDraftPublication(version(current.revision(), draft.id()));
        assertEquals(Map.of("wf-1", 100L), preview.workflowVersions());
        var approved = new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand("agent-1", 7L, "orders",
                preview.revision(), draft.id(), preview.workflowVersions());
        activeVersion.set(101L);
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.publishApprovedDraft(approved, "platform-user:42"));
        assertEquals("DRAFT", database.jdbc().queryForObject("SELECT status FROM runtime_agent_config_version WHERE id=?", String.class, draft.id()));
        assertEquals(91L, database.jdbc().queryForObject("SELECT workflow_version_id FROM runtime_agent_workflow_tool WHERE agent_config_version_id=?", Long.class, draft.id()));
        activeVersion.set(100L);
        var published = configs.publishApprovedDraft(approved, "platform-user:42");
        assertEquals("ACTIVE", published.base().status());
        assertEquals(100L, published.base().tools().get(0).workflowVersionId());
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.publishApprovedDraft(approved, "platform-user:42"));
    }

    @Test void anUnchangedDraftCannotPublishOverAnUnreviewedActiveConfiguration() {
        var draft = AgentDraftFixture.orders(configs, "agent-1").initialize("待上线配置", "model-1", null);
        var context = configs.readEditableDraft(read());
        database.jdbc().update("UPDATE runtime_agent SET active_config_version_id=99 WHERE id='agent-1'");
        assertNotEquals(context.revision(), configs.readEditableDraft(read()).revision());
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.publishApprovedDraft(
                new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand("agent-1", 7L, "orders", context.revision(), draft.id(), Map.of()),
                "platform-user:42"));
        database.jdbc().update("UPDATE runtime_agent SET active_config_version_id=NULL, visibility='PUBLIC', allowed_roles_json='[\"operator\"]' WHERE id='agent-1'");
        assertNotEquals(context.revision(), configs.readEditableDraft(read()).revision());
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.publishApprovedDraft(
                new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand("agent-1", 7L, "orders", context.revision(), draft.id(), Map.of()),
                "platform-user:42"));
        var audience = configs.readEditableDraft(read());
        database.jdbc().update("UPDATE runtime_agent SET allowed_roles_json='[\"manager\"]' WHERE id='agent-1'");
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.publishApprovedDraft(
                new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand("agent-1", 7L, "orders", audience.revision(), draft.id(), Map.of()),
                "platform-user:42"));
    }

    @Test void sdkWriteCandidatesFreezeLocalWorkflowRowsBeforeTargetReview() {
        var service = new RuntimeSdkAgentRegistrationService(database.mapper(RuntimeAgentMapper.class), configs, new ObjectMapper());
        var entry = new RuntimeWorkflowToolCatalogQuery.Entry(workflowEntry(42L).workflow(),
                new RuntimeWorkflowToolCatalogQuery.Version(42L, "v42", true, "{}", "{}", null, null, false, true, null));
        when(catalog.resolveSdkWorkflow(7L, "orders", "refund-quote")).thenReturn("wf-1");
        when(catalog.current(List.of("wf-1"))).thenReturn(Map.of("wf-1", entry));
        when(catalog.pinned(List.of(new RuntimeWorkflowToolCatalogQuery.Reference("wf-1",42L))))
                .thenReturn(Map.of(new RuntimeWorkflowToolCatalogQuery.Reference("wf-1",42L),entry));
        var definition = new RuntimeSdkAgentRegistrationService.Definition("buyer",1L,"申请","",
                "录入采购申请","model-1","service",null,List.of("refund-quote"),List.of(),List.of(),null,
                Map.of("sourceVersion",2,"ownerEnabled",false,"writeRequests",List.of(
                        Map.of("projectId",9,"projectCode","purchase","sourceKind","CAPABILITY","sourceRef","create"))),List.of());
        var agent = service.sync("orders",new RuntimeSdkAgentRegistrationService.Batch(7L,List.of(definition))).get(0).agentId();
        var review = configs.readEditableDraft(new AgentDraftEditCommand(agent,7L,"orders",null,null,null));
        var candidate = review.base();
        assertEquals(42L,candidate.tools().get(0).workflowVersionId());
        var approval = new RuntimeAgentConfigViews.AgentDraftApprovedPublishCommand(agent,7L,"orders",
                review.revision(),candidate.id(),Map.of("wf-1",42L),null,List.of());
        when(catalog.current(List.of("wf-1"))).thenReturn(Map.of("wf-1", workflowEntry(43L)));
        assertThrows(RuntimeAgentDraftConflictException.class, () -> configs.publishApprovedDraft(approval,"reviewer"));
        when(catalog.current(List.of("wf-1"))).thenReturn(Map.of("wf-1", entry));
        var active = configs.publishApprovedDraft(approval,"reviewer").active();
        assertEquals(candidate.id(),active.id());
        assertEquals(candidate.tools(),active.tools());
    }

    @Test void codeAgentRegistrationIsProjectOwnedIdempotentAndPinsWorkflowOnlyAtRelease() throws Exception {
        var json = new ObjectMapper().findAndRegisterModules();
        var service = new RuntimeSdkAgentRegistrationService(database.mapper(RuntimeAgentMapper.class), configs, json);
        var proxy = new ProxyFactory(service);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(database.jdbc().getDataSource()),
                new AnnotationTransactionAttributeSource()));
        var registry = (RuntimeSdkAgentRegistrationService) proxy.getProxy();
        var first = sdkAgent(1, "检查订单");
        var created = registry.sync("orders", new RuntimeSdkAgentRegistrationService.Batch(7L, List.of(first))).get(0);
        assertEquals("CREATED", created.status());
        var again = registry.sync("orders", new RuntimeSdkAgentRegistrationService.Batch(7L, List.of(first))).get(0);
        assertEquals("UNCHANGED", again.status());
        assertEquals(created.agentId(), again.agentId());
        var otherProject = registry.sync("other", new RuntimeSdkAgentRegistrationService.Batch(8L, List.of(first))).get(0);
        assertNotEquals(created.agentId(), otherProject.agentId());
        assertThrows(RuntimeAgentConfigConflictException.class, () -> registry.sync("orders",
                new RuntimeSdkAgentRegistrationService.Batch(7L, List.of(sdkAgent(1, "changed")))));
        assertThrows(RuntimeAgentConfigConflictException.class, () -> AgentDraftFixture.orders(configs, created.agentId()).edit(changes("replace source")));
        var update = registry.sync("orders", new RuntimeSdkAgentRegistrationService.Batch(7L, List.of(sdkAgent(2, "处理退款")))).get(0);
        assertEquals("UPDATED", update.status());
        assertEquals("STALE", registry.sync("orders", new RuntimeSdkAgentRegistrationService.Batch(7L, List.of(first))).get(0).status());
        var draft = configs.list(created.agentId()).get(0);
        assertEquals("DRAFT", draft.status());
        assertEquals("处理退款", draft.systemPrompt());
        assertTrue(draft.configJson().contains("refund-quote"));
        assertTrue(draft.configJson().contains("ANALYZE_READONLY"));
        assertEquals("CODEX", json.readTree(draft.configJson()).at("/managedExecutor/executorProvider").textValue());
        when(catalog.resolveSdkWorkflow(7L, "orders", "refund-quote")).thenReturn("wf-1");
        assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.orders(configs, created.agentId()).approve(draft.id(), "reviewer"));
        assertTrue(configs.resolveActive(created.agentId()).isEmpty());
        when(catalog.current(List.of("wf-1"))).thenReturn(Map.of("wf-1", workflowEntry(42L)));
        var reference = new RuntimeWorkflowToolCatalogQuery.Reference("wf-1", 42L);
        when(catalog.pinned(List.of(reference))).thenReturn(Map.of(reference, workflowEntry(42L)));
        var published = AgentDraftFixture.orders(configs, created.agentId()).approve(draft.id(), "reviewer");
        assertEquals("ACTIVE", published.status());
        assertEquals(42L, published.tools().get(0).workflowVersionId());
        assertThrows(RuntimeAgentConfigConflictException.class, () -> AgentDraftFixture.orders(configs, created.agentId()).copy(draft.id()));
    }

    @Test void simultaneousFirstRegistrationCreatesOneAgentAndOneDraft() throws Exception {
        var service = new RuntimeSdkAgentRegistrationService(database.mapper(RuntimeAgentMapper.class), configs, new ObjectMapper());
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                new DataSourceTransactionManager(database.jdbc().getDataSource()));
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        var batch = new RuntimeSdkAgentRegistrationService.Batch(7L, List.of(sdkAgent(1, "查询订单")));
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<RuntimeSdkAgentRegistrationService.Receipt> submit = () -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return tx.execute(status -> service.sync("orders", batch).get(0));
            };
            var first = executor.submit(submit);
            var second = executor.submit(submit);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            var left = first.get(10, TimeUnit.SECONDS);
            var right = second.get(10, TimeUnit.SECONDS);
            assertEquals(left.agentId(), right.agentId());
            assertEquals(java.util.Set.of("CREATED", "UNCHANGED"), java.util.Set.of(left.status(), right.status()));
            assertEquals(1, configs.list(left.agentId()).size());
        } finally {
            executor.shutdownNow();
        }
    }

    private static RuntimeSdkAgentRegistrationService.Definition sdkAgent(long revision, String prompt) {
        return new RuntimeSdkAgentRegistrationService.Definition("orders-help", revision, "订单助手", "", prompt,
                "model-1", "customer-service", "order-analysis", List.of("refund-quote"), List.of(), List.of(), null, null, List.of());
    }

    private static RuntimeWorkflowToolCatalogQuery.Entry workflowEntry(long version) {
        return new RuntimeWorkflowToolCatalogQuery.Entry(new RuntimeWorkflowToolCatalogQuery.Workflow("wf-1", "orders", "订单查询", "", true, 7L, "orders", "SDK"),
                new RuntimeWorkflowToolCatalogQuery.Version(version, "v" + version, true, "{}", "{}", null, null, false, true, null));
    }

    private static ResponseEntity<Object> forward(MockMvc mvc, ObjectMapper json, String path,
                                                   Map<String, String> headers, byte[] body) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(body);
        headers.forEach(request::header);
        var response = mvc.perform(request).andReturn().getResponse();
        byte[] content = response.getContentAsByteArray();
        Object parsed = content.length == 0 ? null : json.readValue(content, Object.class);
        return ResponseEntity.status(response.getStatus()).body(parsed);
    }

    private static AgentDraftEditCommand read() { return new AgentDraftEditCommand("agent-1", 7L, "orders", null, null, null); }
    private static AgentDraftEditCommand save(String revision, String prompt) {
        return new AgentDraftEditCommand("agent-1", 7L, "orders", revision, changes(prompt), null);
    }
    private static AgentDraftVersionCommand version(String revision, Long configVersionId) {
        return new AgentDraftVersionCommand("agent-1", 7L, "orders", revision, configVersionId);
    }
    private static AgentConfigDraftRequest changes(String prompt) {
        return new AgentConfigDraftRequest(prompt, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null);
    }
}
