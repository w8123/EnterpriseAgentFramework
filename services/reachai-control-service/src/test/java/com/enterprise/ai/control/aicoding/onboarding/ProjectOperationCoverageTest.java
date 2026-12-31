package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProjectOperationCoverageTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String,Object> list = Map.of("key","list","title","列表","source","GET /orders",
            "capability","list","pageKey","orders","actionKey","search","parameters", List.of("status"));
    private final Map<String,Object> skip = Map.of("key","delete","title","删除","source","DELETE /orders",
            "pageKey","orders","actionKey","delete","excludeReason","必须人工处理");

    private McpToolProjection tool(String hash) {
        return new McpToolProjection("orders","筛选","{\"properties\":{\"status\":{}}}",
                McpPublicationItemKind.CAPABILITY,"shop:list",null,"READ",hash.repeat(64),"READ",1);
    }

    private List<Map<String,String>> operations(int count) {
        return IntStream.range(0, count).mapToObj(i -> Map.of("key", "route" + i, "title", "订单查询 " + i,
                "source", "GET /orders/" + i, "capability", "list")).toList();
    }

    @Test void oneModuleCanReconcile550Then2000RoutesWithoutChangingSelectionOrPublishing() {
        var report = new OnboardingReport(mapper);
        var root = mapper.createObjectNode().put("selectionConfirmed", true);
        root.putArray("modules").addObject().put("moduleKey", "orders").put("selected", true);
        for (int size : List.of(550, 2_000)) {
            report.merge(root, Map.of("modules", List.of(Map.of("moduleKey", "orders", "moduleName", "订单",
                    "selected", false, "capabilities", List.of(Map.of("name", "list", "title", "查询", "sideEffect", "READ")),
                    "operations", operations(size)))));
            assertTrue(root.at("/modules/0/selected").asBoolean());
            assertEquals("READ", root.at("/modules/0/capabilities/0/sideEffect").asText());
            var coverage = ProjectOperationCoverage.inspect(mapper, root.get("modules"),
                    List.of(Map.of("name", "list", "qualifiedName", "shop:list", "state", "ACCEPTED")),
                    ref -> tool("a"), List.of());
            assertEquals((long) size, coverage.get("required"));
            assertEquals((long) size, coverage.get("covered"));
            assertEquals(0L, coverage.get("published"));
            assertEquals(size, ((List<?>) coverage.get("items")).size());
        }
    }

    @Test void singleReportAndIncrementalPatchRespectTheSameModuleLimit() {
        var rows = operations(2_001);
        assertThrows(IllegalArgumentException.class, () -> ProjectOperationCoverage.merge(mapper, null, rows));
        var previous = ProjectOperationCoverage.merge(mapper, null, rows.subList(0, 2_000));
        assertEquals(2_000, ProjectOperationCoverage.merge(mapper, previous, rows.subList(0, 1)).size());
        assertThrows(IllegalArgumentException.class, () ->
                ProjectOperationCoverage.merge(mapper, previous, rows.subList(2_000, 2_001)));
        assertEquals(2_000, previous.size());
    }

    @Test void projectLimitIncludesOmittedAndUnselectedModules() {
        var report = new OnboardingReport(mapper);
        var rows = operations(2_000);
        var root = mapper.createObjectNode();
        report.merge(root, Map.of("modules", IntStream.range(0, 4).mapToObj(i ->
                Map.of("moduleKey", "m" + i, "moduleName", "订单" + i, "selected", i == 0,
                        "operations", rows)).toList()));
        report.merge(root, Map.of("modules", List.of(Map.of("moduleKey", "m0", "moduleName", "订单",
                "operations", rows.subList(0, 1)))));
        assertEquals(4, root.get("modules").size());
        var error = assertThrows(IllegalArgumentException.class, () -> report.merge(root,
                Map.of("modules", List.of(Map.of("moduleKey", "m4", "moduleName", "新增",
                        "operations", rows.subList(0, 1))))));
        assertTrue(error.getMessage().contains("8000"));
        assertEquals(4, root.get("modules").size());
    }

    @Test void checkpointBoundUsesFinalUtf8Bytes() {
        int limit = 16_777_215;
        var root = mapper.createObjectNode().put("note", "");
        int bytes = limit - root.toString().getBytes(StandardCharsets.UTF_8).length;
        root.put("note", "单".repeat(bytes / 3) + "a".repeat(bytes % 3));
        assertEquals(limit, ProjectOnboardingCheckpointService.checkpointJson(root).getBytes(StandardCharsets.UTF_8).length);
        root.put("extra", true);
        assertThrows(IllegalArgumentException.class, () -> ProjectOnboardingCheckpointService.checkpointJson(root));
    }

    private Map<String,Object> check(List<Map<String,Object>> ops, McpToolProjection published) {
        var module = Map.of("selected",true, "moduleKey","orders", "moduleName","订单",
                "pages",List.of(Map.of("pageKey","orders","actions",List.of(
                        Map.of("actionKey","search","title","筛选"),Map.of("actionKey","delete","title","删除")))),
                "capabilities",List.of(Map.of("name","list","sideEffect","READ")),
                "operations",ProjectOperationCoverage.merge(mapper,null,ops));
        return ProjectOperationCoverage.inspect(mapper, mapper.valueToTree(List.of(module,Map.of("selected",false))),
                List.of(Map.of("name","list","qualifiedName","shop:list","state","ACCEPTED")),
                ref -> tool("a"),List.of(published));
    }

    @Test void matchesVerifiedRevisionAndDoesNotConfuseOldPublicationWithReadiness() {
        var stale = check(List.of(list,skip),tool("b"));
        assertEquals(true,stale.get("ready"));
        assertEquals(0L,stale.get("published"));
        var live = check(List.of(list,skip),tool("a"));
        assertEquals(100L,live.get("percent"));
        assertEquals(1L,live.get("published"));
        assertEquals(1L,live.get("excluded"));
        assertEquals(1,live.get("selectedModules"));
    }

    @Test void missingActionRemainsVisibleAndDenominatorIsStableForPatches() {
        var gap = check(List.of(list),tool("a"));
        assertEquals(50L,gap.get("percent"));
        assertEquals(false,gap.get("ready"));
        var previous = ProjectOperationCoverage.merge(mapper,null,List.of(list,skip));
        assertEquals(previous,ProjectOperationCoverage.merge(mapper,previous,List.of(list)));
        assertEquals(previous,ProjectOperationCoverage.merge(mapper,previous,List.of()));
        var patch = new java.util.HashMap<>(list);
        patch.remove("parameters");
        assertEquals(previous,ProjectOperationCoverage.merge(mapper,previous,List.of(patch)));
        assertThrows(IllegalArgumentException.class,() -> ProjectOperationCoverage.merge(mapper,null,List.of(list,list)));
        var invalid = new java.util.HashMap<>(skip);
        invalid.put("capability","list");
        assertThrows(IllegalArgumentException.class,() -> ProjectOperationCoverage.merge(mapper,null,List.of(invalid)));
    }
}
