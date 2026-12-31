package com.enterprise.ai.capability.internal;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiSourceKind;
import com.enterprise.ai.capability.catalog.scan.CapabilityProjectInstanceOnlineSupport;
import com.enterprise.ai.capability.registry.ServicePartitionSupport;
import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.HttpApiMcpToolContract;
import com.enterprise.ai.common.capability.HttpApiRequestPolicy;
import com.enterprise.ai.common.capability.HttpApiResponseProtection;
import com.enterprise.ai.common.response.BusinessResponseEnvelope;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationClaims;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Invokes governed, accepted {@code STARTER_MVC} {@code HTTP_API} endpoints directly on the online
 * microservice instance matching {@code serviceCode}, attaching a route-bound signed
 * {@code X-ReachAI-Invocation-Token} carrying the verified business caller identity.
 */
@Component
public class StarterMvcHttpCapabilityInvoker implements CapabilityInvoker {

    private final HttpApiCatalogService httpApis;
    private final CapabilityHttpToolInvoker invoker;
    private final RegistrySecurityService registrySecurityService;
    private final ProjectInstanceMapper projectInstanceMapper;
    private final ScanProjectMapper scanProjectMapper;
    private final ObjectMapper objectMapper;

    @Autowired
    public StarterMvcHttpCapabilityInvoker(HttpApiCatalogService httpApis,
                                           CapabilityHttpToolInvoker invoker,
                                           RegistrySecurityService registrySecurityService,
                                           @Autowired(required = false) ProjectInstanceMapper projectInstanceMapper,
                                           @Autowired(required = false) ScanProjectMapper scanProjectMapper,
                                           ObjectMapper objectMapper) {
        this.httpApis = httpApis;
        this.invoker = invoker;
        this.registrySecurityService = registrySecurityService;
        this.projectInstanceMapper = projectInstanceMapper;
        this.scanProjectMapper = scanProjectMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(CapabilityInvocationAsset asset) {
        return asset.source() == CapabilityInvocationAsset.Source.STARTER_MVC_HTTP_API
                && "STARTER_MVC_HTTP".equals(asset.executorType());
    }

    @Override
    public Map<String, Object> invoke(CapabilityInvocationAsset asset,
                                      CapabilityInvocationRequest request) {
        HttpApiCatalogService.ApiDetail detail = httpApis.detailByQualifiedName(asset.qualifiedName());
        if (!HttpApiCatalogService.hasCurrentAcceptance(detail)
                || !HttpApiCatalogService.hasConfirmedStarterMvcSource(detail)) {
            throw new CapabilityInvocationPolicyException("HTTP_API_SOURCE_NOT_READY",
                    CapabilityInvocationFailureCategory.POLICY_REJECTED,
                    "HTTP API 来源或已接纳契约已变化，请重新核对");
        }
        HttpApiCatalogService.ApiSummary summary = detail.summary();
        String expectedHash = text(request.constraints().get("expectedContractHash"));
        if (expectedHash != null && !Objects.equals(expectedHash, summary.acceptedContractHash())) {
            throw new CapabilityInvocationPolicyException("HTTP_API_PUBLISHED_CONTRACT_CHANGED",
                    CapabilityInvocationFailureCategory.POLICY_REJECTED,
                    "HTTP API 已接纳契约与发布版本不一致，请重新发布 MCP 服务");
        }

        HttpApiMcpToolContract.BoundInvocation bound;
        try {
            bound = HttpApiMcpToolContract.bindArguments(
                    detail.acceptedContract(), request.input(), true, objectMapper);
        } catch (IllegalArgumentException invalidInput) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_INPUT_INVALID",
                    CapabilityInvocationFailureCategory.POLICY_REJECTED,
                    invalidInput.getMessage());
        }

