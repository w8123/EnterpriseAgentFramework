package com.enterprise.ai.control.mcp.infrastructure.runtime;

import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.common.capability.HttpApiMcpToolContract;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.mcp.application.port.McpContractResolutionException;
import com.enterprise.ai.control.mcp.application.port.McpItemContractResolver;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.Objects;

/**
 * HTTP_API contract resolution: fetches the accepted, source-confirmed owner contract from
 * {@code reachai-capability-service} without duplicating a second Tool asset table, enriches
 * tool/parameter descriptions with optional business semantic card facts, and pins
 * {@code acceptedContractHash} + trusted risk floor into the immutable {@link McpToolProjection}.
 */
@Component
public class HttpApiItemContractResolver implements McpItemContractResolver {

    private final CapabilityProxyClient capabilityProxyClient;
    private final ObjectMapper objectMapper;

    public HttpApiItemContractResolver(CapabilityProxyClient capabilityProxyClient,
                                       ObjectMapper objectMapper) {
        this.capabilityProxyClient = capabilityProxyClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public McpPublicationItemKind supportedKind() {
        return McpPublicationItemKind.HTTP_API;
    }

    @Override
    public McpToolProjection resolve(String sourceRef) {
        return resolve(sourceRef, null, null);
    }

    /** Validate ownership against the same response that supplies the frozen contract. */
    public McpToolProjection resolve(String sourceRef, Long projectId, String projectCode) {
        String qualifiedName = sourceRef == null ? "" : sourceRef.trim();
        if (qualifiedName.isEmpty()) {
            throw failure("MCP_REQUIRED_FIELD", qualifiedName, "HTTP API sourceRef is required");
        }
        if (!qualifiedName.startsWith("http-api:")) {
            throw failure("MCP_HTTP_API_INVALID_REF", qualifiedName,
                    "HTTP API sourceRef must be a canonical http-api:... qualifiedName: " + qualifiedName);
        }
        return project(qualifiedName, projectId, projectCode, lookup(qualifiedName));
    }

    public McpToolProjection project(String qualifiedName, Long projectId, String projectCode,
                                     HttpApiConsoleContracts.McpContractView view) {
        if (view == null || !qualifiedName.startsWith("http-api:")) {
            throw failure("MCP_HTTP_API_NOT_FOUND", qualifiedName, "HTTP API 未找到");
        }
        if (projectId != null && (!projectId.equals(view.projectId()) || !projectCode.equals(view.projectCode())
                || !qualifiedName.equals(view.qualifiedName()) || qualifiedName.contains(":market:"))) {
            throw failure("INTERNAL_TOOL_PROJECT_MISMATCH", qualifiedName, "只能选择本系统 HTTP API");
        }
        if (!view.sourceConfirmed() || !"ACCEPTED".equals(view.sourceStatus())
                || view.acceptedContract() == null
                || view.acceptedContractHash() == null
                || !view.acceptedContractHash().matches("[0-9a-f]{64}")
                || !Objects.equals(view.acceptedContractHash(), view.candidateContractHash())) {
            String reason = StringUtils.hasText(view.sourceReason())
                    ? view.sourceReason() : "请先接纳最新契约并确认来源状态";
            throw failure("MCP_HTTP_API_SOURCE_NOT_READY", qualifiedName,
                    "HTTP API 来源或已接纳契约尚未就绪（" + reason + "）: " + qualifiedName);
        }
        if (!view.mcpCallSupported()) {
            throw failure("MCP_HTTP_API_CONTRACT_UNSUPPORTED", qualifiedName,
                    "HTTP API 契约暂不支持直接发布到 MCP: "
                            + (StringUtils.hasText(view.mcpUnsupportedReason())
                            ? view.mcpUnsupportedReason() : qualifiedName));
        }

        String inputSchemaJson;
        String risk;
        try {
            inputSchemaJson = HttpApiMcpToolContract.inputSchema(
                    view.acceptedContract(), view.parameterDescriptions(), objectMapper).toString();
            risk = HttpApiMcpToolContract.riskLevel(view.acceptedContract());
        } catch (IllegalArgumentException invalid) {
            throw failure("MCP_HTTP_API_SCHEMA_UNRESOLVABLE", qualifiedName, invalid.getMessage());
        }

        String canonicalRef = StringUtils.hasText(view.qualifiedName()) ? view.qualifiedName().trim() : qualifiedName;
        String toolName = HttpApiMcpToolContract.defaultToolName(
                view.httpMethod(), view.routeTemplate(), canonicalRef);
        String description = buildDescription(view);

        return new McpToolProjection(
                toolName,
                description,
                inputSchemaJson,
                McpPublicationItemKind.HTTP_API,
                canonicalRef,
                null,
                risk,
                view.acceptedContractHash(),
                risk,
                1);
    }

    private HttpApiConsoleContracts.McpContractView lookup(String qualifiedName) {
        try {
            ResponseEntity<HttpApiConsoleContracts.McpContractView> response =
                    capabilityProxyClient.getHttpApiMcpContract(Map.of("qualifiedName", qualifiedName));
            if (response != null && response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                return response.getBody();
            }
            throw failure("MCP_HTTP_API_NOT_FOUND", qualifiedName,
                    "HTTP API not found: " + qualifiedName);
        } catch (FeignException exception) {
            if (exception instanceof FeignException.NotFound) {
                throw failure("MCP_HTTP_API_NOT_FOUND", qualifiedName,
                        "HTTP API not found: " + qualifiedName);
            }
            throw failure("MCP_HTTP_API_LOOKUP_FAILED", qualifiedName,
                    "capability service HTTP API lookup failed for " + qualifiedName + ": " + exception.getMessage());
        }
    }

    private static String buildDescription(HttpApiConsoleContracts.McpContractView view) {
        String endpointLabel = view.httpMethod() + " " + view.routeTemplate();
        if (!StringUtils.hasText(view.semanticSummary())) {
            return endpointLabel;
        }
        StringBuilder out = new StringBuilder();
        if (StringUtils.hasText(view.semanticDomainName())) {
            out.append('[').append(view.semanticDomainName().trim()).append("] ");
        }
        out.append(view.semanticSummary().trim()).append(" (").append(endpointLabel).append(')');
        return out.length() <= 1000 ? out.toString() : out.substring(0, 1000);
    }

    private McpContractResolutionException failure(String code, String sourceRef, String message) {
        return new McpContractResolutionException(code, McpPublicationItemKind.HTTP_API, sourceRef, message);
    }
}
