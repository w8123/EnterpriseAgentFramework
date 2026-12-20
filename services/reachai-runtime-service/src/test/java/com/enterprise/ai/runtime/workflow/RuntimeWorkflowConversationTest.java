package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeWorkflowConversationTest {

    @Test
    void namespaceAllowsConversationWritesAndProtectsReservedAlias() {
        assertEquals("conversation.turnCount",
                WorkflowVariableNamespaces.normalizeBusinessWriteTarget("conversation.turnCount"));
        assertEquals("conversation.profile.city",
                WorkflowVariableNamespaces.normalizeBusinessWriteTarget("conversation.profile.city"));
        assertTrue(WorkflowVariableNamespaces.isReservedAlias("conversation"));
        assertThrows(IllegalArgumentException.class,
                () -> WorkflowVariableNamespaces.varPath("conversation"));
        assertThrows(IllegalArgumentException.class,
                () -> WorkflowVariableNamespaces.normalizeBusinessWriteTarget("conversation"));
    }

    @Test
    void twoTurnWorkflowPersistsConversationVariablesAndInjectsLlmMemoryWindow() {
        ObjectMapper objectMapper = new ObjectMapper();
        RuntimeModelServiceClient modelClient = mock(RuntimeModelServiceClient.class);
        ModelChatData reply1 = new ModelChatData();
        reply1.setContent("已记住你喜欢深色主题");
        ModelChatData reply2 = new ModelChatData();
        reply2.setContent("你刚才提到你喜欢深色主题，当前是第 2 轮");
        when(modelClient.chat(any())).thenReturn(
                new ModelChatResult(200, "ok", reply1),
                new ModelChatResult(200, "ok", reply2));

        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper,
                modelClient,
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowConversationService convService = new RuntimeWorkflowConversationService(objectMapper);

        String graphJson = """
                {
                  "schemaVersion": 2,
                  "conversationVariables": [
                    {"name": "turnCount", "type": "integer", "defaultValue": 0, "description": "对话轮次"},
                    {"name": "lastUserMsg", "type": "string", "defaultValue": ""}
                  ],
                  "entryNodeId": "assign_1",
                  "exitNodeIds": ["llm_1"],
                  "nodes": [
                    {
                      "id": "assign_1",
                      "type": "VARIABLE_ASSIGN",
                      "name": "更新对话变量",
                      "config": {
                        "operations": [
                          {"target": "conversation.turnCount", "operator": "increment", "value": 1},
                          {"target": "conversation.lastUserMsg", "operator": "set", "value": "{{message}}"}
                        ]
                      }
                    },
                    {
                      "id": "llm_1",
                      "type": "LLM",
                      "name": "记忆助手",
                      "config": {
                        "modelInstanceId": "mdl_chat_1",
                        "systemPrompt": "你是多轮助手，当前轮次={{conversation.turnCount}}",
                        "userPrompt": "{{message}}",
                        "memoryEnabled": true,
                        "memoryWindowSize": 4
                      }
                    }
                  ],
                  "edges": [
                    {"id": "e1", "from": "assign_1", "to": "llm_1"}
                  ]
                }
                """;

        // Turn 1
        var state1 = convService.load("ext:wf_chat_1", "wf_chat_1", "conv_demo_1");
        Map<String, Object> req1 = new LinkedHashMap<>();
        req1.put("message", "我喜欢深色主题");
        convService.applyToContext(req1, state1);
        RuntimeGraphSpecExecutionResult res1 = executor.execute(graphJson, req1);
        assertTrue(res1.success(), "Turn 1 should succeed: " + res1.answer());
        Map<String, Object> convVars1 = RuntimeWorkflowConversationService.extractConversationVariables(res1, req1);
        assertEquals(1.0, ((Number) convVars1.get("turnCount")).doubleValue(), 1e-6);
        assertEquals("我喜欢深色主题", convVars1.get("lastUserMsg"));
        convService.recordTurn("ext:wf_chat_1", "wf_chat_1", "conv_demo_1", convVars1, "我喜欢深色主题", res1.answer());

        // Turn 2
        var state2 = convService.load("ext:wf_chat_1", "wf_chat_1", "conv_demo_1");
        assertEquals(1, state2.turnCount());
        assertEquals(2, state2.messages().size());
        Map<String, Object> req2 = new LinkedHashMap<>();
        req2.put("message", "我刚才喜欢什么？");
        convService.applyToContext(req2, state2);
        RuntimeGraphSpecExecutionResult res2 = executor.execute(graphJson, req2);
        assertTrue(res2.success(), "Turn 2 should succeed: " + res2.answer());
        Map<String, Object> convVars2 = RuntimeWorkflowConversationService.extractConversationVariables(res2, req2);
        assertEquals(2.0, ((Number) convVars2.get("turnCount")).doubleValue(), 1e-6);
        assertEquals("我刚才喜欢什么？", convVars2.get("lastUserMsg"));

        ArgumentCaptor<ModelChatRequest> chatCaptor = ArgumentCaptor.forClass(ModelChatRequest.class);
        verify(modelClient, times(2)).chat(chatCaptor.capture());
        ModelChatRequest secondCall = chatCaptor.getAllValues().get(1);
        // Expected messages on turn 2: system + turn1 user + turn1 assistant + turn2 user
        assertEquals(4, secondCall.getMessages().size());
        assertEquals("system", secondCall.getMessages().get(0).getRole());
        assertTrue(secondCall.getMessages().get(0).getContent().contains("当前轮次=2"));
        assertEquals("user", secondCall.getMessages().get(1).getRole());
        assertEquals("我喜欢深色主题", secondCall.getMessages().get(1).getContent());
        assertEquals("assistant", secondCall.getMessages().get(2).getRole());
        assertEquals("已记住你喜欢深色主题", secondCall.getMessages().get(2).getContent());
        assertEquals("user", secondCall.getMessages().get(3).getRole());
        assertEquals("我刚才喜欢什么？", secondCall.getMessages().get(3).getContent());
    }

    @Test
    void failingDatabaseMapperWarnsOnceAndPreservesMultiTurnFallbackState() {
        ObjectMapper objectMapper = new ObjectMapper();
        RuntimeWorkflowConversationMapper failingMapper = mock(RuntimeWorkflowConversationMapper.class);
        RuntimeException missingTable = new org.springframework.dao.InvalidDataAccessResourceUsageException(
                "Table 'reach_ai.runtime_workflow_conversation' doesn't exist");
        when(failingMapper.findByKey(anyString(), anyString(), anyString())).thenThrow(missingTable);
        when(failingMapper.deleteExpired(any())).thenThrow(missingTable);

        RuntimeWorkflowConversationService convService = new RuntimeWorkflowConversationService(failingMapper, objectMapper);
        assertFalse(convService.hasLoggedDbFallbackWarning());

        convService.recordTurn("ext:wf_1", "wf_1", "conv_fallback_1", Map.of("step", 1), "你好", "你好，请问需要什么帮助？");
        assertTrue(convService.hasLoggedDbFallbackWarning());
        assertEquals(1, convService.fallbackSize());

        RuntimeWorkflowConversationService.ConversationState loaded = convService.load("ext:wf_1", "wf_1", "conv_fallback_1");
        assertEquals(1, loaded.turnCount());
        assertEquals(1, loaded.variables().get("step"));
        assertEquals(2, loaded.messages().size());
    }
}