        TargetInstance target = resolveOnlineInstance(detail);
        RegistryCredentialEntity credential = registrySecurityService == null ? null
                : registrySecurityService.findPrimaryActiveCredential(summary.projectCode())
                .filter(c -> StringUtils.hasText(c.getAppKey()) && StringUtils.hasText(c.getAppSecret()))
                .orElse(null);
        if (credential == null) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_PROJECT_CREDENTIAL_REQUIRED",
                    CapabilityInvocationFailureCategory.CONFIGURATION_INVALID,
                    "项目签名凭证不可用，无法执行签名 MVC 调用");
        }

        var protection = HttpApiResponseProtection.prepare(
                detail.acceptedContract(), bound.pathParams(), bound.queryParams(),
                bound.jsonBody(), Map.of("token", credential.getAppSecret()));

        String url = buildTargetUrl(target.baseUrl(), target.contextPath(),
                bound.request().encodedRoute(), bound.request().queryParams());

        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (bound.jsonBody() != null) {
            headers.put("Content-Type", "text/plain".equals(bound.request().bodyContentType())
                    ? "text/plain;charset=UTF-8" : "application/json");
        }
        headers.put(ReachAiInvocationToken.HEADER_NAME, signInvocationToken(
                credential, summary, bound.request().method(), bound.request().encodedRoute(), request.context()));

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("qualifiedName", summary.qualifiedName());
        metadata.put("toolName", asset.name());
        metadata.put("toolTitle", asset.title());
        metadata.put("invocationId", request.invocationId());
        if (request.deadlineEpochMs() != null) {
            metadata.put("deadlineEpochMs", request.deadlineEpochMs());
        }
        if (StringUtils.hasText(request.idempotencyKey())) {
            metadata.put("idempotencyKey", request.idempotencyKey());
        }
        if (!request.traceContext().isEmpty()) {
            metadata.put("traceContext", new LinkedHashMap<>(request.traceContext()));
        }
        metadata.put("headers", headers);

        Map<String, Object> invoked = invoker.invoke(new CapabilityHttpToolInvocation(
                bound.request().method(), url, bound.jsonBody(), metadata));
        Object rawBody = invoked == null ? null : invoked.get("body");
        boolean write = HttpApiRequestPolicy.requiresWriteConfirmation(bound.request().sideEffect());
        if (write && !HttpApiRequestPolicy.confirmsResponse(detail.acceptedContract(), rawBody)) {
            Map<String, Object> unconfirmed = new LinkedHashMap<>();
            unconfirmed.put("qualifiedName", summary.qualifiedName());
            unconfirmed.put("toolName", asset.name());
            unconfirmed.put("toolTitle", asset.title());
            unconfirmed.put("success", false);
            unconfirmed.put("code", "HTTP_API_WORKFLOW_RESULT_UNCONFIRMED");
            unconfirmed.put("message", "写操作响应结构未达到契约确认要求");
            unconfirmed.put("metadata", invoked == null ? Map.of() : invoked);
            return unconfirmed;
        }

        Optional<BusinessResponseEnvelope.Failure> failure = BusinessResponseEnvelope.failure(rawBody);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("qualifiedName", summary.qualifiedName());
        response.put("toolName", asset.name());
        response.put("toolTitle", asset.title());
        response.put("success", failure.isEmpty());
        response.put("data", protection.protect(rawBody));
        response.put("metadata", invoked == null ? Map.of() : invoked);
        failure.ifPresent(value -> {
            response.put("status", "BUSINESS_FAILED");
            response.put("code", "CAPABILITY_BUSINESS_RESPONSE_FAILED");
            response.put("message", value.message());
            if (value.businessCode() != null) {
                response.put("businessCode", value.businessCode());
            }
        });
        return response;
    }

    private TargetInstance resolveOnlineInstance(HttpApiCatalogService.ApiDetail detail) {
        HttpApiCatalogService.ApiSummary summary = detail.summary();
        Set<String> requiredServices = new LinkedHashSet<>();
        boolean acceptsUnpartitioned = false;
        for (HttpApiCatalogService.SourceView source : detail.sources()) {
            if (!HttpApiSourceKind.STARTER_MVC.name().equals(source.sourceKind())
                    || "REMOVED".equals(source.status()) || !source.confirmedInLatestInventory()) {
                continue;
            }
            String serviceCode = extractServiceCodeFromSourceKey(source.sourceKey());
            if (serviceCode == null) {
                acceptsUnpartitioned = true;
            } else {
                requiredServices.add(serviceCode);
            }
        }
        if (projectInstanceMapper != null) {
            LocalDateTime now = LocalDateTime.now();
            var query = Wrappers.<ProjectInstanceEntity>lambdaQuery()
                    .eq(ProjectInstanceEntity::getProjectCode, summary.projectCode())
                    .eq(ProjectInstanceEntity::getStatus, "ONLINE")
                    .gt(ProjectInstanceEntity::getLastHeartbeatAt,
                            now.minusMinutes(CapabilityProjectInstanceOnlineSupport.HEARTBEAT_ONLINE_MINUTES));
            if (summary.projectId() != null) {
                query.eq(ProjectInstanceEntity::getProjectId, summary.projectId());
            }
            List<ProjectInstanceEntity> online = projectInstanceMapper.selectList(query
                    .orderByDesc(ProjectInstanceEntity::getLastHeartbeatAt)
                    .orderByDesc(ProjectInstanceEntity::getId));
            if (online != null) {
                for (ProjectInstanceEntity instance : online) {
                    if (instance == null || !StringUtils.hasText(instance.getBaseUrl())
                            || !"ONLINE".equals(CapabilityProjectInstanceOnlineSupport.statusOrNull(instance, now))) {
                        continue;
                    }
                    String instanceService;
                    try {
                        instanceService = ServicePartitionSupport.instanceServiceCode(instance.getMetadataJson());
                    } catch (IllegalArgumentException invalidMetadata) {
                        continue;
                    }
                    boolean matched = (instanceService == null && acceptsUnpartitioned)
                            || (instanceService != null && requiredServices.contains(instanceService));
                    if (matched) {
                        String ctxPath = ServicePartitionSupport.tryExtractContextPath(
                                objectMapper, instance.getMetadataJson()).orElse(null);
                        return new TargetInstance(instance.getBaseUrl().trim(), ctxPath);
                    }
                }
            }
        }
        if (acceptsUnpartitioned && requiredServices.isEmpty() && scanProjectMapper != null && summary.projectId() != null) {
            ScanProjectEntity project = scanProjectMapper.selectById(summary.projectId());
            if (project != null && StringUtils.hasText(project.getBaseUrl())) {
                return new TargetInstance(project.getBaseUrl().trim(), project.getContextPath());
            }
        }
        String label = requiredServices.isEmpty() ? summary.projectCode() : summary.projectCode() + "/" + String.join(",", requiredServices);
        throw new CapabilityInvocationPolicyException("STARTER_MVC_INSTANCE_OFFLINE",
                CapabilityInvocationFailureCategory.CONNECTIVITY,
                "目标 Starter 微服务实例未在线: " + label);
    }

    static String extractServiceCodeFromSourceKey(String sourceKey) {
        if (StringUtils.hasText(sourceKey) && sourceKey.equals(sourceKey.trim())) {
            if (sourceKey.startsWith("mvc:") && StringUtils.hasText(sourceKey.substring(4))) return null;
            int colon = sourceKey.indexOf(':', 4);
            if (sourceKey.startsWith("mvc@") && colon > 4 && StringUtils.hasText(sourceKey.substring(colon + 1))) {
                String service = sourceKey.substring(4, colon);
                try {
                    String code = ServicePartitionSupport.normalizeServiceCode(service);
                    if (code != null && service.equals(code)) return code;
                } catch (IllegalArgumentException invalid) {
                    // A broken partition is never an unpartitioned source.
                }
            }
        }
        throw new CapabilityInvocationPolicyException("STARTER_MVC_SOURCE_INVALID",
                CapabilityInvocationFailureCategory.CONFIGURATION_INVALID, "Starter MVC 来源分区无效");
    }

    static String buildTargetUrl(String rawBaseUrl, String rawContextPath,
                                 String encodedRoute, Map<String, String> queryParams) {
        String base = trimTrailingSlashes(rawBaseUrl);
        String route = encodedRoute.startsWith("/") ? encodedRoute : "/" + encodedRoute;
        // Canonical routeTemplate already contains normalized contextPath + endpointPath.
        // Guard against duplicate contextPath when an instance registered baseUrl including its contextPath.
        if (StringUtils.hasText(rawContextPath)) {
            String ctx = "/" + trimSlashes(rawContextPath);
            if (!"/".equals(ctx) && base.endsWith(ctx)
                    && (route.equals(ctx) || route.startsWith(ctx + "/"))) {
                base = base.substring(0, base.length() - ctx.length());
            }
        }
        StringBuilder url = new StringBuilder(base).append(route);
        if (queryParams != null && !queryParams.isEmpty()) {
            url.append(url.indexOf("?") >= 0 ? '&' : '?');
            boolean first = true;
            for (Map.Entry<String, String> entry : queryParams.entrySet()) {
                if (!first) url.append('&');
                first = false;
                url.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8).replace("+", "%20"))
                        .append('=')
                        .append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(),
                                StandardCharsets.UTF_8).replace("+", "%20"));
            }
        }
        return url.toString();
    }

    private String signInvocationToken(RegistryCredentialEntity credential,
                                       HttpApiCatalogService.ApiSummary summary,
                                       String httpMethod,
                                       String encodedRoute,
                                       Map<String, Object> rawContext) {
        Map<String, Object> context = rawContext == null ? Map.of() : rawContext;
        Map<String, Object> attributes = context.get("attributes") instanceof Map<?, ?> map
                ? copyMap(map) : Map.of();
        ReachAiInvocationClaims claims = ReachAiInvocationClaims.builder()
                .projectCode(summary.projectCode())
                .appKey(credential.getAppKey())
                .capabilityName(summary.qualifiedName())
                .route(httpMethod.toUpperCase() + " " + encodedRoute)
                .tenantId(text(context.get("tenantId")))
                .externalUserId(text(context.get("externalUserId")))
                .globalUserId(text(context.get("globalUserId")))
                .userName(text(context.get("userName")))
                .deptId(text(context.get("deptId")))
                .deptName(text(context.get("deptName")))
                .roles(stringList(context.get("roles")))
                .agentId(text(context.get("agentDefinitionId")))
                .sessionId(text(context.get("sessionId")))
                .traceId(text(context.get("supervisorTraceId")))
                .pageInstanceId(text(context.get("pageInstanceId")))
                .origin(text(context.get("origin")))
                .attributes(attributes)
                .build();
        return ReachAiInvocationToken.sign(credential.getAppSecret(), claims, System.currentTimeMillis(), 60);
    }

    private static Map<String, Object> copyMap(Map<?, ?> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (k != null) out.put(String.valueOf(k), v);
        });
        return out;
    }

    private static List<String> stringList(Object raw) {
        if (!(raw instanceof Iterable<?> iterable)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object item : iterable) {
            if (item != null) out.add(String.valueOf(item));
        }
        return List.copyOf(out);
    }

    private static String text(Object raw) {
        if (raw == null) return null;
        String value = String.valueOf(raw).trim();
        return value.isEmpty() ? null : value;
    }

    private static String trimTrailingSlashes(String value) {
        String out = value == null ? "" : value.trim();
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out;
    }

    private static String trimSlashes(String value) {
        String out = value == null ? "" : value.trim();
        while (out.startsWith("/")) out = out.substring(1);
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out;
    }

    private record TargetInstance(String baseUrl, String contextPath) {
    }
}
