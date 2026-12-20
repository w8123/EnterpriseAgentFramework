package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeDocumentParseClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient;
import org.springframework.util.StringUtils;

/**
 * Adapts Knowledge Feign clients into execution-kernel port interfaces for binary document parsing
 * and workflow-scoped file resolution.
 */
final class RuntimeKnowledgeClientAdapters {

    private RuntimeKnowledgeClientAdapters() {
    }

    static RuntimeDocumentExtractSupport.BinaryDocumentParser toBinaryDocumentParser(
            RuntimeKnowledgeDocumentParseClient parseClient) {
        if (parseClient == null) {
            return null;
        }
        return (fileName, mimeType, base64) -> {
            RuntimeKnowledgeDocumentParseClient.EphemeralParseResult response;
            try {
                response = parseClient.parseEphemeral(
                        RuntimeKnowledgeDocumentParseClient.EphemeralParseRequest.builder()
                                .fileName(fileName)
                                .contentType(mimeType)
                                .base64(base64)
                                .build());
            } catch (RuntimeDocumentExtractSupport.DocumentExtractException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new RuntimeDocumentExtractSupport.DocumentExtractException(
                        "RUNTIME_GRAPH_DOCUMENT_EXTRACT_UPSTREAM_FAILED",
                        "调用知识库文档解析服务失败：" + ex.getMessage(),
                        true);
            }
            if (response == null) {
                throw new RuntimeDocumentExtractSupport.DocumentExtractException(
                        "RUNTIME_GRAPH_DOCUMENT_EXTRACT_UPSTREAM_FAILED",
                        "知识库文档解析服务返回空响应",
                        true);
            }
            int respCode = response.getCode();
            if ((respCode != 200 && respCode != 0) || response.getData() == null) {
                String msg = StringUtils.hasText(response.getMessage())
                        ? response.getMessage()
                        : "知识库文档解析服务返回异常";
                if (respCode == 5031 || msg.contains("DOCLING_DISABLED")) {
                    throw new RuntimeDocumentExtractSupport.DocumentExtractException(
                            "RUNTIME_GRAPH_DOCUMENT_EXTRACT_PROVIDER_DISABLED",
                            "文档解析服务未启用：" + msg,
                            false);
                }
                if (respCode == 5032
                        || msg.contains("DOCLING_TIMEOUT") || msg.contains("DOCLING_UNAVAILABLE")) {
                    throw new RuntimeDocumentExtractSupport.DocumentExtractException(
                            "RUNTIME_GRAPH_DOCUMENT_EXTRACT_UPSTREAM_FAILED",
                            "文档解析上游服务异常：" + msg,
                            true);
                }
                throw new RuntimeDocumentExtractSupport.DocumentExtractException(
                        "RUNTIME_GRAPH_DOCUMENT_EXTRACT_INVALID",
                        "文档解析失败：" + msg,
                        false);
            }
            return new RuntimeDocumentExtractSupport.ParsedBinary(
                    response.getData().getNormalizedText(),
                    response.getData().getMarkdown());
        };
    }

    static RuntimeWorkflowFileResolver toWorkflowFileResolver(
            RuntimeKnowledgeWorkflowFileClient fileClient) {
        if (fileClient == null) {
            return null;
        }
        return (workflowId, fileRef) -> {
            String fileId = fileRef == null ? "" : fileRef.trim();
            if (fileId.startsWith(RuntimeWorkflowFileResolver.FILE_REF_PREFIX)) {
                fileId = fileId.substring(RuntimeWorkflowFileResolver.FILE_REF_PREFIX.length());
            }
            RuntimeKnowledgeWorkflowFileClient.ResolveResult response;
            try {
                response = fileClient.resolve(workflowId, fileId);
            } catch (Exception ex) {
                throw new IllegalArgumentException("读取临时文件服务失败：" + ex.getMessage());
            }
            if (response == null || response.getCode() != 200 || response.getData() == null) {
                String msg = response != null && StringUtils.hasText(response.getMessage())
                        ? response.getMessage()
                        : "临时文件不可用或已过期";
                throw new IllegalArgumentException("读取临时文件失败：" + msg);
            }
            var data = response.getData();
            return new RuntimeWorkflowFileResolver.ResolvedWorkflowFile(
                    data.getFileId(), data.getFileName(), data.getContentType(), data.getBase64(), data.getDataUri());
        };
    }
}
