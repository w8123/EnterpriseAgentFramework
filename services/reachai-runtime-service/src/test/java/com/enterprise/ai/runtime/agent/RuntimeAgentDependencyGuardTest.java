package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.client.ResourceUseClient;
import com.enterprise.ai.runtime.execution.RuntimeAgentRunLifecyclePort;
import com.enterprise.ai.runtime.supervisor.RuntimeAgentExecutionService;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowPublishedVersionView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeAgentDependencyGuardTest {
    private final ResourceUseClient grants = mock(ResourceUseClient.class);
    private final RuntimeAgentDependencyGuard guard = new RuntimeAgentDependencyGuard(grants);

    @Test
    void missingModelGrantBlocksPublicationBeforeChangingTheActiveVersion() {
        var configs = mock(RuntimeAgentConfigVersionMapper.class);
        var agents = mock(RuntimeAgentMapper.class);
        var service = new RuntimeAgentConfigService(configs, mock(RuntimeAgentWorkflowToolMapper.class),
                mock(RuntimeAgentSkillBindingMapper.class), mock(RuntimeAgentRemoteBindingMapper.class),
                agents, mock(RuntimeWorkflowToolCatalogQuery.class), new ObjectMapper());
        service.setDependencyGuard(guard);
        var agent = new RuntimeAgentEntity();
        agent.setId("agent-1");
        agent.setActiveConfigVersionId(5L);
        when(agents.selectById("agent-1")).thenReturn(agent);
        var draft = new RuntimeAgentConfigVersionEntity();
        draft.setId(6L);
        draft.setAgentId("agent-1");
        draft.setStatus("DRAFT");
        draft.setSystemPrompt("rules");
        draft.setModelInstanceId("model-1");
        draft.setToolCatalogMode("ALLOW_LIST");
        when(configs.selectById(6L)).thenReturn(draft);
        when(configs.selectOne(org.mockito.ArgumentMatchers.any())).thenReturn(draft);
        doThrow(new IllegalArgumentException("denied")).when(grants).require("AGENT", "agent-1", "MODEL", "model-1");
        assertThrows(IllegalArgumentException.class, () -> AgentDraftFixture.unit(service, agent).projectPublish(6L, "tester"));
        verify(grants).require("AGENT", "agent-1", "MODEL", "model-1");
        assertEquals(5L, agent.getActiveConfigVersionId());
        assertEquals("DRAFT", draft.getStatus());
    }

    @Test
    void systemAndIndependentToolsCannotBeMixedEvenWhenTheirNamesMatch() {
        var agent = new RuntimeAgentEntity();
        agent.setId("a1");
        var own = new RuntimeWorkflowToolCatalogQuery.Workflow("flow-1", "same", "same", null,
                true, null, null, "STUDIO");
        var system = new RuntimeWorkflowToolCatalogQuery.Workflow("flow-2", "same", "same", null,
                true, 7L, "orders", "STUDIO");
        var sdk = new RuntimeWorkflowToolCatalogQuery.Workflow("flow-3", "same", "same", null,
                true, null, null, "SDK");
        assertThrows(IllegalArgumentException.class, () -> guard.requireBinding(agent, system));
        assertThrows(IllegalArgumentException.class, () -> guard.requireBinding(agent, sdk));
        guard.requireBinding(agent, own);
        verify(grants).require("AGENT", "a1", "WORKFLOW", "flow-1");
        agent.setProjectCode("orders");
        assertThrows(IllegalArgumentException.class, () -> guard.requireBinding(agent, own));
        assertThrows(IllegalArgumentException.class, () -> guard.requireBinding(agent, system));
        agent.setProjectId(7L);
        guard.requireBinding(agent, system);
        verifyNoMoreInteractions(grants);
    }

    @Test
    void revokedWorkflowBlocksReplayAndResumeBeforeCallingSupervisor() {
        var contexts = mock(RuntimeAgentExecutionContextResolver.class);
        var supervisor = mock(SupervisorRuntimeAdapter.class);
        var service = new RuntimeAgentExecutionService(contexts, supervisor, null, null, null,
                mock(RuntimeAgentRunLifecyclePort.class));
        ReflectionTestUtils.setField(service, "dependencies", guard);
        var target = context();
        when(contexts.resolvePublished("a1", 5L)).thenReturn(Optional.of(target));
        when(contexts.resolvePinned("a1", 5L)).thenReturn(Optional.of(target));
        doThrow(new IllegalArgumentException("denied")).when(grants).require("AGENT", "a1", "WORKFLOW", "flow-1");
        var result = service.executePublishedConfig("a1", 5L, Map.of("message", "retry"), true,
                com.enterprise.ai.runtime.execution.RuntimeAgentExecutionEventSink.NOOP,
                com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation.NOOP,
                com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.fromAgent(
                        "default", null, null, "platform:7:operator"));
        assertEquals(false, result.get("success"));
        assertEquals("AGENT_RESOURCE_ACCESS_DENIED", ((Map<?, ?>) result.get("metadata")).get("code"));
        var resume = new RuntimeAgentResumeValidator(contexts, guard,
                mock(com.enterprise.ai.runtime.decision.DecisionEngines.class), new com.fasterxml.jackson.databind.ObjectMapper());
        assertThrows(IllegalArgumentException.class, () -> resume.requireAllowed("a1", 5L, "flow-1", 9L));
        verify(grants, times(2)).require("AGENT", "a1", "MODEL", "model");
        verify(grants, times(2)).require("AGENT", "a1", "WORKFLOW", "flow-1");
        verifyNoInteractions(supervisor);
    }

    @Test
    void modelBillingDoesNotInventBusinessIdentityOrMeterTheBuiltInDocumentAssistantAsAnApplication() {
        var agent = context().agentView();
        assertEquals("AGENT:a1", agent.modelBillingScope());
        assertNull(agent.projectCode());
        assertNull(new RuntimeAgentExecutionView("@document", null, null, "doc", "doc", null, null, null,
                true, null, null, null, "STUDIO").toRuntimeAgentView(0, null).modelBillingScope());
        assertEquals("orders", new RuntimeAgentExecutionView("a1", 7L, "orders", "agent", "agent", null,
                null, null, true, null, null, null, "STUDIO").toRuntimeAgentView(0, null).modelBillingScope());
    }

    @Test
    void projectOwnershipIsVerifiedForBothBindingAndExecutionIncludingRestoredVersions() {
        var agent = new RuntimeAgentEntity();
        agent.setId("a1");
        agent.setProjectId(101L);
        agent.setProjectCode("orders");
        for (var target : List.of(
                projectWorkflow(202L, "inventory"), projectWorkflow(202L, "orders"),
                projectWorkflow(101L, "inventory"), projectWorkflow(null, "orders"),
                projectWorkflow(101L, null), projectWorkflow(null, null))) {
            assertThrows(IllegalArgumentException.class, () -> guard.requireBinding(agent, target));
            assertThrows(IllegalArgumentException.class, () -> guard.requireExecution(
                    context(101L, "orders", target.projectId(), target.projectCode())));
        }
        guard.requireBinding(agent, projectWorkflow(101L, "orders"));
        guard.requireExecution(context(101L, "orders", 101L, "orders"));
        assertThrows(IllegalArgumentException.class, () -> guard.requireExecution(context(null, "orders", null, "orders")));
        assertThrows(IllegalArgumentException.class, () -> guard.requireExecution(context(101L, null, 101L, null)));
        verifyNoInteractions(grants);
    }

    private RuntimeWorkflowToolCatalogQuery.Workflow projectWorkflow(Long projectId, String projectCode) {
        return new RuntimeWorkflowToolCatalogQuery.Workflow("flow-1", "test", "test", null,
                true, projectId, projectCode, "STUDIO");
    }

    private RuntimeAgentExecutionContext context() {
        return context(null, null, null, null);
    }

    private RuntimeAgentExecutionContext context(Long projectId, String projectCode, Long flowProjectId, String flowCode) {
        var agent = new RuntimeAgentExecutionView("a1", projectId, projectCode, "agent", "agent", null, null, null,
                true, 5L, null, null, "STUDIO");
        var config = RuntimeAgentConfigSnapshot.builder().id(5L).versionNo(1).agentId("a1").modelInstanceId("model").build();
        var tool = RuntimeAgentWorkflowToolSnapshot.builder().agentId("a1").workflowId("flow-1")
                .workflowVersionId(9L).enabled(true).build();
        var workflow = RuntimeWorkflowExecutionView.builder().id("flow-1").projectId(flowProjectId).projectCode(flowCode)
                .definitionAuthority("STUDIO").build();
        var version = RuntimeWorkflowPublishedVersionView.builder().id(9L).workflowId("flow-1").build();
        return new RuntimeAgentExecutionContext(agent, config, List.of(tool), List.of(), List.of(),
                List.of(new RuntimeResolvedWorkflowTarget(tool, workflow, version)), null);
    }
}
