package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeDocumentParseClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeKnowledgeClientAdaptersTest {

    @Test
    void adaptsBinaryDocumentParserResponsesAndErrors() {
        assertNull(RuntimeKnowledgeClientAdapters.toBinaryDocumentParser(null));

        RuntimeKnowledgeDocumentParseClient okClient = req -> new RuntimeKnowledgeDocumentParseClient.EphemeralParseResult(
                200, "ok", new RuntimeKnowledgeDocumentParseClient.EphemeralParseData("norm", "md", "pdf", "docling", 1));
        RuntimeDocumentExtractSupport.ParsedBinary parsed =
                RuntimeKnowledgeClientAdapters.toBinaryDocumentParser(okClient).parse("a.pdf", "application/pdf", "ZGF0YQ==");
        assertEquals("norm", parsed.text());
        assertEquals("md", parsed.markdown());
        for (int unsupported : java.util.List.of(0, 400)) {
            RuntimeKnowledgeDocumentParseClient invalid = req -> new RuntimeKnowledgeDocumentParseClient.EphemeralParseResult(
                    unsupported, "DOCLING_TIMEOUT", new RuntimeKnowledgeDocumentParseClient.EphemeralParseData(
                            "never", "never", "pdf", "docling", 1));
            var error = assertThrows(RuntimeDocumentExtractSupport.DocumentExtractException.class,
                    () -> RuntimeKnowledgeClientAdapters.toBinaryDocumentParser(invalid).parse("a.pdf", "application/pdf", "ZGF0YQ=="));
            assertEquals("RUNTIME_GRAPH_DOCUMENT_EXTRACT_INVALID", error.code());
        }

        RuntimeKnowledgeDocumentParseClient disabledClient = req ->
                new RuntimeKnowledgeDocumentParseClient.EphemeralParseResult(5031, "DOCLING_DISABLED", null);
        var disabledEx = assertThrows(RuntimeDocumentExtractSupport.DocumentExtractException.class,
                () -> RuntimeKnowledgeClientAdapters.toBinaryDocumentParser(disabledClient).parse("a.pdf", "application/pdf", "ZGF0YQ=="));
        assertEquals("RUNTIME_GRAPH_DOCUMENT_EXTRACT_PROVIDER_DISABLED", disabledEx.code());
        assertFalse(disabledEx.retryable());

        RuntimeKnowledgeDocumentParseClient timeoutClient = req ->
                new RuntimeKnowledgeDocumentParseClient.EphemeralParseResult(5032, "DOCLING_TIMEOUT", null);
        var timeoutEx = assertThrows(RuntimeDocumentExtractSupport.DocumentExtractException.class,
                () -> RuntimeKnowledgeClientAdapters.toBinaryDocumentParser(timeoutClient).parse("a.pdf", "application/pdf", "ZGF0YQ=="));
        assertEquals("RUNTIME_GRAPH_DOCUMENT_EXTRACT_UPSTREAM_FAILED", timeoutEx.code());
        assertTrue(timeoutEx.retryable());

        RuntimeKnowledgeDocumentParseClient badClient = req ->
                new RuntimeKnowledgeDocumentParseClient.EphemeralParseResult(400, "corrupt file", null);
        var badEx = assertThrows(RuntimeDocumentExtractSupport.DocumentExtractException.class,
                () -> RuntimeKnowledgeClientAdapters.toBinaryDocumentParser(badClient).parse("a.pdf", "application/pdf", "ZGF0YQ=="));
        assertEquals("RUNTIME_GRAPH_DOCUMENT_EXTRACT_INVALID", badEx.code());
        assertFalse(badEx.retryable());
    }

    @Test
    void adaptsWorkflowFileResolverAndStripsPrefix() {
        assertNull(RuntimeKnowledgeClientAdapters.toWorkflowFileResolver(null));

        RuntimeKnowledgeWorkflowFileClient client = (workflowId, fileId) -> {
            assertEquals("wf-1", workflowId);
            assertEquals("file-123", fileId);
            return new RuntimeKnowledgeWorkflowFileClient.ResolveResult(
                    200, "ok", new RuntimeKnowledgeWorkflowFileClient.ResolvedFileData(
                            "file-123", "doc.txt", "text/plain", 4L, "ZGF0YQ==", "data:text/plain;base64,ZGF0YQ=="));
        };
        RuntimeWorkflowFileResolver resolver = RuntimeKnowledgeClientAdapters.toWorkflowFileResolver(client);
        assertNotNull(resolver);
        RuntimeWorkflowFileResolver.ResolvedWorkflowFile resolved =
                resolver.resolve("wf-1", RuntimeWorkflowFileResolver.FILE_REF_PREFIX + "file-123");
        assertEquals("file-123", resolved.fileId());
        assertEquals("doc.txt", resolved.fileName());

        RuntimeKnowledgeWorkflowFileClient missingClient = (wf, id) ->
                new RuntimeKnowledgeWorkflowFileClient.ResolveResult(404, "not found", null);
        assertThrows(IllegalArgumentException.class,
                () -> RuntimeKnowledgeClientAdapters.toWorkflowFileResolver(missingClient).resolve("wf-1", "file-404"));
    }
}
