package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService;
import com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshot;
import com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshotQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeWorkflowPhaseThreeUpgradeTest {
    @org.junit.jupiter.api.extension.RegisterExtension
    final com.enterprise.ai.runtime.workflow.WorkflowPersistenceFixture persistence =
            new com.enterprise.ai.runtime.workflow.WorkflowPersistenceFixture();


    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void llmNodeAttachesResolvedVisionUrlsAndBase64FileObjects() {
        List<ModelChatRequest> captured = new ArrayList<>();
        RuntimeModelServiceClient modelClient = request -> {
            captured.add(request);
            return new ModelChatResult(200, "ok",
                    new ModelChatData("识别成功：发票 INV-8821", "gpt-4o", "openai", null, null, null, "stop"));
        };
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper,
                modelClient,
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);

        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "vision_llm",
                  "exitNodeIds": ["vision_llm"],
                  "nodes": [
                    {
                      "id": "vision_llm",
                      "type": "LLM",
                      "config": {
                        "modelInstanceId": "vlm-1",
                        "messages":[{"role":"user","content":"请识别发票信息"}],
                        "visionEnabled": true,
                        "visionInputs": ["params.photoUrl", "params.attachment"]
                      }
                    }
                  ],
                  "edges": []
                }
                """;
        Map<String, Object> inputs = Map.of(
                "params", Map.of(
                        "photoUrl", "https://cdn.example.com/inv.jpg",
                        "attachment", Map.of("mimeType", "image/png", "base64", "iVBORw0KGgo=")));

        RuntimeGraphSpecExecutionResult result = executor.execute(graph, inputs);
        assertTrue(result.success(), result.answer());
        assertEquals(1, captured.size());
        ModelChatRequest.ChatMessage userMsg = captured.get(0).getMessages().stream()
                .filter(m -> "user".equals(m.getRole())).findFirst().orElseThrow();
        assertEquals(List.of("https://cdn.example.com/inv.jpg", "data:image/png;base64,iVBORw0KGgo="),
                userMsg.getImageUrls());
        assertEquals(2, result.metadata().get("visionImageCount"));
    }

    @Test
    void documentExtractNormalizesHtmlCsvAndBase64AndFeedsDownstreamNodes() {
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper,
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);

        String htmlGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "extract_doc",
                  "exitNodeIds": ["reply"],
                  "nodes": [
                    {
                      "id": "extract_doc",
                      "type": "DOCUMENT_EXTRACT",
                      "config": {
                        "sourceExpression": "params.htmlDoc",
                        "format": "markdown",
                        "fields": [
                          {"name": "invoiceNo", "type": "string", "source": "INV-([0-9]+)"},
                          {"name": "amount", "type": "number", "source": "总计[:：]\\\\s*([0-9.,]+)"}
                        ]
                      }
                    },
                    {
                      "id": "reply",
                      "type": "ANSWER",
                      "config": {
                        "template": "发票={{ nodeOutput.extract_doc.invoiceNo }}, 金额={{ nodeOutput.extract_doc.amount }}"
                      }
                    }
                  ],
                  "edges": [{"from": "extract_doc", "to": "reply", "condition": "always"}]
                }
                """;
        RuntimeGraphSpecExecutionResult htmlResult = executor.execute(htmlGraph, Map.of(
                "params", Map.of("htmlDoc", "<h1>报销单</h1><p>编号：INV-9042</p><p>总计：1,280.50</p>")));
        assertTrue(htmlResult.success(), htmlResult.answer());
        assertEquals("发票=9042, 金额=1280.5", htmlResult.answer());

        String csvBase64 = Base64.getEncoder().encodeToString("sku,qty\nA-1,5\nB-2,9".getBytes(StandardCharsets.UTF_8));
        String csvGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "csv_doc",
                  "exitNodeIds": ["csv_doc"],
                  "nodes": [
                    {
                      "id": "csv_doc",
                      "type": "DOCUMENT_EXTRACT",
                      "config": {
                        "sourceExpression": "params.file",
                        "format": "json",
                        "fields": [
                          {"name": "firstSku", "type": "string", "source": "0.sku"},
                          {"name": "secondQty", "type": "number", "source": "1.qty"}
                        ]
                      }
                    }
                  ],
                  "edges": []
                }
                """;
        RuntimeGraphSpecExecutionResult csvResult = executor.execute(csvGraph, Map.of(
                "params", Map.of("file", "data:text/csv;base64," + csvBase64)));
        assertTrue(csvResult.success(), csvResult.answer());
        @SuppressWarnings("unchecked")
        Map<String, Object> structured = (Map<String, Object>) csvResult.metadata().get("structuredOutput");
        assertEquals("A-1", structured.get("firstSku"));
        assertEquals(9L, structured.get("secondQty"));
        assertTrue(structured.get("data") instanceof List<?>);

        RuntimeGraphSpecExecutionResult rejectedBinary = executor.execute(csvGraph, Map.of(
                "params", Map.of("file", "data:application/octet-stream;base64,AAAA")));
        assertFalse(rejectedBinary.success());
        assertEquals("RUNTIME_GRAPH_DOCUMENT_EXTRACT_INVALID", rejectedBinary.code());
    }

    @Test
    void projectWorkflowExecutionSupportsIdempotencyDeduplicationConflictAndBusinessKey() {
        RuntimeWorkflowDefinitionMapper wfMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper verMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimePublishedWorkflowSnapshotQuery snapshotQuery = mock(RuntimePublishedWorkflowSnapshotQuery.class);
        RuntimeWorkflowInteractionSessionService sessionService = mock(RuntimeWorkflowInteractionSessionService.class);
        RuntimeInteractionResumeService resumeService = mock(RuntimeInteractionResumeService.class);

        RuntimeWorkflowDefinitionEntity wf = new RuntimeWorkflowDefinitionEntity();
        wf.setId("wf-idem");
        wf.setProjectId(10L);
        wf.setProjectCode("erp");
        wf.setKeySlug("refund-flow");
        wf.setName("退款流");
        when(wfMapper.selectOne(any())).thenReturn(wf);

        RuntimeWorkflowVersionEntity ver = new RuntimeWorkflowVersionEntity();
        ver.setId(5L);
        ver.setWorkflowId("wf-idem");
        when(verMapper.listActive("wf-idem")).thenReturn(List.of(ver));

        String graphJson = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "ans",
                  "exitNodeIds": ["ans"],
                  "nodes": [
                    {"id": "ans", "type": "ANSWER", "config": {"template": "bk={{ sys.businessKey }},order={{ params.orderId }}"}}
                  ],
                  "edges": []
                }
                """;
        RuntimePublishedWorkflowSnapshot snapshot = new RuntimePublishedWorkflowSnapshot(
                "wf-idem", 5L, graphJson, "STANDARD", 10L, "erp", null, null, null);
        when(snapshotQuery.resolve("wf-idem", 5L)).thenReturn(snapshot);

        RuntimeGraphSpecExecutor countingExecutor = spy(new RuntimeGraphSpecExecutor(
                objectMapper,
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null));

        RuntimeProjectWorkflowExecutionService service = new RuntimeProjectWorkflowExecutionService(
                wfMapper, verMapper, snapshotQuery, countingExecutor, sessionService, resumeService, objectMapper,
                persistence.executionStore(objectMapper),
                new com.enterprise.ai.runtime.workflow.RuntimeWorkflowWebhookDispatcher(objectMapper),
                new com.enterprise.ai.runtime.workflow.RuntimeWorkflowOtelTraceExporter(objectMapper, "", ""));

        var req1 = new RuntimeProjectWorkflowExecutionService.RunRequest(
                10L, "erp", "refund-flow", null, null, null,
                Map.of("orderId", "ORD-77"), 30_000L, "u1", "idem-001", "BIZ-ORD-77", null, null, null, null, null, null);
        var res1 = service.run(req1);
        assertTrue(res1.success(), res1::code);
        assertEquals("bk=BIZ-ORD-77,order=ORD-77", res1.answer());
        assertEquals("idem-001", res1.idempotencyKey());
        assertEquals("BIZ-ORD-77", res1.businessKey());

        // Same idempotencyKey + same inputs deduplicates without re-executing!
        var res2 = service.run(req1);
        assertEquals(res1.executionId(), res2.executionId());

        // Same idempotencyKey + different inputs triggers 409 conflict!
        var conflicting = new RuntimeProjectWorkflowExecutionService.RunRequest(
                10L, "erp", "refund-flow", null, null, null,
                Map.of("orderId", "ORD-88"), 30_000L, "u1", "idem-001", "BIZ-ORD-88", null, null, null, null, null, null);
        var conflictEx = assertThrows(RuntimeProjectWorkflowExecutionService.ExecutionException.class,
                () -> service.run(conflicting));
        assertEquals(409, conflictEx.status());
        assertEquals("WORKFLOW_IDEMPOTENCY_CONFLICT", conflictEx.code());
        verify(countingExecutor).execute(eq(graphJson), any(), any(), any(), any(), any(), any());
        assertNotNull(res1.traceId());
    }
}
