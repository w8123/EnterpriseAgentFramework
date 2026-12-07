package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeDocumentParseClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeDocumentExtractBinaryTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void extractsBinaryPdfDataUriAndHttpBinaryMapViaParser() {
        RuntimeDocumentExtractSupport support = new RuntimeDocumentExtractSupport(objectMapper);
        support.setBinaryDocumentParser((fileName, mimeType, base64) -> new RuntimeDocumentExtractSupport.ParsedBinary(
                "Invoice No: INV-2026-09\nTotal: 1580",
                "# Invoice\n\n- Invoice No: INV-2026-09\n- Total: **1580**"));

        String pdfBase64 = Base64.getEncoder().encodeToString("%PDF-1.7 fake".getBytes(StandardCharsets.UTF_8));
        String dataUri = "data:application/pdf;base64," + pdfBase64;

        RuntimeDocumentExtractSupport.ExtractedDocument extractedMd = support.extract(
                dataUri,
                "markdown",
                List.of(Map.of("name", "invoiceNo", "type", "string", "source", "/(INV-\\d+-\\d+)/")));

        assertTrue(extractedMd.answer().contains("# Invoice"));
        @SuppressWarnings("unchecked")
        Map<String, Object> fields = (Map<String, Object>) extractedMd.structuredOutput().get("fields");
        assertEquals("INV-2026-09", fields.get("invoiceNo"));

        // Direct output map from HTTP_REQUEST binary download
        Map<String, Object> httpBinaryOutput = new LinkedHashMap<>();
        httpBinaryOutput.put("statusCode", 200);
        httpBinaryOutput.put("body", "[binary application/pdf, 13 bytes]");
        httpBinaryOutput.put("isBinary", true);
        httpBinaryOutput.put("mimeType", "application/pdf");
        httpBinaryOutput.put("base64", pdfBase64);
        httpBinaryOutput.put("dataUri", dataUri);

        RuntimeDocumentExtractSupport.ExtractedDocument extractedFromHttp = support.extract(
                httpBinaryOutput, "text", List.of());
        assertTrue(extractedFromHttp.answer().contains("Invoice No: INV-2026-09"));
    }

    @Test
    void failsClosedWhenBinaryParserIsNotConfigured() {
        RuntimeDocumentExtractSupport support = new RuntimeDocumentExtractSupport(objectMapper);
        String pdfBase64 = Base64.getEncoder().encodeToString("%PDF-1.7".getBytes(StandardCharsets.UTF_8));
        IllegalArgumentException ex = assertThrows(
                IllegalArgumentException.class,
                () -> support.extract("data:application/pdf;base64," + pdfBase64, "text", List.of()));
        assertTrue(ex.getMessage().contains("application/pdf"));
    }

    @Test
    void graphExecutorDelegatesBinaryDocumentExtractToKnowledgeParseClient() throws Exception {
        RuntimeKnowledgeDocumentParseClient parseClient = mock(RuntimeKnowledgeDocumentParseClient.class);
        when(parseClient.parseEphemeral(any())).thenReturn(new RuntimeKnowledgeDocumentParseClient.EphemeralParseResult(
                200,
                "ok",
                new RuntimeKnowledgeDocumentParseClient.EphemeralParseData(
                        "甲方：星辰科技\n金额：98000元",
                        "## 合同摘要\n甲方：星辰科技",
                        "DOCX",
                        "DOCLING",
                        2)));

        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, null, null, null, null, null, null, null);
        executor.setKnowledgeDocumentParseClient(parseClient);

        String docxBase64 = Base64.getEncoder().encodeToString("PK-docx-bytes".getBytes(StandardCharsets.UTF_8));
        String graphJson = objectMapper.writeValueAsString(Map.of(
                "entryNodeId", "start",
                "exitNodeIds", List.of("extract"),
                "nodes", List.of(
                        Map.of("id", "start", "type", "USER_INPUT", "config", Map.of(
                                "outputAlias", "params",
                                "fields", List.of(Map.of("name", "contract", "type", "file", "required", true)))),
                        Map.of("id", "extract", "type", "DOCUMENT_EXTRACT", "config", Map.of(
                                "documentExtractConfig", Map.of(
                                        "sourceExpression", "params.contract",
                                        "format", "markdown",
                                        "fields", List.of())))),
                "edges", List.of(Map.of("from", "start", "to", "extract"))));

        RuntimeGraphSpecExecutionResult result = executor.execute(graphJson, Map.of(
                "params", Map.of(
                        "contract",
                        "data:application/vnd.openxmlformats-officedocument.wordprocessingml.document;base64," + docxBase64)));

        assertTrue(result.success(), "Expected success, got: " + result.code() + " - " + result.answer());
        assertTrue(result.answer().contains("甲方：星辰科技"));

        ArgumentCaptor<RuntimeKnowledgeDocumentParseClient.EphemeralParseRequest> captor =
                ArgumentCaptor.forClass(RuntimeKnowledgeDocumentParseClient.EphemeralParseRequest.class);
        verify(parseClient).parseEphemeral(captor.capture());
        assertEquals("document.docx", captor.getValue().getFileName());
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", captor.getValue().getContentType());

        // When parser returns error, node fails cleanly instead of silently passing garbage
        when(parseClient.parseEphemeral(any())).thenReturn(new RuntimeKnowledgeDocumentParseClient.EphemeralParseResult(
                500, "Docling unavailable", null));
        RuntimeGraphSpecExecutionResult failed = executor.execute(graphJson, Map.of(
                "params", Map.of(
                        "contract",
                        "data:application/pdf;base64," + docxBase64)));
        assertFalse(failed.success());
        assertEquals("RUNTIME_GRAPH_DOCUMENT_EXTRACT_INVALID", failed.code());
        assertTrue(failed.answer().contains("Docling unavailable"));
    }

    @Test
    void resolvesReachAiFileRefThroughKnowledgeWorkflowFileClientAndDocling() throws Exception {
        var parseClient = mock(RuntimeKnowledgeDocumentParseClient.class);
        var fileClient = mock(com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient.class);
        String pdfBase64 = Base64.getEncoder().encodeToString("%PDF-1.7 big-file".getBytes(StandardCharsets.UTF_8));
        when(fileClient.resolve("wf_files_1", "wff_0123456789abcdef0123456789abcdef")).thenReturn(
                new com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient.ResolveResult(
                        200, "ok",
                        new com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient.ResolvedFileData(
                                "wff_0123456789abcdef0123456789abcdef",
                                "report.pdf",
                                "application/pdf",
                                17L,
                                pdfBase64,
                                "data:application/pdf;base64," + pdfBase64)));
        when(parseClient.parseEphemeral(any())).thenReturn(new RuntimeKnowledgeDocumentParseClient.EphemeralParseResult(
                200, "ok",
                new RuntimeKnowledgeDocumentParseClient.EphemeralParseData(
                        "年度营收 5.2 亿元", "# 财报\n年度营收 5.2 亿元", "PDF", "DOCLING", 1)));

        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, null, null, null, null, null, null, null);
        executor.setKnowledgeDocumentParseClient(parseClient);
        executor.setKnowledgeWorkflowFileClient(fileClient);

        String graphJson = objectMapper.writeValueAsString(Map.of(
                "entryNodeId", "extract",
                "exitNodeIds", List.of("extract"),
                "nodes", List.of(Map.of(
                        "id", "extract",
                        "type", "DOCUMENT_EXTRACT",
                        "config", Map.of("documentExtractConfig", Map.of(
                                "sourceExpression", "params.doc",
                                "format", "text",
                                "fields", List.of()))))));

        RuntimeGraphSpecExecutionResult result = executor.execute(graphJson, Map.of(
                "workflowId", "wf_files_1",
                "params", Map.of("doc", "reachai-file://wff_0123456789abcdef0123456789abcdef")));

        assertTrue(result.success(), "Expected fileRef extract success, got: " + result.code() + " - " + result.answer());
        assertTrue(result.answer().contains("年度营收 5.2 亿元"));
        verify(fileClient).resolve("wf_files_1", "wff_0123456789abcdef0123456789abcdef");
    }
}
