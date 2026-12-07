package com.enterprise.ai.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnowledgeMetadataFilterTest {

    @Test
    void supportsAndOrLogicAcrossOperatorsAndCaseInsensitiveFileType() {
        Map<String, String> attrs = Map.of(
                "fileName", "2026-财务报销制度.pdf",
                "fileType", "PDF",
                "elementType", "TABLE",
                "sectionPath", "费用标准/差旅住宿");

        assertTrue(KnowledgeMetadataFilter.matchesAll(
                List.of(
                        new KnowledgeMetadataFilter("fileType", "equals", "pdf"),
                        new KnowledgeMetadataFilter("fileName", "contains", "报销"),
                        new KnowledgeMetadataFilter("sectionPath", "starts_with", "费用标准")),
                "AND",
                attrs));

        assertFalse(KnowledgeMetadataFilter.matchesAll(
                List.of(
                        new KnowledgeMetadataFilter("fileType", "equals", "pdf"),
                        new KnowledgeMetadataFilter("elementType", "equals", "PARAGRAPH")),
                "AND",
                attrs));

        assertTrue(KnowledgeMetadataFilter.matchesAll(
                List.of(
                        new KnowledgeMetadataFilter("fileType", "in", "docx, pdf, xlsx"),
                        new KnowledgeMetadataFilter("elementType", "equals", "PARAGRAPH")),
                "OR",
                attrs));

        assertTrue(KnowledgeMetadataFilter.matchesAll(
                List.of(
                        new KnowledgeMetadataFilter("fileName", "not_contains", "草稿"),
                        new KnowledgeMetadataFilter("fileType", "not_equals", "txt")),
                "AND",
                attrs));
    }
}
