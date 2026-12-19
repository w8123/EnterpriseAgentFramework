package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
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
