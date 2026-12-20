package com.enterprise.ai.runtime.client.knowledge;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * Runtime → Knowledge ephemeral document parsing contract for DOCUMENT_EXTRACT binary documents
 * (PDF / DOCX / XLSX / PPTX / images via Knowledge's Docling / JavaFast router).
 */
@FeignClient(
        name = "reachai-knowledge-document-parse",
        url = "${services.knowledge-service.url:http://localhost:18602}",
        configuration = RuntimeKnowledgeDocumentParseAuthFeignConfig.class
)
public interface RuntimeKnowledgeDocumentParseClient {

    // The configured service URL is the origin; Knowledge owns servlet context /ai.
    @PostMapping("/ai/internal/knowledge/documents/parse-ephemeral")
    EphemeralParseResult parseEphemeral(@RequestBody EphemeralParseRequest request);

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    class EphemeralParseRequest {
        private String fileName;
        private String contentType;
        private String base64;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class EphemeralParseResult {
        private int code;
        private String message;
        private EphemeralParseData data;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    class EphemeralParseData {
        private String normalizedText;
        private String markdown;
        private String format;
        private String providerType;
        private Integer elementCount;
    }
}
