package com.enterprise.ai.capability.catalog.scan;

import com.enterprise.ai.capability.catalog.scan.openapi.HttpApiOperation;
import com.enterprise.ai.capability.catalog.scan.openapi.OpenApiToolManifestScanner;
import com.enterprise.ai.capability.catalog.scan.openapi.ProjectMetadata;
import com.enterprise.ai.capability.catalog.scan.openapi.ToolDefinition;
import com.enterprise.ai.capability.catalog.scan.openapi.ToolManifest;
import com.enterprise.ai.capability.catalog.scan.openapi.ToolParameterDefinition;
import com.enterprise.ai.common.dto.ApiResult;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 进程内无状态 OpenAPI 扫描适配器，不再跨服务调用 Knowledge。
 */
@Component
public class LocalCapabilityScannerClient implements CapabilityScannerClient {

    private final OpenApiToolManifestScanner scanner = new OpenApiToolManifestScanner();

    @Override
    public ApiResult<ManifestData> scanOpenApi(ScanRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("OpenAPI scan request is required");
        }
        ProjectMetadata metadata = new ProjectMetadata(
                request.projectName(),
                request.baseUrl(),
                request.contextPath() == null ? "" : request.contextPath()
        );
        com.enterprise.ai.capability.catalog.scan.openapi.ScanOptions options = null;
        if (request.options() != null) {
            options = new com.enterprise.ai.capability.catalog.scan.openapi.ScanOptions();
            options.setHttpMethodWhitelist(request.options().httpMethodWhitelist());
            options.setSkipDeprecated(request.options().skipDeprecated());
        }
        ToolManifest manifest = scanner.scan(
                request.specFileName(),
                request.specContent(),
                metadata,
                options
        );
        return ApiResult.ok(toManifestData(manifest));
    }

    private ManifestData toManifestData(ToolManifest manifest) {
        ProjectData project = manifest.project() == null
                ? null
                : new ProjectData(manifest.project().name(), manifest.project().baseUrl(), manifest.project().contextPath());
        List<ToolData> tools = manifest.tools() == null
                ? List.of()
                : manifest.tools().stream().map(this::toToolData).toList();
        List<HttpApiData> httpApis = manifest.httpApis() == null
                ? null
                : manifest.httpApis().stream().map(this::toHttpApiData).toList();
        return new ManifestData(project, tools, httpApis, manifest.httpApiInventoryComplete());
    }

    private ToolData toToolData(ToolDefinition tool) {
        List<ToolParameterData> params = tool.parameters() == null
                ? List.of()
                : tool.parameters().stream().map(this::toToolParameterData).toList();
        ToolSourceData source = tool.source() == null
                ? null
                : new ToolSourceData(tool.source().scanner(), tool.source().location());
        return new ToolData(
                tool.name(),
                tool.description(),
                params,
                source,
                tool.method(),
                tool.path(),
                tool.requestBodyType(),
                tool.responseType(),
                null
        );
    }

    private ToolParameterData toToolParameterData(ToolParameterDefinition param) {
        List<ToolParameterData> children = param.children() == null
                ? List.of()
                : param.children().stream().map(this::toToolParameterData).toList();
        return new ToolParameterData(
                param.name(),
                param.type(),
                param.description(),
                param.required(),
                param.location() == null ? null : param.location().name(),
                children,
                null
        );
    }

    private HttpApiData toHttpApiData(HttpApiOperation operation) {
        List<HttpApiMappingConditionData> mappingConditions = operation.mappingConditions() == null
                ? List.of()
                : operation.mappingConditions().stream()
                .map(c -> new HttpApiMappingConditionData(c.kind(), c.name(), c.operator(), c.value()))
                .toList();
        List<HttpApiParameterData> parameters = operation.parameters() == null
                ? List.of()
                : operation.parameters().stream()
                .map(p -> new HttpApiParameterData(p.name(), p.location(), p.required(), p.schema(), p.contentTypes()))
                .toList();
        HttpApiRequestBodyData requestBody = operation.requestBody() == null
                ? null
                : new HttpApiRequestBodyData(
                operation.requestBody().location(),
                operation.requestBody().required(),
                operation.requestBody().schema(),
                operation.requestBody().contentTypes()
        );
        List<HttpApiResponseData> responses = operation.responses() == null
                ? List.of()
                : operation.responses().stream()
                .map(r -> new HttpApiResponseData(r.status(), r.schema(), r.contentTypes()))
                .toList();
        return new HttpApiData(
                operation.sourceKey(),
                operation.sourceLocation(),
                operation.sourceRevision(),
                operation.httpMethod(),
                operation.contextPath(),
                operation.endpointPath(),
                operation.consumes(),
                operation.produces(),
                mappingConditions,
                parameters,
                requestBody,
                responses,
                operation.authenticationState(),
                operation.authenticationSchemes(),
                operation.requiredHeaderNames(),
                operation.sideEffect(),
                operation.businessGroups()
        );
    }
}
