package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.contract.workspace.DocumentWorkspace;
import com.enterprise.ai.runtime.contract.workspace.DocumentWorkspaceResult;
import com.enterprise.ai.runtime.contract.workspace.WorkspaceComponent;
import com.enterprise.ai.runtime.contract.workspace.WorkspaceComponents;
import com.enterprise.ai.runtime.contract.workspace.WorkspaceContracts;
import com.enterprise.ai.runtime.contract.workspace.WorkspaceMode;
import com.enterprise.ai.runtime.contract.workspace.WorkspaceValidationException;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceContractValidationTest {

    @Test
    void parsesValidDocumentWorkspaceWithUtf16SurrogatePairsSelectionAndLayout() {
        // "甲😀乙丙丁": '甲'(0..1), '😀'(1..3), '乙'(3..4), '丙'(4..5), '丁'(5..6)
        String textWithEmoji = "甲😀乙丙丁";
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("type", "document");
        raw.put("documentId", "doc-contract-01");
        raw.put("revision", 7);
        raw.put("title", "采购框架协议");
        raw.put("mode", "suggest");
        raw.put("blocks", List.of(
                Map.of("id", "b-1", "kind", "heading", "text", "第一条 付款约定"),
                Map.of("id", "b-2", "kind", "paragraph", "text", textWithEmoji)));
        raw.put("selection", Map.of(
                "blockId", "b-2",
                "start", 1,
                "end", 4,
                "quote", "😀乙"));
        raw.put("layout", Map.of(
                "layoutId", "lay-1",
                "pages", 2,
                "blocks", List.of(
                        Map.of("blockId", "b-1", "page", 1, "x", 40, "y", 64.5, "width", 500, "height", 28),
                        Map.of("blockId", "b-2", "page", 2, "x", 40, "y", 100, "width", 500, "height", 42))));

        DocumentWorkspace ws = DocumentWorkspace.parse(raw);
        assertEquals("document", ws.type());
        assertEquals("doc-contract-01", ws.documentId());
        assertEquals(7L, ws.revision());
        assertEquals(WorkspaceMode.SUGGEST, ws.mode());
        assertEquals(2, ws.blocks().size());
        assertNotNull(ws.selection());
        assertEquals("😀乙", ws.selection().quote());
        assertNotNull(ws.layout());
        assertEquals(2, ws.layout().pages());

        // Splitting surrogate pair at offset 2 (middle of '😀') must fail
        WorkspaceValidationException splitErr = assertThrows(WorkspaceValidationException.class, () ->
                ws.validateSpan("b-2", 2, 4, textWithEmoji.substring(2, 4), false, "test"));
        assertEquals("WORKSPACE_RANGE_INVALID", splitErr.code());

        // Mismatched quote must fail
        WorkspaceValidationException quoteErr = assertThrows(WorkspaceValidationException.class, () ->
                ws.validateSpan("b-2", 3, 5, "乙丁", false, "test"));
        assertEquals("WORKSPACE_QUOTE_MISMATCH", quoteErr.code());

        // Out-of-bounds end offset must fail
        WorkspaceValidationException oobErr = assertThrows(WorkspaceValidationException.class, () ->
                ws.validateSpan("b-2", 0, 7, "甲😀乙丙丁!", false, "test"));
        assertEquals("WORKSPACE_RANGE_INVALID", oobErr.code());
    }

    @Test
    void rejectsMalformedOrUnsupportedWorkspaceInputsCleanlyInTryParse() {
        assertTrue(WorkspaceContracts.tryParseDocument(null).isEmpty());
        assertTrue(WorkspaceContracts.tryParseDocument("not-a-map").isEmpty());
        assertTrue(WorkspaceContracts.tryParseDocument(Map.of("type", "spreadsheet")).isEmpty());
        // Duplicate block IDs
        assertTrue(WorkspaceContracts.tryParseDocument(Map.of(
                "type", "document",
                "documentId", "d1",
                "revision", 1,
                "title", "T",
                "mode", "read",
                "blocks", List.of(
                        Map.of("id", "dup", "kind", "p", "text", "a"),
                        Map.of("id", "dup", "kind", "p", "text", "b")))).isEmpty());
        // Layout referencing unknown blockId or out-of-range page
        assertTrue(WorkspaceContracts.tryParseDocument(Map.of(
                "type", "document",
                "documentId", "d1",
                "revision", 1,
                "title", "T",
                "mode", "read",
                "blocks", List.of(Map.of("id", "b1", "kind", "p", "text", "a")),
                "layout", Map.of("layoutId", "l1", "pages", 1, "blocks", List.of(
                        Map.of("blockId", "b1", "page", 2, "x", 0, "y", 0, "width", 10, "height", 10))))).isEmpty());
        // Invalid mode
        assertThrows(WorkspaceValidationException.class, () -> WorkspaceMode.parse("admin"));
    }

    @Test
    void enforcesReadOnlyModeOnWorkspaceResultAndMutations() {
        DocumentWorkspace readWs = DocumentWorkspace.parse(Map.of(
                "type", "document",
                "documentId", "doc-ro",
                "revision", 3,
                "title", "只读制度",
                "mode", "read",
                "blocks", List.of(Map.of("id", "p1", "kind", "paragraph", "text", "严禁逾期付款。"))));

        WorkspaceValidationException suggestErr = assertThrows(WorkspaceValidationException.class, () ->
                DocumentWorkspaceResult.parseSuggestion(readWs, Map.of(
                        "blockId", "p1", "start", 0, "end", 2, "quote", "严禁",
                        "replacement", "不得", "reason", "措辞统一"), "suggestions[0]"));
        assertEquals("WORKSPACE_READ_ONLY", suggestErr.code());

        WorkspaceValidationException commentErr = assertThrows(WorkspaceValidationException.class, () ->
                DocumentWorkspaceResult.parseComment(readWs, Map.of(
                        "blockId", "p1", "start", 0, "end", 2, "quote", "严禁", "text", "注意"), "comments[0]"));
        assertEquals("WORKSPACE_READ_ONLY", commentErr.code());

        WorkspaceValidationException contentErr = assertThrows(WorkspaceValidationException.class, () ->
                DocumentWorkspaceResult.validated(readWs, List.of(), List.of(), List.of(), List.of(), null, "新全文"));
        assertEquals("WORKSPACE_READ_ONLY", contentErr.code());

        // Read-only workspace still permits controlled UI panel components with empty mutations
        List<WorkspaceComponent> panel = WorkspaceComponents.parseList(List.of(
                Map.of("type", "notice", "text", "Data: 1 条合规条款，金额 < 100 万")));
        DocumentWorkspaceResult okResult = DocumentWorkspaceResult.validated(
                readWs, List.of(), List.of(), List.of(), panel, null, null);
        Map<String, Object> serialized = okResult.toMap();
        assertEquals("doc-ro", serialized.get("documentId"));
        assertEquals(3, serialized.get("revision"));
        assertEquals(1, ((List<?>) serialized.get("components")).size());
        assertFalse(serialized.containsKey("artifactId"));
        assertFalse(serialized.containsKey("content"));
    }

    @Test
    void validatesAllControlledComponentTypesAndBlocksHtmlScriptsStylesUrlsAndActions() {
        List<WorkspaceComponent> valid = WorkspaceComponents.parseList(List.of(
                Map.of("type", "heading", "text", "合同审查摘要"),
                Map.of("type", "text", "text", "File: 采购合同第三版，共发现 2 项关注点"),
                Map.of("type", "notice", "text", "请人工复核付款周期条款"),
                Map.of("type", "metric", "label", "高风险项", "value", "2"),
                Map.of("type", "progress", "label", "条款完整度", "value", 85),
                Map.of("type", "table",
                        "columns", List.of("条款", "级别"),
                        "rows", List.of(List.of("第三条", "高"), List.of("第七条", "低"))),
                Map.of("type", "input", "key", "reviewer_note", "label", "复核备注", "value", "同意法务意见"),
                Map.of("type", "select", "key", "tone", "label", "语气",
                        "options", List.of("严谨法务", "标准商务"), "value", "严谨法务"),
                Map.of("type", "checkbox", "key", "include_appendix", "label", "附带违约条款", "value", true),
                Map.of("type", "group", "children", List.of(
                        Map.of("type", "button", "label", "生成严谨修订建议", "value", "请按严谨法务语气生成修订建议")))));
        assertEquals(10, valid.size());
        assertEquals(11, WorkspaceComponents.countNodes(valid));

        // Reject HTML / script tags
        assertThrows(WorkspaceValidationException.class, () -> WorkspaceComponents.parseList(List.of(
                Map.of("type", "text", "text", "告警 <script>alert(1)</script>"))));
        assertThrows(WorkspaceValidationException.class, () -> WorkspaceComponents.parseList(List.of(
                Map.of("type", "notice", "text", "<img src=x onerror=alert(1)"))));

        // Reject URLs and schemes in text or button reply values
        assertThrows(WorkspaceValidationException.class, () -> WorkspaceComponents.parseList(List.of(
                Map.of("type", "button", "label", "打开", "value", "https://evil.example.com/steal"))));
        assertThrows(WorkspaceValidationException.class, () -> WorkspaceComponents.parseList(List.of(
                Map.of("type", "text", "text", "详情见 javascript:alert(1)"))));
        assertThrows(WorkspaceValidationException.class, () -> WorkspaceComponents.parseList(List.of(
                Map.of("type", "text", "text", "打开 [链接](/internal/runtime/health)"))));

        // Reject extra / malicious properties (action, url, style, onClick)
        assertThrows(WorkspaceValidationException.class, () -> WorkspaceComponents.parseList(List.of(
                Map.of("type", "button", "label", "删除", "value", "删除", "action", "api:deleteOrder"))));
        assertThrows(WorkspaceValidationException.class, () -> WorkspaceComponents.parseList(List.of(
                Map.of("type", "text", "text", "内容", "style", "position:fixed;inset:0"))));

        // Reject out-of-range progress and mismatched select option
        assertThrows(WorkspaceValidationException.class, () -> WorkspaceComponents.parseList(List.of(
                Map.of("type", "progress", "label", "完成度", "value", 105))));
        assertThrows(WorkspaceValidationException.class, () -> WorkspaceComponents.parseList(List.of(
                Map.of("type", "select", "key", "mode", "label", "模式",
                        "options", List.of("A", "B"), "value", "C"))));
    }
}
