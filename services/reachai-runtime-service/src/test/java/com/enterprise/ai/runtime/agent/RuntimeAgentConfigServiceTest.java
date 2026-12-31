package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.agent.RuntimeAgentEntity;
import com.enterprise.ai.runtime.agent.RuntimeAgentMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogReader;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeAgentConfigServiceTest {

    @Test
    void a2aRiskMustBeExplicitAndCannotUseWorkflowOrMethodVocabulary() {
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentConfigValidator.requireA2aRisk(null));
        for (String risk : List.of("", "READ_ONLY", "PAGE_ACTION", "other")) {
            assertThrows(IllegalArgumentException.class, () -> RuntimeAgentConfigValidator.requireA2aRisk(risk));
        }
        for (String risk : List.of("READ", "WRITE", "IRREVERSIBLE")) {
            assertEquals(risk, RuntimeAgentConfigValidator.requireA2aRisk(risk));
        }
    }

    @Test
    void workflowToolRiskRequiresSupervisorVocabularyAndRespectsOwnerFloors() {
        for (String risk : List.of("READ", "PAGE_ACTION", "WRITE", "IRREVERSIBLE")) {
            assertEquals(risk, RuntimeAgentConfigValidator.workflowToolRisk(risk, null, null, null));
        }
        for (String risk : List.of("", "read", "READ_ONLY", "UNKNOWN")) {
            assertThrows(IllegalArgumentException.class,
                    () -> RuntimeAgentConfigValidator.workflowToolRisk(risk, null, null, null));
        }
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentConfigValidator.requireWorkflowToolRisk(null));
        assertEquals("READ", RuntimeAgentConfigValidator.workflowToolRisk(null, null, "READ", null));
        assertEquals("WRITE", RuntimeAgentConfigValidator.workflowToolRisk(null, "WRITE", null, null));
        assertEquals("IRREVERSIBLE", RuntimeAgentConfigValidator.workflowToolRisk(null, "WRITE", "IRREVERSIBLE", null));
        assertThrows(IllegalArgumentException.class,
                () -> RuntimeAgentConfigValidator.workflowToolRisk("PAGE_ACTION", "WRITE", null, false));
        assertThrows(IllegalArgumentException.class,
                () -> RuntimeAgentConfigValidator.workflowToolRisk(null, null, "IRREVERSIBLE", true));
    }


    @Test void projectPublicationCannotActivateUnreviewedWriteOnlyDeclarations() {
        var configs = mock(RuntimeAgentConfigVersionMapper.class);
        var agents = mock(RuntimeAgentMapper.class);
        var service = new RuntimeAgentConfigService(configs, mock(RuntimeAgentWorkflowToolMapper.class),
                mock(RuntimeAgentSkillBindingMapper.class), mock(RuntimeAgentRemoteBindingMapper.class),
                agents, mock(RuntimeWorkflowToolCatalogQuery.class), new ObjectMapper());
        var agent = new RuntimeAgentEntity();
        agent.setId("sales");
        agent.setProjectId(1L);
        agent.setProjectCode("ERP");
        agent.setActiveConfigVersionId(1L);
        when(agents.selectById("sales")).thenReturn(agent);
        var candidate = new RuntimeAgentConfigVersionEntity();
        candidate.setId(2L);
        candidate.setAgentId("sales");
        candidate.setStatus("DRAFT");
        candidate.setSystemPrompt("办理采购申请");
        candidate.setModelInstanceId("model");
        candidate.setToolCatalogMode("PROJECT_CAPABILITIES");
        candidate.setConfigJson("""
                {"businessDiscovery":{"sourceVersion":2,"ownerEnabled":false,
                "writeRequests":[{"projectId":2,"projectCode":"purchase","sourceKind":"CAPABILITY","sourceRef":"create"}]}}
                """);
        when(configs.selectById(2L)).thenReturn(candidate);
        when(configs.selectOne(org.mockito.ArgumentMatchers.any())).thenReturn(candidate);
        assertEquals("关联项目写入必须核对候选版本并经目标项目授权后发布",
                assertThrows(IllegalArgumentException.class,()->AgentDraftFixture.unit(service, agent).projectPublish(2L,"operator")).getMessage());
        assertEquals(1L,agent.getActiveConfigVersionId());
        assertEquals("DRAFT",candidate.getStatus());
    }

    @Test
    void unresolvedPromptBlocksPublicationBeforeSwitchingActiveVersion() {
        var configs = mock(RuntimeAgentConfigVersionMapper.class);
        var agents = mock(RuntimeAgentMapper.class);
        var prompts = mock(RuntimeControlCatalogClient.class);
        var service = new RuntimeAgentConfigService(configs, mock(RuntimeAgentWorkflowToolMapper.class),
                mock(RuntimeAgentSkillBindingMapper.class), mock(RuntimeAgentRemoteBindingMapper.class),
                agents, mock(RuntimeWorkflowToolCatalogQuery.class), new ObjectMapper());
        service.setPromptCatalog(prompts);
        var agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        agent.setProjectId(7L);
        agent.setActiveConfigVersionId(5L);
        when(agents.selectById("agent-1")).thenReturn(agent);
        var draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(6L);
        draft.setAgentId("agent-1");
        draft.setStatus("DRAFT");
        draft.setSystemPrompt("{{prompt:rules@production}}");
        draft.setModelInstanceId("model-1");
        draft.setToolCatalogMode("ALLOW_LIST");
        when(configs.selectById(6L)).thenReturn(draft);
        when(configs.selectOne(org.mockito.ArgumentMatchers.any())).thenReturn(draft);
        assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.unit(service, agent).projectPublish(6L, "tester"));
        verify(prompts).resolvePrompts(new RuntimeControlCatalogClient.PromptRequest(7L,
                List.of(new RuntimeControlCatalogClient.PromptReference("rules", null))));
        assertEquals(5L, agent.getActiveConfigVersionId());
        assertEquals("DRAFT", draft.getStatus());
    }
    @Test
    void activeConfigurationSnapshotDoesNotExposeTheOwnersMutableRow() {
        var configs = mock(RuntimeAgentConfigVersionMapper.class);
        var agents = mock(RuntimeAgentMapper.class);
        var service = new RuntimeAgentConfigService(configs, mock(RuntimeAgentWorkflowToolMapper.class),
                mock(RuntimeAgentSkillBindingMapper.class), mock(RuntimeAgentRemoteBindingMapper.class),
                agents, mock(RuntimeWorkflowToolCatalogQuery.class), new ObjectMapper());
        var agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        agent.setActiveConfigVersionId(7L);
        when(agents.selectById("agent-1")).thenReturn(agent);
        var config = new RuntimeAgentConfigVersionEntity();
        config.setId(7L);
        config.setAgentId("agent-1");
        config.setStatus("ACTIVE");
        config.setModelInstanceId("model-1");
        config.setToolCatalogMode("PROJECT_CAPABILITIES");
        when(configs.selectById(7L)).thenReturn(config);

        var snapshot = service.resolveActiveSnapshot("agent-1").orElseThrow();
        config.setModelInstanceId("mutated");

        assertEquals("model-1", snapshot.getModelInstanceId());
        assertEquals("PROJECT_CAPABILITIES", snapshot.getToolCatalogMode());
        assertEquals(7L, snapshot.getId());
    }

    @org.junit.jupiter.api.BeforeAll
    static void initializeAgentSqlMetadata() {
        var configuration = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        for (var type : List.of(RuntimeAgentEntity.class, RuntimeAgentConfigVersionEntity.class)) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, "agent-config-test"), type);
        }
    }

    @Test
    void copiesArchivedSnapshotIntoANewDraftWithoutMutatingPublishedVersion() {
        RuntimeAgentConfigVersionMapper configMapper = mock(RuntimeAgentConfigVersionMapper.class);
        RuntimeAgentWorkflowToolMapper toolMapper = mock(RuntimeAgentWorkflowToolMapper.class);
        RuntimeAgentSkillBindingMapper skillBindingMapper = mock(RuntimeAgentSkillBindingMapper.class);
        RuntimeAgentMapper agentMapper = mock(RuntimeAgentMapper.class);
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimeAgentConfigService service = new RuntimeAgentConfigService(
                configMapper, toolMapper, skillBindingMapper, mock(RuntimeAgentRemoteBindingMapper.class),
                agentMapper, catalog(workflowMapper, versionMapper), new ObjectMapper());

        RuntimeAgentEntity agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        when(agentMapper.selectById("agent-1")).thenReturn(agent);
        RuntimeAgentConfigVersionEntity archived = new RuntimeAgentConfigVersionEntity();
        archived.setId(3L);
        archived.setAgentId("agent-1");
        archived.setVersionNo(3);
        archived.setStatus("ARCHIVED");
        archived.setSystemPrompt("snapshot prompt");
        archived.setModelInstanceId("model-1");

        AtomicReference<RuntimeAgentConfigVersionEntity> inserted = new AtomicReference<>();
        when(configMapper.selectById(any())).thenAnswer(invocation -> {
            Long id = invocation.getArgument(0);
            if (Long.valueOf(3L).equals(id)) return archived;
            RuntimeAgentConfigVersionEntity draft = inserted.get();
            return draft != null && id.equals(draft.getId()) ? draft : null;
        });
        when(configMapper.selectOne(any())).thenAnswer(invocation -> {
            var query = invocation.<com.baomidou.mybatisplus.core.conditions.Wrapper<?>>getArgument(0);
            return query.getSqlSegment().contains("status") ? inserted.get() : archived;
        });
        when(toolMapper.selectList(any())).thenReturn(List.of());
        when(configMapper.insert(any())).thenAnswer(invocation -> {
            RuntimeAgentConfigVersionEntity draft = invocation.getArgument(0);
            draft.setId(4L);
            inserted.set(draft);
            return 1;
        });

        RuntimeAgentConfigViews.AgentConfigVersionView result = AgentDraftFixture.unit(service, agent).copy(3L);

        assertEquals(4L, result.id());
        assertEquals(4, result.versionNo());
        assertEquals("DRAFT", result.status());
        assertEquals("snapshot prompt", result.systemPrompt());
        assertEquals("ARCHIVED", archived.getStatus());
    }

    @Test
    void addsPublishedPageWorkflowToSupervisorDraftInsteadOfRelyingOnBinding() {
        RuntimeAgentConfigVersionMapper configMapper = mock(RuntimeAgentConfigVersionMapper.class);
        RuntimeAgentWorkflowToolMapper toolMapper = mock(RuntimeAgentWorkflowToolMapper.class);
        RuntimeAgentSkillBindingMapper skillBindingMapper = mock(RuntimeAgentSkillBindingMapper.class);
        RuntimeAgentMapper agentMapper = mock(RuntimeAgentMapper.class);
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimeAgentConfigService service = new RuntimeAgentConfigService(
                configMapper, toolMapper, skillBindingMapper, mock(RuntimeAgentRemoteBindingMapper.class),
                agentMapper, catalog(workflowMapper, versionMapper), new ObjectMapper());

        RuntimeAgentEntity agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        when(agentMapper.selectById("agent-1")).thenReturn(agent);

        RuntimeAgentConfigVersionEntity draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(12L);
        draft.setAgentId("agent-1");
        draft.setVersionNo(2);
        draft.setStatus("DRAFT");
        when(configMapper.selectOne(any())).thenReturn(draft);
        when(configMapper.selectById(12L)).thenReturn(draft);
        when(toolMapper.selectList(any())).thenReturn(List.of());

        RuntimeWorkflowDefinitionEntity workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId("wf-1");
        workflow.setKeySlug("team-page-assistant");
        workflow.setDescription("Operate the team page");
        workflow.setStatus("ACTIVE");
        when(workflowMapper.selectBatchIds(List.of("wf-1"))).thenReturn(List.of(workflow));
        RuntimeWorkflowVersionEntity version = new RuntimeWorkflowVersionEntity();
        version.setId(21L);
        version.setWorkflowId("wf-1");
        version.setVersion("v1.0.0");
        version.setStatus("ACTIVE");
        version.setGraphSpecSnapshotJson("{\"nodes\":[]}");
        when(versionMapper.listActiveByWorkflowIds(List.of("wf-1"))).thenReturn(List.of(version));

        RuntimeAgentConfigViews.AgentConfigVersionView result =
                AgentDraftFixture.unit(service, agent).editTools(List.of(new RuntimeAgentConfigViews.WorkflowToolRequest(
                        "wf-1", "team_page_assistant", null, null, null, "PAGE_ACTION", null, false, true, 0)));

        assertEquals(12L, result.id());
        ArgumentCaptor<RuntimeAgentWorkflowToolEntity> saved =
                ArgumentCaptor.forClass(RuntimeAgentWorkflowToolEntity.class);
        verify(toolMapper).insert(saved.capture());
        assertEquals("wf-1", saved.getValue().getWorkflowId());
        assertEquals("team_page_assistant", saved.getValue().getToolName());
        assertEquals("PAGE_ACTION", saved.getValue().getRiskLevel());
        assertEquals(false, saved.getValue().getReadOnly());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIVE", "DRAFT", "DISABLED", "ARCHIVED"})
    void publishPinsOnlyAnActiveWorkflowToItsCurrentPublishedVersion(String workflowStatus) {
        RuntimeAgentConfigVersionMapper configMapper = mock(RuntimeAgentConfigVersionMapper.class);
        RuntimeAgentWorkflowToolMapper toolMapper = mock(RuntimeAgentWorkflowToolMapper.class);
        RuntimeAgentSkillBindingMapper skillBindingMapper = mock(RuntimeAgentSkillBindingMapper.class);
        RuntimeAgentMapper agentMapper = mock(RuntimeAgentMapper.class);
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimeAgentConfigService service = new RuntimeAgentConfigService(
                configMapper, toolMapper, skillBindingMapper, mock(RuntimeAgentRemoteBindingMapper.class),
                agentMapper, catalog(workflowMapper, versionMapper), new ObjectMapper());

        RuntimeAgentEntity agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        agent.setActiveConfigVersionId(5L);
        when(agentMapper.selectById("agent-1")).thenReturn(agent);

        RuntimeAgentConfigVersionEntity draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(6L);
        draft.setAgentId("agent-1");
        draft.setVersionNo(2);
        draft.setStatus("DRAFT");
        draft.setSystemPrompt("You are the orders supervisor");
        draft.setModelInstanceId("model-1");
        draft.setToolCatalogMode("ALLOW_LIST");
        RuntimeAgentConfigVersionEntity previousActive = new RuntimeAgentConfigVersionEntity();
        previousActive.setId(5L);
        previousActive.setAgentId("agent-1");
        previousActive.setVersionNo(1);
        previousActive.setStatus("ACTIVE");
        when(configMapper.selectById(6L)).thenReturn(draft);
        when(configMapper.selectOne(org.mockito.ArgumentMatchers.any())).thenReturn(draft);
        when(configMapper.selectList(any())).thenReturn(List.of(previousActive));

        RuntimeAgentWorkflowToolEntity tool = new RuntimeAgentWorkflowToolEntity();
        tool.setId(11L);
        tool.setAgentId("agent-1");
        tool.setAgentConfigVersionId(6L);
        tool.setWorkflowId("wf-orders");
        tool.setWorkflowVersionId(21L);
        tool.setToolName("query_orders");
        tool.setRiskLevel("READ");
        tool.setReadOnly(true);
        tool.setEnabled(true);
        when(toolMapper.selectList(any())).thenReturn(List.of(tool));

        RuntimeWorkflowVersionEntity activeWorkflowVersion = new RuntimeWorkflowVersionEntity();
        activeWorkflowVersion.setId(42L);
        activeWorkflowVersion.setWorkflowId("wf-orders");
        activeWorkflowVersion.setVersion("v2.0.0");
        activeWorkflowVersion.setStatus("ACTIVE");
        activeWorkflowVersion.setGraphSpecSnapshotJson("{\"entryNodeId\":\"start\",\"nodes\":[]}");
        when(versionMapper.listActiveByWorkflowIds(List.of("wf-orders"))).thenReturn(List.of(activeWorkflowVersion));
        when(versionMapper.selectBatchIds(any())).thenReturn(List.of(activeWorkflowVersion));
        RuntimeWorkflowDefinitionEntity workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId("wf-orders");
        workflow.setKeySlug("orders-workflow");
        workflow.setName("Orders Workflow");
        workflow.setStatus(workflowStatus);
        when(workflowMapper.selectBatchIds(any())).thenReturn(List.of(workflow));

        if (!"ACTIVE".equals(workflowStatus)) {
            assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.unit(service, agent).projectPublish(6L, "tester"));
            assertEquals("DRAFT", draft.getStatus());
            assertEquals("ACTIVE", previousActive.getStatus());
            assertEquals(5L, agent.getActiveConfigVersionId());
            verify(toolMapper, org.mockito.Mockito.never()).updateById(any(RuntimeAgentWorkflowToolEntity.class));
            return;
        }

        RuntimeAgentConfigViews.AgentConfigVersionView published = AgentDraftFixture.unit(service, agent).projectPublish(6L, "tester");

        ArgumentCaptor<RuntimeAgentWorkflowToolEntity> pinned =
                ArgumentCaptor.forClass(RuntimeAgentWorkflowToolEntity.class);
        verify(toolMapper).updateById(pinned.capture());
        assertEquals(42L, pinned.getValue().getWorkflowVersionId());
        assertEquals(42L, published.tools().get(0).workflowVersionId());
        assertEquals("v2.0.0", published.tools().get(0).workflowVersion());
        assertEquals("ACTIVE", draft.getStatus());
        assertEquals("ARCHIVED", previousActive.getStatus());
        assertEquals(6L, agent.getActiveConfigVersionId());
    }

    @Test
    void publishRejectsInvalidConfigJson() {
        RuntimeAgentConfigVersionMapper configMapper = mock(RuntimeAgentConfigVersionMapper.class);
        RuntimeAgentWorkflowToolMapper toolMapper = mock(RuntimeAgentWorkflowToolMapper.class);
        RuntimeAgentSkillBindingMapper skillBindingMapper = mock(RuntimeAgentSkillBindingMapper.class);
        RuntimeAgentMapper agentMapper = mock(RuntimeAgentMapper.class);
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimeAgentConfigService service = new RuntimeAgentConfigService(
                configMapper, toolMapper, skillBindingMapper, mock(RuntimeAgentRemoteBindingMapper.class),
                agentMapper, catalog(workflowMapper, versionMapper), new ObjectMapper());

        RuntimeAgentEntity agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        when(agentMapper.selectById("agent-1")).thenReturn(agent);
        RuntimeAgentConfigVersionEntity draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(6L);
        draft.setAgentId("agent-1");
        draft.setStatus("DRAFT");
        draft.setSystemPrompt("You are the orders supervisor");
        draft.setModelInstanceId("model-1");
        draft.setToolCatalogMode("ALLOW_LIST");
        draft.setConfigJson("{invalid-json");
        when(configMapper.selectById(6L)).thenReturn(draft);
        when(configMapper.selectOne(org.mockito.ArgumentMatchers.any())).thenReturn(draft);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> AgentDraftFixture.unit(service, agent).projectPublish(6L, "tester"));

        assertEquals("Agent configJson must be valid JSON", error.getMessage());
    }

    @Test
    void publishRejectsManagedExecutorAuthorityOutsideTheFixedVersionSchema() {
        RuntimeAgentConfigVersionMapper configMapper = mock(RuntimeAgentConfigVersionMapper.class);
        RuntimeAgentMapper agentMapper = mock(RuntimeAgentMapper.class);
        RuntimeAgentConfigService service = new RuntimeAgentConfigService(
                configMapper,
                mock(RuntimeAgentWorkflowToolMapper.class),
                mock(RuntimeAgentSkillBindingMapper.class),
                mock(RuntimeAgentRemoteBindingMapper.class),
                agentMapper,
                mock(RuntimeWorkflowToolCatalogQuery.class),
                new ObjectMapper());
        RuntimeAgentEntity agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        when(agentMapper.selectById("agent-1")).thenReturn(agent);
        RuntimeAgentConfigVersionEntity draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(6L);
        draft.setAgentId("agent-1");
        draft.setStatus("DRAFT");
        draft.setSystemPrompt("You are the orders supervisor");
        draft.setModelInstanceId("model-1");
        draft.setToolCatalogMode("ALLOW_LIST");
        draft.setConfigJson("""
                {"managedExecutor":{
                  "enabled":true,
                  "allowedTools":["managed_executor.start"],
                  "sandboxProfile":"ANALYZE_READONLY",
                  "acceptanceProfile":"PROJECT_DEFAULT",
                  "maxWallTimeSeconds":900,
                  "approvalTimeoutSeconds":300,
                  "network":"ALLOW_ALL"
                }}
                """);
        when(configMapper.selectById(6L)).thenReturn(draft);
        when(configMapper.selectOne(org.mockito.ArgumentMatchers.any())).thenReturn(draft);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> AgentDraftFixture.unit(service, agent).projectPublish(6L, "tester"));

        assertEquals("Agent managedExecutor config contains unsupported field: network", error.getMessage());
    }

    @Test
    void publishingAnEnabledManagedExecutorRequiresAnExplicitSupportedProvider() {
        ObjectMapper json = new ObjectMapper();
        RuntimeAgentConfigVersionEntity draft = new RuntimeAgentConfigVersionEntity();
        draft.setSystemPrompt("Analyse orders");
        draft.setModelInstanceId("model-1");
        draft.setToolCatalogMode("ALLOW_LIST");
        String config = """
                {"managedExecutor":{"enabled":true,"allowedTools":["managed_executor.start"],
                  "sandboxProfile":"ANALYZE_READONLY","acceptanceProfile":"PROJECT_DEFAULT",
                  "maxWallTimeSeconds":900,"approvalTimeoutSeconds":300%s}}
                """;
        draft.setConfigJson(config.formatted(""));
        assertThrows(IllegalArgumentException.class, () -> RuntimeAgentConfigValidator.validatePublishable(json, draft));
        draft.setConfigJson("{\"managedExecutor\":{\"enabled\":false}}");
        RuntimeAgentConfigValidator.validatePublishable(json, draft);
        for (String provider : java.util.List.of("\"CODEX\"", "\" opencode \"", "\"DEEPSEEK_HARNESS\"", "\"ANTIGRAVITY\"")) {
            draft.setConfigJson(config.formatted(",\"executorProvider\":" + provider));
            RuntimeAgentConfigValidator.validatePublishable(json, draft);
        }
        for (String invalid : java.util.List.of("null", "true", "123", "[]", "\"\"", "\"unknown\"")) {
            draft.setConfigJson(config.formatted(",\"executorProvider\":" + invalid));
            assertThrows(IllegalArgumentException.class, () -> RuntimeAgentConfigValidator.validatePublishable(json, draft));
        }
    }

    @Test
    void explicitlyReplacesOneWorkflowAndPreservesTheOtherCatalogEntries() {
        RuntimeAgentConfigVersionMapper configMapper = mock(RuntimeAgentConfigVersionMapper.class);
        RuntimeAgentWorkflowToolMapper toolMapper = mock(RuntimeAgentWorkflowToolMapper.class);
        RuntimeAgentSkillBindingMapper skillBindingMapper = mock(RuntimeAgentSkillBindingMapper.class);
        RuntimeAgentMapper agentMapper = mock(RuntimeAgentMapper.class);
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimeAgentConfigService service = new RuntimeAgentConfigService(
                configMapper, toolMapper, skillBindingMapper, mock(RuntimeAgentRemoteBindingMapper.class),
                agentMapper, catalog(workflowMapper, versionMapper), new ObjectMapper());

        RuntimeAgentEntity agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        when(agentMapper.selectById("agent-1")).thenReturn(agent);
        RuntimeAgentConfigVersionEntity draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(12L);
        draft.setAgentId("agent-1");
        draft.setVersionNo(2);
        draft.setStatus("DRAFT");
        when(configMapper.selectOne(any())).thenReturn(draft);
        when(configMapper.selectById(12L)).thenReturn(draft);

        RuntimeAgentWorkflowToolEntity oldTool = workflowTool(
                31L, "wf-old", 21L, "old_page_assistant", 0);
        RuntimeAgentWorkflowToolEntity retainedTool = workflowTool(
                32L, "wf-retained", 22L, "cycle_audit", 1);
        when(toolMapper.selectList(any())).thenReturn(List.of(oldTool, retainedTool));

        RuntimeWorkflowDefinitionEntity oldWorkflow = workflow(
                "wf-old", "old-page-assistant", "Old page assistant");
        RuntimeWorkflowDefinitionEntity retainedWorkflow = workflow(
                "wf-retained", "cycle-audit", "Cycle audit");
        RuntimeWorkflowDefinitionEntity replacementWorkflow = workflow(
                "wf-new", "new-page-assistant", "New page assistant");
        when(workflowMapper.selectBatchIds(any())).thenReturn(
                List.of(oldWorkflow, retainedWorkflow, replacementWorkflow));

        RuntimeWorkflowVersionEntity oldVersion = workflowVersion(21L, "wf-old");
        RuntimeWorkflowVersionEntity retainedVersion = workflowVersion(22L, "wf-retained");
        RuntimeWorkflowVersionEntity replacementVersion = workflowVersion(23L, "wf-new");
        when(versionMapper.listActiveByWorkflowIds(List.of("wf-new", "wf-retained")))
                .thenReturn(List.of(replacementVersion, retainedVersion));
        when(versionMapper.selectBatchIds(any())).thenReturn(
                List.of(oldVersion, retainedVersion));

        AgentDraftFixture.unit(service, agent).editTools(List.of(
                new RuntimeAgentConfigViews.WorkflowToolRequest(
                        "wf-new",
                        "new_page_assistant",
                        "New page assistant",
                        null,
                        null,
                        "PAGE_ACTION",
                        "workflow:new-page-assistant",
                        false,
                        true,
                        0),
                new RuntimeAgentConfigViews.WorkflowToolRequest("wf-retained", "cycle_audit",
                        null, null, null, "READ", null, true, true, 1)));

        ArgumentCaptor<RuntimeAgentWorkflowToolEntity> inserted =
                ArgumentCaptor.forClass(RuntimeAgentWorkflowToolEntity.class);
        verify(toolMapper, org.mockito.Mockito.times(2)).insert(inserted.capture());
        List<RuntimeAgentWorkflowToolEntity> saved = inserted.getAllValues();
        assertEquals(List.of("wf-new", "wf-retained"),
                saved.stream().map(RuntimeAgentWorkflowToolEntity::getWorkflowId).toList());
        assertEquals(0, saved.get(0).getPriority());
        assertEquals(1, saved.get(1).getPriority());
    }

    @Test
    void rejectsReplacementWhenTheNamedOldWorkflowIsNotAttached() {
        RuntimeAgentConfigVersionMapper configMapper = mock(RuntimeAgentConfigVersionMapper.class);
        RuntimeAgentWorkflowToolMapper toolMapper = mock(RuntimeAgentWorkflowToolMapper.class);
        RuntimeAgentSkillBindingMapper skillBindingMapper = mock(RuntimeAgentSkillBindingMapper.class);
        RuntimeAgentMapper agentMapper = mock(RuntimeAgentMapper.class);
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimeAgentConfigService service = new RuntimeAgentConfigService(
                configMapper, toolMapper, skillBindingMapper, mock(RuntimeAgentRemoteBindingMapper.class),
                agentMapper, catalog(workflowMapper, versionMapper), new ObjectMapper());

        RuntimeAgentEntity agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        when(agentMapper.selectById("agent-1")).thenReturn(agent);
        agent.setActiveConfigVersionId(12L);
        var active = new RuntimeAgentConfigVersionEntity();
        active.setId(12L);
        active.setAgentId("agent-1");
        active.setStatus("ACTIVE");
        when(configMapper.selectById(12L)).thenReturn(active);
        when(toolMapper.selectList(any())).thenReturn(List.of());

        RuntimeWorkflowDefinitionEntity replacementWorkflow = workflow(
                "wf-new", "new-page-assistant", "New page assistant");
        when(workflowMapper.selectBatchIds(List.of("wf-new"))).thenReturn(List.of(replacementWorkflow));
        when(versionMapper.listActiveByWorkflowIds(List.of("wf-new"))).thenReturn(
                List.of(workflowVersion(23L, "wf-new")));

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> service.publishWorkflowAttachment("agent-1",
                        new RuntimeAgentConfigViews.WorkflowToolRequest(
                                "wf-new", "new_page_assistant", null, null,
                                null, "PAGE_ACTION", null, false, true, null),
                        "wf-missing", "model-1", "reviewer", false, null));

        assertEquals(
                "replaceWorkflowId must name an attached Workflow and replacement Workflow must be different and unattached",
                error.getMessage());
    }

    @Test
    void storesCatalogAttestedExactSkillVersionInAgentDraft() throws Exception {
        RuntimeAgentConfigVersionMapper configMapper = mock(RuntimeAgentConfigVersionMapper.class);
        RuntimeAgentWorkflowToolMapper toolMapper = mock(RuntimeAgentWorkflowToolMapper.class);
        RuntimeAgentSkillBindingMapper skillBindingMapper = mock(RuntimeAgentSkillBindingMapper.class);
        RuntimeAgentMapper agentMapper = mock(RuntimeAgentMapper.class);
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimeAgentConfigService service = new RuntimeAgentConfigService(
                configMapper, toolMapper, skillBindingMapper, mock(RuntimeAgentRemoteBindingMapper.class),
                agentMapper, catalog(workflowMapper, versionMapper), new ObjectMapper());

        RuntimeAgentEntity agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        when(agentMapper.selectById("agent-1")).thenReturn(agent);
        RuntimeAgentConfigVersionEntity draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(12L);
        draft.setAgentId("agent-1");
        draft.setVersionNo(2);
        draft.setStatus("DRAFT");
        when(configMapper.selectOne(any())).thenReturn(draft);
        when(configMapper.selectById(12L)).thenReturn(draft);
        when(toolMapper.selectList(any())).thenReturn(List.of());
        when(skillBindingMapper.selectList(any())).thenReturn(List.of());

        String sourceSha = "a".repeat(64);
        String treeSha = "b".repeat(64);
        String manifest = new ObjectMapper().writeValueAsString(java.util.Map.of(
                "name", "demo-skill",
                "sourceRoot", "demo-skill/",
                "sourceSha256", sourceSha,
                "contentTreeSha256", treeSha,
                "files", List.of(java.util.Map.of(
                        "path", "SKILL.md", "size", 10, "sha256", "c".repeat(64)))));
        RuntimeAgentConfigViews.SkillBindingRequest skill =
                new RuntimeAgentConfigViews.SkillBindingRequest(
                        11L, 21L, "reachai", "demo-skill", "Demo Skill", "1.2.3",
                        "PUBLISHED", sourceSha, treeSha, "demo-skill/", manifest,
                        "{\"hasScripts\":false}", false, "MODEL_SELECTED", "DENY",
                        true, true, 3, "PUBLIC", null);

        AgentDraftFixture.unit(service, agent).edit(new RuntimeAgentConfigViews.AgentConfigDraftRequest(
                null, null, null, null, null, null, null, null,
                null, null, null, null, null, List.of(skill), null, null));

        ArgumentCaptor<RuntimeAgentSkillBindingEntity> saved =
                ArgumentCaptor.forClass(RuntimeAgentSkillBindingEntity.class);
        verify(skillBindingMapper).insert(saved.capture());
        assertEquals(11L, saved.getValue().getSkillId());
        assertEquals(21L, saved.getValue().getSkillVersionId());
        assertEquals("reachai", saved.getValue().getPublisher());
        assertEquals("demo-skill", saved.getValue().getStandardName());
        assertEquals("PUBLIC", saved.getValue().getVisibility());
        assertEquals(sourceSha, saved.getValue().getSourceSha256());
        assertEquals("DENY", saved.getValue().getScriptPolicy());
        assertEquals(true, saved.getValue().getRequired());
        assertEquals(0, saved.getValue().getPriority());
    }

    @Test
    void rejectsRequiredSkillThatIsDisabledBeforeAgentPublish() {
        RuntimeAgentConfigVersionMapper configMapper = mock(RuntimeAgentConfigVersionMapper.class);
        RuntimeAgentWorkflowToolMapper toolMapper = mock(RuntimeAgentWorkflowToolMapper.class);
        RuntimeAgentSkillBindingMapper skillBindingMapper = mock(RuntimeAgentSkillBindingMapper.class);
        RuntimeAgentMapper agentMapper = mock(RuntimeAgentMapper.class);
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimeAgentConfigService service = new RuntimeAgentConfigService(
                configMapper, toolMapper, skillBindingMapper, mock(RuntimeAgentRemoteBindingMapper.class),
                agentMapper, catalog(workflowMapper, versionMapper), new ObjectMapper());

        RuntimeAgentEntity agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        when(agentMapper.selectById("agent-1")).thenReturn(agent);
        RuntimeAgentConfigVersionEntity draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(12L);
        draft.setAgentId("agent-1");
        draft.setStatus("DRAFT");
        draft.setSystemPrompt("prompt");
        draft.setModelInstanceId("model-1");
        draft.setToolCatalogMode("ALLOW_LIST");
        when(configMapper.selectById(12L)).thenReturn(draft);
        when(configMapper.selectOne(org.mockito.ArgumentMatchers.any())).thenReturn(draft);
        when(toolMapper.selectList(any())).thenReturn(List.of());
        RuntimeAgentSkillBindingEntity binding = new RuntimeAgentSkillBindingEntity();
        binding.setPublisher("reachai");
        binding.setStandardName("required-skill");
        binding.setVisibility("PUBLIC");
        binding.setRequired(true);
        binding.setEnabled(false);
        when(skillBindingMapper.selectList(any())).thenReturn(List.of(binding));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> AgentDraftFixture.unit(service, agent).projectPublish(12L, "tester"));

        assertEquals("Required Agent Skill must be enabled: reachai/required-skill", error.getMessage());
    }

    @Test
    void rejectsProjectSkillWhenAgentProjectChangedBeforePublish() {
        RuntimeAgentConfigVersionMapper configMapper = mock(RuntimeAgentConfigVersionMapper.class);
        RuntimeAgentWorkflowToolMapper toolMapper = mock(RuntimeAgentWorkflowToolMapper.class);
        RuntimeAgentSkillBindingMapper skillBindingMapper = mock(RuntimeAgentSkillBindingMapper.class);
        RuntimeAgentMapper agentMapper = mock(RuntimeAgentMapper.class);
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimeAgentConfigService service = new RuntimeAgentConfigService(
                configMapper, toolMapper, skillBindingMapper, mock(RuntimeAgentRemoteBindingMapper.class),
                agentMapper, catalog(workflowMapper, versionMapper), new ObjectMapper());

        RuntimeAgentEntity agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        agent.setProjectCode("project-b");
        when(agentMapper.selectById("agent-1")).thenReturn(agent);
        RuntimeAgentConfigVersionEntity draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(12L);
        draft.setAgentId("agent-1");
        draft.setStatus("DRAFT");
        draft.setSystemPrompt("prompt");
        draft.setModelInstanceId("model-1");
        draft.setToolCatalogMode("ALLOW_LIST");
        when(configMapper.selectById(12L)).thenReturn(draft);
        when(configMapper.selectOne(org.mockito.ArgumentMatchers.any())).thenReturn(draft);
        when(toolMapper.selectList(any())).thenReturn(List.of());
        RuntimeAgentSkillBindingEntity binding = new RuntimeAgentSkillBindingEntity();
        binding.setPublisher("reachai");
        binding.setStandardName("project-skill");
        binding.setVisibility("PROJECT");
        binding.setProjectCode("project-a");
        when(skillBindingMapper.selectList(any())).thenReturn(List.of(binding));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> AgentDraftFixture.unit(service, agent).projectPublish(12L, "tester"));

        assertEquals("Project-scoped Agent Skill no longer matches the Agent project: reachai/project-skill",
                error.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FOREIGN", "MISSING", "UNPINNED"})
    void unavailablePinnedContractNeverExposesAnotherVersionOrTheWorkingCopy(String state) {
        var configs = mock(RuntimeAgentConfigVersionMapper.class);
        var tools = mock(RuntimeAgentWorkflowToolMapper.class);
        var workflows = mock(RuntimeWorkflowDefinitionMapper.class);
        var versions = mock(RuntimeWorkflowVersionMapper.class);
        var service = new RuntimeAgentConfigService(configs, tools, mock(RuntimeAgentSkillBindingMapper.class),
                mock(RuntimeAgentRemoteBindingMapper.class), mock(RuntimeAgentMapper.class),
                catalog(workflows, versions), new ObjectMapper());
        var config = new RuntimeAgentConfigVersionEntity();
        config.setId(12L);
        config.setAgentId("agent-1");
        config.setStatus("ACTIVE");
        when(configs.selectById(12L)).thenReturn(config);
        var row = workflowTool(1L, "wf-orders", "UNPINNED".equals(state) ? null : 99L, "query_orders", 0);
        when(tools.selectList(any())).thenReturn(List.of(row));
        var workflow = workflow("wf-orders", "orders", "Orders");
        workflow.setInputSchemaJson("{\"title\":\"mutable input\"}");
        workflow.setOutputSchemaJson("{\"title\":\"mutable output\"}");
        when(workflows.selectBatchIds(any())).thenReturn(List.of(workflow));
        var foreign = workflowVersion(99L, "wf-foreign");
        foreign.setStatus("ACTIVE");
        foreign.setGraphSpecSnapshotJson("{\"inputSchema\":{\"title\":\"foreign input\"},\"outputSchema\":{\"title\":\"foreign output\"}}");
        when(versions.selectBatchIds(any())).thenReturn("FOREIGN".equals(state) ? List.of(foreign) : List.of());

        var view = service.listTools("agent-1", 12L).get(0);

        org.junit.jupiter.api.Assertions.assertNull(view.inputSchemaJson());
        org.junit.jupiter.api.Assertions.assertNull(view.outputSchemaJson());
        org.junit.jupiter.api.Assertions.assertNull(view.workflowVersionId());
        assertEquals("Orders", view.workflowName());
    }

    private RuntimeWorkflowToolCatalogQuery catalog(RuntimeWorkflowDefinitionMapper workflows,
                                                    RuntimeWorkflowVersionMapper versions) {
        return new RuntimeWorkflowToolCatalogReader(workflows, versions, new ObjectMapper());
    }

    private RuntimeAgentWorkflowToolEntity workflowTool(
            Long id,
            String workflowId,
            Long workflowVersionId,
            String toolName,
            int priority) {
        RuntimeAgentWorkflowToolEntity tool = new RuntimeAgentWorkflowToolEntity();
        tool.setId(id);
        tool.setAgentId("agent-1");
        tool.setAgentConfigVersionId(12L);
        tool.setWorkflowId(workflowId);
        tool.setWorkflowVersionId(workflowVersionId);
        tool.setToolName(toolName);
        tool.setRiskLevel("PAGE_ACTION");
        tool.setReadOnly(false);
        tool.setEnabled(true);
        tool.setPriority(priority);
        return tool;
    }

    private RuntimeWorkflowDefinitionEntity workflow(
            String id,
            String keySlug,
            String description) {
        RuntimeWorkflowDefinitionEntity workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId(id);
        workflow.setKeySlug(keySlug);
        workflow.setName(description);
        workflow.setDescription(description);
        workflow.setStatus("ACTIVE");
        return workflow;
    }

    private RuntimeWorkflowVersionEntity workflowVersion(Long id, String workflowId) {
        RuntimeWorkflowVersionEntity version = new RuntimeWorkflowVersionEntity();
        version.setId(id);
        version.setWorkflowId(workflowId);
        version.setVersion("v1.0.0");
        version.setStatus("ACTIVE");
        version.setGraphSpecSnapshotJson("{\"nodes\":[]}");
        return version;
    }
}
