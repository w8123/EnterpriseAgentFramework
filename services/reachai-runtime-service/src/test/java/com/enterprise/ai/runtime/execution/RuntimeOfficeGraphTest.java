package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeDocumentParseClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWriteClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.sandbox.OfficeReports;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeOfficeGraphTest {

    @TempDir Path tempDir;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private RuntimeGraphSpecExecutor executor;
    private OfficeWorkspaceStore store;

    @BeforeEach
    void setUp() {
        executor = new RuntimeGraphSpecExecutor(objectMapper, mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class), mock(RuntimeControlCatalogClient.class), null, null, null);
        store = new OfficeWorkspaceStore(objectMapper, tempDir.toString(), "local", java.util.Optional.empty());
        executor.setOfficeWorkspaceStore(store);
    }

    private String fileOutputGraph(String answerTemplate) {
        return """
                {"schemaVersion":2,"entryNodeId":"export","exitNodeIds":["answer"],
                 "nodes":[{"id":"export","type":"FILE_OUTPUT","config":{"fileName":"orders.xlsx","sourceExpression":"params.rows","outputAlias":"report"}},
                          {"id":"answer","type":"ANSWER","config":{"template":"%s"}}],
                 "edges":[{"from":"export","to":"answer","condition":"always"}]}
                """.formatted(answerTemplate);
    }

    /** Emulate the worker's live delivery scope. The real lease, receipt and revalidation path is
     * exercised by RuntimeAutomationDeliveryTest; these fixtures test the GraphSpec outputs. */
    private RuntimeGraphSpecExecutionResult scheduled(String graph, Map<String, Object> input,
                                                       WorkflowExecutionIdentity identity) {
        return OfficeReports.during(identity, (recipient, file, skill, runId) -> {
            assertEquals(OfficeReports.scope(identity), recipient);
            assertEquals("workflow", skill);
            return store.publish(recipient, List.of(file), skill, runId, List.of()).get(0);
        }, () -> executor.execute(graph, input, identity));
    }

    @Test
    void employeeIdentityAloneCannotPublishAfterTheDeliveryScopeEnds() {
        var identity = WorkflowExecutionIdentity.fromAutomationEmployee("tenant", 1L, "erp", "user", List.of());
        var graph = fileOutputGraph("{{report.name}}");
        Map<String, Object> input = Map.of("runId", "run-sched-expired", "projectCode", "erp",
                "params", Map.of("rows", List.of(Map.of("orderNo", "SO-1", "amount", 100))));
        assertFalse(executor.execute(graph, input, identity).success());
        assertTrue(store.list(OfficeReports.scope(identity)).isEmpty());
        assertTrue(scheduled(graph, input, identity).success());
        assertFalse(executor.execute(graph, input, identity).success());
        assertEquals(1, store.list(OfficeReports.scope(identity)).size());
    }

    @Test
    void untrustedIdentityCannotPublishFileOutput() {
        Map<String, Object> request = Map.of("runId", "run-untrusted", "projectCode", "erp",
                "params", Map.of("rows", List.of(Map.of("orderNo", "SO-1", "amount", 100))));
        RuntimeGraphSpecExecutionResult result = executor.execute(
                fileOutputGraph("{{report.name}}"), request, WorkflowExecutionIdentity.untrustedDebug());
        assertFalse(result.success());
        assertTrue(store.list(OfficeReports.scope(WorkflowExecutionIdentity.fromEmbedSession("tenant", 1L, "erp", "user"))).isEmpty());
    }

    @Test
    void scheduledReportPublishesStructuredOutputIntoOfficeScope() {
        WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromAutomationEmployee("tenant", 1L, "erp", "user", List.of());
        List<Map<String, Object>> rows = List.of(
                Map.of("orderNo", "SO-1001", "amount", 1200), Map.of("orderNo", "SO-1002", "amount", 850));
        String template = "{{report.name}}|{{report.id}}|{{report.kind}}|{{report.version}}|{{report.size}}|{{report.text}}";
        RuntimeGraphSpecExecutionResult result = scheduled(fileOutputGraph(template),
                Map.of("runId", "run-sched-1", "projectCode", "erp", "params", Map.of("rows", rows)), identity);
        assertTrue(result.success(), result::answer);
        List<OfficeWorkspaceStore.Artifact> artifacts = store.list(OfficeReports.scope(identity));
        assertEquals(1, artifacts.size());
        OfficeWorkspaceStore.Artifact artifact = artifacts.get(0);
        assertEquals("orders.xlsx", artifact.name());
        assertEquals(1, artifact.version());
        assertTrue(artifact.size() > 0);
        String[] parts = result.answer().split("\\|", 6);
        assertEquals(6, parts.length, result::answer);
        assertEquals(List.of("orders.xlsx", artifact.id(), artifact.kind(), "1", String.valueOf(artifact.size())),
                List.of(parts[0], parts[1], parts[2], parts[3], parts[4]));
        assertFalse(parts[5].isBlank());
    }

    @Test
    void fileInputResolvesReachAiFileViaWorkflowFileClient() {
        WorkflowExecutionIdentity seedIdentity = WorkflowExecutionIdentity.fromEmbedSession("tenant", 1L, "erp", "seed");
        RuntimeGraphSpecExecutionResult seedResult = executor.execute(fileOutputGraph("{{report.name}}"),
                Map.of("runId", "run-seed", "projectCode", "erp",
                        "params", Map.of("rows", List.of(Map.of("orderNo", "SO-2001", "amount", 500)))), seedIdentity);
        assertTrue(seedResult.success(), seedResult::answer);
        assertEquals("orders.xlsx", seedResult.answer());
        OfficeWorkspaceStore.Scope seedScope = OfficeReports.scope(seedIdentity);
        String xlsxBase64 = store.download(seedScope, store.list(seedScope).get(0).id()).contentBase64();
        byte[] xlsxBytes = Base64.getDecoder().decode(xlsxBase64);
        RuntimeKnowledgeWorkflowFileClient fileClient = mock(RuntimeKnowledgeWorkflowFileClient.class);
        String fileId = "wff_0123456789abcdef0123456789abcdef";
        String mimeType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        when(fileClient.resolve(any(), eq(fileId))).thenReturn(new RuntimeKnowledgeWorkflowFileClient.ResolveResult(
                200, "ok", new RuntimeKnowledgeWorkflowFileClient.ResolvedFileData(fileId, "orders.xlsx",
                mimeType, (long) xlsxBytes.length, xlsxBase64, "data:" + mimeType + ";base64," + xlsxBase64)));
        executor.setKnowledgeWorkflowFileClient(fileClient);
        var parser = mock(RuntimeKnowledgeDocumentParseClient.class);
        when(parser.parseEphemeral(any())).thenReturn(new RuntimeKnowledgeDocumentParseClient.EphemeralParseResult(
                200, "ok", new RuntimeKnowledgeDocumentParseClient.EphemeralParseData(
                        "SO-2001 500", "", "XLSX", "test", 1)));
        executor.setKnowledgeDocumentParseClient(parser);
        String inputGraph = """
                {"schemaVersion":2,"entryNodeId":"input","exitNodeIds":["answer"],
                 "nodes":[{"id":"input","type":"FILE_INPUT","config":{"sourceExpression":"params.file"}},
                          {"id":"answer","type":"ANSWER","config":{"template":"{{ lastOutput }}"}}],
                 "edges":[{"from":"input","to":"answer","condition":"always"}]}
                """;
        WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromEmbedSession("tenant", 1L, "erp", "user");
        RuntimeGraphSpecExecutionResult inputResult = executor.execute(inputGraph,
                Map.of("workflowId", "wf_files_1", "projectCode", "erp",
                        "params", Map.of("file", "reachai-file://" + fileId)), identity);
        assertTrue(inputResult.success(), inputResult::answer);
        verify(fileClient).resolve(any(), eq(fileId));
        verify(parser).parseEphemeral(any());
        assertTrue(inputResult.answer().contains("SO-2001"), inputResult::answer);
    }

    @Test
    void scheduledReportArchivesItsTextThroughKnowledgeWrite() {
        var client = mock(RuntimeKnowledgeWriteClient.class);
        var sent = org.mockito.ArgumentCaptor.forClass(RuntimeKnowledgeWriteClient.WriteTextRequest.class);
        when(client.writeText(sent.capture())).thenReturn(new RuntimeKnowledgeWriteClient.WriteResult(
                200, "success", Map.of("fileId", "wf-1", "chunkCount", 1)));
        executor.setKnowledgeWriteClient(client);
        String graph = """
                {"schemaVersion":2,"entryNodeId":"export","exitNodeIds":["answer"],
                 "nodes":[{"id":"export","type":"FILE_OUTPUT","config":{"fileName":"report.txt","sourceExpression":"params.summary","outputAlias":"report"}},
                          {"id":"archive","type":"KNOWLEDGE_WRITE","config":{"knowledgeBaseCode":"faq","titleExpression":"{{ var.report.name }}","contentExpression":"{{ var.report.text }}","outputAlias":"saved"}},
                          {"id":"answer","type":"ANSWER","config":{"template":"{{ var.saved.written }}"}}],
                 "edges":[{"from":"export","to":"archive","condition":"always"},{"from":"archive","to":"answer","condition":"always"}]}
                """;
        var result = scheduled(graph, Map.of("projectCode", "erp", "runId", "run-weekly",
                "params", Map.of("summary", "本周销售额 1200 元")),
                WorkflowExecutionIdentity.fromAutomationEmployee("tenant", 1L, "erp", "user", List.of()));
        assertTrue(result.success(), result::answer);
        assertEquals("true", result.answer());
        assertEquals("erp", sent.getValue().projectCode());
        assertEquals("report.txt", sent.getValue().title());
        assertEquals("本周销售额 1200 元", sent.getValue().text());
        assertEquals(64, sent.getValue().idempotencyKey().length());
    }
}
