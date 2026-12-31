package com.enterprise.ai.capability.internal;

import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodDefinition;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodInvocationProjection;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.common.capability.HttpApiMcpToolContract;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.enterprise.ai.common.util.Texts.firstText;

@RestController
@RequiredArgsConstructor
public class CapabilityProjectToolsInternalController {

    private final ScanProjectMapper projects;
    private final BusinessMethodCatalogService methods;
    private final HttpApiCatalogService apis;
    private final ObjectMapper json;

    @GetMapping("/internal/capability/projects/by-id/{projectId}/tools")
    public ResponseEntity<?> listProjectTools(@PathVariable("projectId") Long projectId) {
        var project = projects.selectById(projectId);
        if (project == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "service", "reachai-capability-service",
                    "code", "CAPABILITY_PROJECT_NOT_FOUND",
                    "projectId", projectId,
                    "message", "Scan project does not exist: " + projectId));
        }
        List<Map<String, Object>> tools = new ArrayList<>();
        methods.readyForProject(project).forEach(method -> tools.add(methodView(method)));
        apis.readyStarterTools(project).forEach(api -> tools.add(apiView(api)));
        return ResponseEntity.ok(tools);
    }

    private Map<String, Object> methodView(BusinessMethodDefinition method) {
        var tool = BusinessMethodInvocationProjection.from(method);
        var body = toolView(tool.getId(), tool.getName(), tool.getProjectCode(), tool.getQualifiedName(),
                tool.getAssetType(), tool.getTitle(), tool.getSource(), tool.getSideEffect());
        body.put("description", tool.getDescription());
        body.put("inputSchema", tool.getParametersJson());
        body.put("httpMethod", tool.getHttpMethod());
        body.put("endpointPath", tool.getEndpointPath());
        body.put("acceptedRevisionId", method.revision().getId());
        body.put("contractHash", method.revision().getInvocationHash());
        return body;
    }

    private Map<String, Object> apiView(HttpApiCatalogService.ApiDetail detail) {
        var api = detail.summary();
        var contract = detail.acceptedContract();
        String title = api.httpMethod() + " " + api.routeTemplate();
        String name = HttpApiMcpToolContract.defaultToolName(api.httpMethod(), api.routeTemplate(), api.qualifiedName());
        var body = toolView(api.id(), name, api.projectCode(), api.qualifiedName(), "HTTP_API", title,
                "STARTER_MVC", contract.path("sideEffect").asText("WRITE"));
        body.put("description", title);
        body.put("inputSchema", HttpApiMcpToolContract.inputSchema(contract, Map.of(), json).toString());
        body.put("httpMethod", api.httpMethod());
        body.put("endpointPath", api.routeTemplate());
        body.put("contractHash", api.acceptedContractHash());
        return body;
    }

    private Map<String, Object> toolView(Long assetId, String name, String projectCode, String qualifiedName,
                                         String type, String title, String source, String sideEffect) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("toolId", assetId);
        body.put("name", name);
        body.put("projectCode", projectCode);
        body.put("qualifiedName", qualifiedName);
        body.put("assetType", type);
        body.put("sideEffect", sideEffect);
        body.put("title", firstText(title, name));
        body.put("status", "ACTIVE");
        body.put("source", source);
        return body;
    }
}
