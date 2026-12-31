package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentMemoryPolicy;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.control.RuntimePersonalMemoryClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalMemoryClient.ToolResponse;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SupervisorPersonalMemoryToolboxTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RuntimeMemoryAccess.Grant grant = new RuntimeMemoryAccess.Grant(
            true, true, true, "请记住查库存默认看上海一号仓，然后忘掉这条记忆", "turn");

    private static RuntimeAgentView sampleAgent() {
        return new RuntimeAgentView(
                "ag-1", 10L, "yudao-erp", "erp-assistant", "ERP 助手", "desc",
                "PROJECT", null, true, 1L, 1L, 1, "ACTIVE", "AGENTSCOPE",
                0, null, null, 0, "CONSOLE", null, null, null);
    }

    @Test
    void opensOnlyForTrustedInteractiveIdentitiesAndRespectsReadWritePolicy() {
        RuntimePersonalMemoryClient client = mock(RuntimePersonalMemoryClient.class);
        SupervisorPersonalMemoryToolbox toolbox = new SupervisorPersonalMemoryToolbox(client, objectMapper);
        RuntimeAgentView agent = sampleAgent();
        WorkflowExecutionIdentity embedUser = WorkflowExecutionIdentity.fromEmbedSession(
                "default", 10L, "yudao-erp", "emp-9", List.of("SALES"));
        WorkflowExecutionIdentity untrusted = WorkflowExecutionIdentity.fromAgent(10L, "yudao-erp");
        WorkflowExecutionIdentity a2a = WorkflowExecutionIdentity.fromA2aRemoteAgent(
                "default", 10L, "yudao-erp", "partner-1");

        // All off -> null
        assertNull(toolbox.open(agent, RuntimeAgentMemoryPolicy.DEFAULT, embedUser,
                "s1", "t1", false, () -> null, null, grant, null));
        // Evaluation -> null even when policy enables read/write
        RuntimeAgentMemoryPolicy bothOn = new RuntimeAgentMemoryPolicy(true, 40, true, "EXPLICIT");
        assertNull(toolbox.open(agent, bothOn, embedUser, "s1", "t1", true, () -> null, null, grant, null));
        // Untrusted or non-interactive A2A -> null
        assertNull(toolbox.open(agent, bothOn, untrusted, "s1", "t1", false, () -> null, null, grant, null));
        assertNull(toolbox.open(agent, bothOn, a2a, "s1", "t1", false, () -> null, null, grant, null));

        // Read-only -> only reachai_memory_search
        var readOnlySession = toolbox.open(agent,
                new RuntimeAgentMemoryPolicy(true, 40, true, "OFF"),
                embedUser, "s1", "t1", false, () -> null, null, grant, null);
        assertEquals(List.of("reachai_memory_search"),
                readOnlySession.tools().stream().map(AgentTool::getName).toList());

        // Read + Explicit write -> search, save, update, forget
        var fullSession = toolbox.open(agent, bothOn, embedUser, "s1", "t1", false, () -> null, null, grant, null);
        assertEquals(List.of(
                        "reachai_memory_search",
                        "reachai_memory_save",
                        "reachai_memory_update",
                        "reachai_memory_forget"),
                fullSession.tools().stream().map(AgentTool::getName).toList());
    }

    @Test
    void searchBindsRevisionsOnlyToMemoryIdAndUsesTheOriginalTurn() {
        for (String key : List.of("memoryId", "id")) {
            var client = mock(RuntimePersonalMemoryClient.class);
            when(client.execute(org.mockito.ArgumentMatchers.any())).thenReturn(
                    new ToolResponse(true, "SEARCHED", null, null, null, null, null, null, "found",
                            List.of(Map.of(key, 101, "revision", "r1")), false, null, Map.of(), true, true, null, null),
                    new ToolResponse(true, "FORGOTTEN", 101L, null, null, null, null, null, "deleted",
                            List.of(), false, null, Map.of(), true, true, null, null));
            var session = new SupervisorPersonalMemoryToolbox(client, objectMapper).open(sampleAgent(),
                    new RuntimeAgentMemoryPolicy(true, 40, true, "EXPLICIT"),
                    WorkflowExecutionIdentity.fromEmbedSession("default", 10L, "yudao-erp", "emp-9"),
                    "s1", "t1", false, () -> null, null, grant, null);
            for (String operation : List.of("search", "forget")) {
                var tool = session.tools().stream().filter(t -> t.getName().equals("reachai_memory_" + operation))
                        .findFirst().orElseThrow();
                tool.callAsync(ToolCallParam.builder().input(Map.of("memoryId", 101, "query", "仓库",
                        "expectedRevision", "forged", "requestId", "forged")).build()).block();
            }
            verify(client).execute(argThat(req -> "turn-FORGET-1".equals(req.requestId())
                    && grant.original().equals(req.userMessage())
                    && java.util.Objects.equals("memoryId".equals(key) ? "r1" : null, req.expectedRevision())));
        }
    }

    @Test
    void executesSaveAndForgetAndCollectsStructuredActionReceipts() {
        RuntimePersonalMemoryClient client = mock(RuntimePersonalMemoryClient.class);
        SupervisorPersonalMemoryToolbox toolbox = new SupervisorPersonalMemoryToolbox(client, objectMapper);
        RuntimeAgentView agent = sampleAgent();
        WorkflowExecutionIdentity embedUser = WorkflowExecutionIdentity.fromEmbedSession(
                "default", 10L, "yudao-erp", "emp-9", List.of("SALES"));

        when(client.execute(argThat(req -> req != null && "SAVE".equals(req.operation()))))
                .thenReturn(new ToolResponse(true, "SAVED", 101L, "PREFERENCE", "PROJECT",
                        "芋道 ERP", "偏好", "默认仓库", "已记住", List.of(), false, null,
                        Map.of(), null, null, null, null));
        when(client.execute(argThat(req -> req != null && "FORGET".equals(req.operation()))))
                .thenReturn(new ToolResponse(true, "FORGOTTEN", 101L, null, null,
                        null, null, null, "已删除", List.of(), false, null,
                        Map.of(), null, null, null, null));

        var session = toolbox.open(agent,
                new RuntimeAgentMemoryPolicy(true, 40, true, "EXPLICIT"),
                embedUser, "s1", "t1", false, () -> null, null, grant, null);

        AgentTool saveTool = session.tools().stream()
                .filter(t -> "reachai_memory_save".equals(t.getName())).findFirst().orElseThrow();
        ToolResultBlock saveRes = saveTool.callAsync(ToolCallParam.builder()
                .input(Map.of("content", "查库存默认看上海一号仓", "title", "默认仓库", "kind", "PREFERENCE"))
                .build()).block();

        String saveText = ((TextBlock) saveRes.getOutput().get(0)).getText();
        assertTrue(saveText.contains("\"SAVED\""));
        verify(client).execute(argThat(req -> "EMBED_SESSION".equals(req.identitySource())
                && "emp-9".equals(req.userId())
                && "yudao-erp".equals(req.projectCode())
                && "project".equals(req.scope())));

        AgentTool forgetTool = session.tools().stream()
                .filter(t -> "reachai_memory_forget".equals(t.getName())).findFirst().orElseThrow();
        forgetTool.callAsync(ToolCallParam.builder()
                .input(Map.of("memoryId", 101))
                .build()).block();

        assertTrue(session.mutationExecuted());
        assertEquals(2, session.actions().size());
        assertEquals("SAVED", session.actions().get(0).get("action"));
        assertEquals("芋道 ERP", session.actions().get(0).get("layerName"));
        assertEquals("FORGOTTEN", session.actions().get(1).get("action"));
    }
}
