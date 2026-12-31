package com.enterprise.ai.capability.internal;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.capability.registry.ServicePartitionSupport;
import com.enterprise.ai.capability.catalog.scan.CapabilityProjectInstanceOnlineSupport;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodInvocationProjection;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodDefinition;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodExecutionRevision;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.capability.catalog.businessmethod.ConsoleBusinessMethodDeclaration;
import com.enterprise.ai.common.response.BusinessResponseEnvelope;
import com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationClaims;
import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import com.enterprise.ai.reach.sdk.capability.ReachCapabilityRevision;
import com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@Service
public class CapabilityToolExecutionService {

    private static final String CONSOLE_INVOCATION_FIELD = "consoleCapabilityInvocation";
    private static final ObjectMapper METADATA_MAPPER = new ObjectMapper();

    private final BusinessMethodCatalogService businessMethods;
    private final CapabilityHttpToolInvoker invoker;
    private final RegistrySecurityService registrySecurityService;
    private final CapabilitySourceContractGuard sourceContractGuard;
    private volatile ProjectInstanceMapper projectInstanceMapper;

    @Autowired
    public CapabilityToolExecutionService(BusinessMethodCatalogService businessMethods,
                                          CapabilityHttpToolInvoker invoker,
                                          RegistrySecurityService registrySecurityService,
                                          CapabilitySourceContractGuard sourceContractGuard) {
        this.businessMethods = businessMethods;
        this.invoker = invoker;
        this.registrySecurityService = registrySecurityService;
        this.sourceContractGuard = sourceContractGuard;
    }

    @Autowired(required = false)
    public void setProjectInstanceMapper(ProjectInstanceMapper projectInstanceMapper) {
        this.projectInstanceMapper = projectInstanceMapper;
    }

    public Map<String, Object> execute(CapabilityInvocationRequest request) {
        String qualifiedName = request.qualifiedName();
        var definition = businessMethods.find(qualifiedName)
                .orElseThrow(() -> new CapabilityInvocationPolicyException("CAPABILITY_TOOL_NOT_FOUND",
                        CapabilityInvocationFailureCategory.NOT_FOUND, "Business method not found: " + qualifiedName));
        // The accepted owner can change after routing. Recheck the current facts before signing.
        CapabilityInvocationPolicyChain.validateOwner(request, CapabilityInvocationAssetResolver.businessMethod(definition));
        ToolDefinitionEntity tool = BusinessMethodInvocationProjection.from(definition);
        Map<String, Object> constraints = request.constraints();
        if ((Boolean.TRUE.equals(constraints.get(CONSOLE_INVOCATION_FIELD))
                || Boolean.TRUE.equals(constraints.get(WorkflowReadOnlyTrialPolicy.STUDIO_CONSTRAINT))
                || constraints.containsKey("expectedAssetId"))
                && !(constraints.get("expectedExecutionRevision") instanceof String revision && revision.matches("[0-9a-f]{64}"))) {
            throw bindingChanged();
        }
        sourceContractGuard.validate(tool, constraints);
        validateAssetReference(definition, constraints);
        validateStudioInvocation(tool, request, constraints);
        validateConsoleInvocation(tool, request, constraints);
        Map<String, Object> input = request.input();
        ConsoleBusinessMethodInputValidator.ValidationResult inputValidation = validateConsoleInput(tool, input, constraints);
        String method = StringUtils.hasText(tool.getHttpMethod()) ? tool.getHttpMethod().trim().toUpperCase() : "POST";
        String url = buildUrl(definition, tool);
        if (!StringUtils.hasText(url)) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_ENDPOINT_MISSING",
                    CapabilityInvocationFailureCategory.CONFIGURATION_INVALID, "Business method endpoint is missing");
        }
        if ("GET".equals(method) && !input.isEmpty()) {
            url = appendQuery(url, input);
        }
        Map<String, Object> invocationMetadata = invocationMetadata(definition, tool, request);
        validateDeclaredBusinessIdentity(tool, request, invocationMetadata);
        validateInvocationConstraints(request, invocationMetadata);
        CapabilityHttpToolInvocation invocation = new CapabilityHttpToolInvocation(
                method,
                url,
                "GET".equals(method) ? Map.of() : input,
                invocationMetadata);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("qualifiedName", tool.getQualifiedName());
        response.put("toolName", tool.getName());
        response.put("toolTitle", titleOrName(tool.getTitle(), tool.getName()));
        try {
            applyInvocationResult(response, invoker.invoke(invocation));
        } catch (HttpClientErrorException failure) {
            String message = publicReadRefusal(failure, definition, tool, invocationMetadata);
            if (message == null) throw failure;
            response.put("status", "BUSINESS_FAILED");
            response.put("success", false);
            response.put("code", ReachBusinessRefusal.CODE);
            response.put("message", message);
            response.put("metadata", Map.of("statusCode", 422));
        }
        if (!inputValidation.safeMetadata().isEmpty()) {
            Map<String, Object> currentMetadata = mapValue(response.get("metadata"));
            Map<String, Object> metadata = new LinkedHashMap<>(currentMetadata == null ? Map.of() : currentMetadata);
            metadata.putAll(inputValidation.safeMetadata());
            response.put("metadata", metadata);
        }
        return response;
    }

    private void validateDeclaredBusinessIdentity(ToolDefinitionEntity tool, CapabilityInvocationRequest request,
                                                  Map<String, Object> metadata) {
        if (!ConsoleBusinessMethodDeclaration.explicitlyRequiresBusinessIdentity(tool.getCapabilityMetadataJson(), METADATA_MAPPER)) return;
        Map<String, Object> context = request.context();
        String externalUserId = text(context.get("externalUserId"));
        String globalUserId = text(context.get("globalUserId"));
        Object headers = metadata.get("headers");
        if ((!StringUtils.hasText(externalUserId) && !StringUtils.hasText(globalUserId))
                || !(headers instanceof Map<?, ?> signed) || !signed.containsKey(ReachAiInvocationToken.HEADER_NAME)) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_BUSINESS_IDENTITY_REQUIRED",
                    CapabilityInvocationFailureCategory.IDENTITY_REQUIRED,
                    "该业务方法要求经过验证的业务用户身份和签名调用");
        }
    }

    private String publicReadRefusal(HttpClientErrorException failure, BusinessMethodDefinition definition,
                                     ToolDefinitionEntity tool, Map<String, Object> invocationMetadata) {
        if (failure.getStatusCode().value() != 422 || !"READ_ONLY".equals(tool.getSideEffect())
                || !(invocationMetadata.get("headers") instanceof Map<?, ?> headers)
                || !headers.containsKey(ReachAiInvocationToken.HEADER_NAME)) return null;
        String name = definition.asset().getMethodCode();
        String revision = (String) definition.declaration().metadata().get("implementationRevision");
        if (!("sdk:" + tool.getProjectCode() + ":" + name).equals(tool.getSourceLocation())
                || !ReachCapabilityRevision.endpoint(name, revision).equals(tool.getEndpointPath())) return null;
        byte[] payload = failure.getResponseBodyAsByteArray();
        if (payload.length == 0 || payload.length > 4096) return null;
        try {
            var body = METADATA_MAPPER.readTree(payload);
            if (body == null || !body.isObject() || body.size() != 3 || !body.path("success").isBoolean()
                    || body.path("success").booleanValue() || !ReachBusinessRefusal.CODE.equals(body.path("code").textValue())) return null;
            String message = body.path("publicMessage").textValue();
            return ReachBusinessRefusal.isPublicMessage(message) ? message.trim() : null;
        } catch (java.io.IOException invalid) {
            return null;
        }
    }

    private void validateAssetReference(BusinessMethodDefinition definition, Map<String, Object> constraints) {
        Map<String, Object> facts = Map.of("expectedAssetId", definition.asset().getId(),
                "expectedAcceptedRevisionId", definition.revision().getId(),
                "expectedBusinessContractHash", definition.revision().getContractHash(),
                "expectedBindingHash", definition.revision().getBindingHash());
        for (var fact : facts.entrySet()) {
            Object supplied = constraints.get(fact.getKey());
            if (fact.getValue() instanceof Long && supplied instanceof Number) {
                try { supplied = Long.parseLong(supplied.toString()); }
                catch (NumberFormatException invalid) { throw assetChanged(); }
            }
            if (constraints.containsKey(fact.getKey()) && !Objects.equals(fact.getValue(), supplied)) {
                throw assetChanged();
            }
        }
    }

    private CapabilityInvocationPolicyException bindingChanged() {
        return new CapabilityInvocationPolicyException("BUSINESS_METHOD_EXECUTION_BINDING_CHANGED",
                CapabilityInvocationFailureCategory.POLICY_REJECTED,
                "业务方法的连接或凭据修订已变化，请重新核对并验证");
    }

    private CapabilityInvocationPolicyException assetChanged() {
        return new CapabilityInvocationPolicyException("BUSINESS_METHOD_PUBLISHED_ASSET_CHANGED",
                CapabilityInvocationFailureCategory.POLICY_REJECTED,
                "业务方法接纳修订已变化，请重新校验并发布 Workflow");
    }

    /**
     * This constraint is created only by the attested Console→Runtime path. It never
     * converts the platform session into a business identity; the subsequent signed
     * SDK invocation therefore has project credentials and no user/role claims.
     */
    private void validateConsoleInvocation(ToolDefinitionEntity tool,
                                           CapabilityInvocationRequest request,
                                           Map<String, Object> constraints) {
        if (!Boolean.TRUE.equals(booleanValue(constraints.get(CONSOLE_INVOCATION_FIELD)))) {
            return;
        }
        sourceContractGuard.validateConsoleAcceptedBusinessMethod(tool, constraints);
        if (Boolean.TRUE.equals(booleanValue(constraints.get("requireUserIdentity")))
                || ConsoleBusinessMethodDeclaration.requiresBusinessIdentity(tool, METADATA_MAPPER)) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_BUSINESS_IDENTITY_REQUIRED",
                    CapabilityInvocationFailureCategory.IDENTITY_REQUIRED,
                    "该业务方法要求真实业务用户身份。请发布并绑定助手，再从业务系统以员工身份打开嵌入对话进行验证");
        }
        Map<String, Object> context = request.context();
        if (!context.isEmpty()) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_CONSOLE_IDENTITY_FORBIDDEN",
                    CapabilityInvocationFailureCategory.POLICY_REJECTED,
                    "控制台试调用不允许携带业务身份或上下文");
        }
        if (registrySecurityService == null || !StringUtils.hasText(tool.getProjectCode())
                || registrySecurityService.findPrimaryActiveCredential(tool.getProjectCode())
                .filter(credential -> StringUtils.hasText(credential.getAppKey())
                        && StringUtils.hasText(credential.getAppSecret()))
                .isEmpty()) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_PROJECT_CREDENTIAL_REQUIRED",
                    CapabilityInvocationFailureCategory.CONFIGURATION_INVALID,
                    "项目签名凭证不可用");
        }
    }

    private ConsoleBusinessMethodInputValidator.ValidationResult validateConsoleInput(ToolDefinitionEntity tool,
                                                                                       Map<String, Object> input,
                                                                                       Map<String, Object> constraints) {
        if (!Boolean.TRUE.equals(booleanValue(constraints.get(CONSOLE_INVOCATION_FIELD)))
                && !Boolean.TRUE.equals(booleanValue(constraints.get(WorkflowReadOnlyTrialPolicy.STUDIO_CONSTRAINT)))) {
            return ConsoleBusinessMethodInputValidator.ValidationResult.empty();
        }
        try {
            return ConsoleBusinessMethodInputValidator.validate(tool, input);
        } catch (ConsoleBusinessMethodInputValidator.InvalidInputException invalid) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_INPUT_INVALID",
                    CapabilityInvocationFailureCategory.POLICY_REJECTED,
                    invalid.getMessage(), invalid.safeMetadata());
        } catch (IllegalArgumentException invalidDeclaration) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_INPUT_CONTRACT_INVALID",
                    CapabilityInvocationFailureCategory.CONFIGURATION_INVALID,
                    "业务方法参数声明不可用于控制台试调用",
                    Map.of("inputDiagnostics", List.of(Map.of("path", "input", "reason", "DECLARATION_INVALID"))));
        }
    }

    private void validateStudioInvocation(ToolDefinitionEntity tool, CapabilityInvocationRequest request,
                                          Map<String, Object> constraints) {
        if (!Boolean.TRUE.equals(booleanValue(constraints.get(WorkflowReadOnlyTrialPolicy.STUDIO_CONSTRAINT)))) return;
        sourceContractGuard.validateConsoleAcceptedBusinessMethod(tool, constraints);
        Map<String, Object> context = request.context();
        if (!context.keySet().equals(java.util.Set.of("tenantId"))
                || !Objects.equals(tool.getProjectCode(), context.get("tenantId"))
                || !Objects.equals(tool.getQualifiedName(), constraints.get("expectedQualifiedName"))
                || !Objects.equals(tool.getProjectCode(), constraints.get("expectedProjectCode"))
                || !Boolean.TRUE.equals(booleanValue(constraints.get("requireSignedInvocation")))) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_STUDIO_PROJECT_IDENTITY_REQUIRED",
                    CapabilityInvocationFailureCategory.IDENTITY_REQUIRED,
                    "Studio 只读试运行要求与业务方法一致的签名项目范围，不接受业务用户身份");
        }
        if (!"READ_ONLY".equals(tool.getSideEffect())) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_STUDIO_READ_ONLY_REQUIRED",
                    CapabilityInvocationFailureCategory.POLICY_REJECTED,
                    "Studio 只读试运行只允许明确 READ_ONLY 的业务方法");
        }
        if (ConsoleBusinessMethodDeclaration.requiresBusinessIdentity(tool, METADATA_MAPPER)) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_BUSINESS_IDENTITY_REQUIRED",
                    CapabilityInvocationFailureCategory.IDENTITY_REQUIRED,
                    "业务方法要求真实业务用户身份。请发布并绑定助手，再从业务系统以员工身份打开嵌入对话进行验证");
        }
        if (registrySecurityService == null || registrySecurityService.findPrimaryActiveCredential(tool.getProjectCode())
                .filter(credential -> StringUtils.hasText(credential.getAppKey()) && StringUtils.hasText(credential.getAppSecret())).isEmpty()) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_PROJECT_CREDENTIAL_REQUIRED",
                    CapabilityInvocationFailureCategory.CONFIGURATION_INVALID,
                    "项目签名凭证不可用");
        }
    }

    private void validateInvocationConstraints(CapabilityInvocationRequest request,
                                               Map<String, Object> invocationMetadata) {
        Map<String, Object> constraints = request.constraints();
        if (!Boolean.TRUE.equals(booleanValue(constraints.get("requireSignedInvocation")))) {
            return;
        }
        Object rawHeaders = invocationMetadata.get("headers");
        if (!(rawHeaders instanceof Map<?, ?> headers)
                || !headers.containsKey(ReachAiInvocationToken.HEADER_NAME)) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_SIGNED_IDENTITY_REQUIRED",
                    CapabilityInvocationFailureCategory.IDENTITY_REQUIRED, "Tool invocation requires a signed business identity");
        }
    }


    private void applyInvocationResult(Map<String, Object> response, Map<String, Object> invoked) {
        Object businessBody = invoked == null ? null : invoked.get("body");
        Optional<BusinessResponseEnvelope.Failure> failure = BusinessResponseEnvelope.failure(businessBody);
        response.put("success", failure.isEmpty());
        response.put("data", businessBody);
        response.put("metadata", invoked == null ? Map.of() : invoked);
        failure.ifPresent(value -> {
            response.put("code", "CAPABILITY_BUSINESS_RESPONSE_FAILED");
            response.put("message", value.message());
            if (value.businessCode() != null) {
                response.put("businessCode", value.businessCode());
            }
        });
    }

    private String buildUrl(BusinessMethodDefinition definition, ToolDefinitionEntity tool) {
        String baseUrl = resolveRevisionAwareBaseUrl(definition, tool);
        StringBuilder url = new StringBuilder();
        appendUrlPart(url, baseUrl);
        appendUrlPart(url, tool.getContextPath());
        appendUrlPart(url, tool.getEndpointPath());
        return url.toString();
    }

    private String resolveRevisionAwareBaseUrl(BusinessMethodDefinition definition, ToolDefinitionEntity tool) {
        String owner = definition.serviceCode();
        Object rawRevision = definition.declaration().metadata().get("implementationRevision");
        String revision = rawRevision == null ? null : String.valueOf(rawRevision).trim();
        if (owner == null && !StringUtils.hasText(revision)) return tool.getBaseUrl();

        ProjectInstanceMapper instances = this.projectInstanceMapper;
        if (instances != null) {
            String methodName = definition.asset().getMethodCode();
            LocalDateTime now = LocalDateTime.now();
            var query = Wrappers.<ProjectInstanceEntity>lambdaQuery()
                    .eq(ProjectInstanceEntity::getProjectCode, tool.getProjectCode())
                    .eq(ProjectInstanceEntity::getProjectId, tool.getProjectId())
                    .eq(ProjectInstanceEntity::getStatus, "ONLINE")
                    .gt(ProjectInstanceEntity::getLastHeartbeatAt,
                            now.minusMinutes(CapabilityProjectInstanceOnlineSupport.HEARTBEAT_ONLINE_MINUTES))
                    .orderByDesc(ProjectInstanceEntity::getLastHeartbeatAt)
                    .orderByDesc(ProjectInstanceEntity::getId);
            for (ProjectInstanceEntity instance : instances.selectList(query)) {
                if (!CapabilityProjectInstanceOnlineSupport.isOnline(instance, now)
                        || !StringUtils.hasText(instance.getBaseUrl())) continue;
                String metadata = instance.getMetadataJson();
                try {
                    if (!java.util.Objects.equals(owner, ServicePartitionSupport.instanceServiceCode(metadata))) continue;
                } catch (IllegalArgumentException invalidMetadata) {
                    continue;
                }
                if (!StringUtils.hasText(revision) || matchesMethodRevision(metadata, methodName, revision)) {
                    return instance.getBaseUrl().trim();
                }
            }
        }
        if (owner == null) return tool.getBaseUrl();
        throw new CapabilityInvocationPolicyException("BUSINESS_METHOD_INSTANCE_OFFLINE",
                CapabilityInvocationFailureCategory.CONNECTIVITY,
                "业务方法所属微服务没有匹配的在线实例: " + owner);
    }

    private static boolean matchesMethodRevision(String metadataJson, String methodName, String expectedRevision) {
        try {
            var root = METADATA_MAPPER.readTree(metadataJson);
            var revisions = root == null ? null : root.get("methodRevisions");
            if (revisions == null || !revisions.isObject()) {
                return false;
            }
            var observed = revisions.get(methodName);
            return observed != null && observed.isTextual() && expectedRevision.equals(observed.textValue().trim());
        } catch (Exception ignored) {
            return false;
        }
    }

    private Map<String, Object> invocationMetadata(BusinessMethodDefinition definition, ToolDefinitionEntity tool,
                                                   CapabilityInvocationRequest request) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("qualifiedName", tool.getQualifiedName());
        metadata.put("toolName", tool.getName());
        metadata.put("toolTitle", titleOrName(tool.getTitle(), tool.getName()));
        metadata.put("requestBodyType", nullToEmpty(tool.getRequestBodyType()));
        metadata.put("responseType", nullToEmpty(tool.getResponseType()));
        metadata.put("invocationId", request.invocationId());
        if (request.deadlineEpochMs() != null) metadata.put("deadlineEpochMs", request.deadlineEpochMs());
        if (request.idempotencyKey() != null) metadata.put("idempotencyKey", request.idempotencyKey());
        Map<String, Object> traceContext = request.traceContext();
        if (!traceContext.isEmpty()) {
            metadata.put("traceContext", new LinkedHashMap<>(traceContext));
        }
        String revision = (String) definition.declaration().metadata().get("implementationRevision");
        String name = definition.asset().getMethodCode();
        if (revision != null && !ReachCapabilityRevision.endpoint(name, revision).equals(tool.getEndpointPath())) {
            throw bindingChanged();
        }
        RegistryCredentialEntity credential = registrySecurityService != null && StringUtils.hasText(tool.getProjectCode())
                ? registrySecurityService.findPrimaryActiveCredential(tool.getProjectCode()).orElse(null) : null;
        // A workflow can pin the execution binding even on an unversioned SDK endpoint.
        Map<String, Object> constraints = request.constraints();
        if (constraints.containsKey("expectedExecutionRevision")) {
            String current = BusinessMethodExecutionRevision.of(definition, credential);
            if (current == null || !current.equals(constraints.get("expectedExecutionRevision"))) {
                throw bindingChanged();
            }
        }
        if (credential == null || !StringUtils.hasText(credential.getAppSecret())) {
            if (revision != null) throw bindingChanged();
            return metadata;
        }
        Map<String, Object> context = request.context();
        Map<String, Object> attributes = mapValue(context.get("attributes"));
        ReachAiInvocationClaims claims = ReachAiInvocationClaims.builder()
                .projectCode(tool.getProjectCode())
                .appKey(credential.getAppKey())
                .capabilityName(ReachCapabilityRevision.subject(name, revision))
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
                .route(text(context.get("route")))
                .attributes(attributes == null ? Map.of() : attributes)
                .build();
        String token = ReachAiInvocationToken.sign(credential.getAppSecret(), claims,
                System.currentTimeMillis(), 60);
        metadata.put("headers", Map.of(ReachAiInvocationToken.HEADER_NAME, token));
        return metadata;
    }

    private String titleOrName(String title, String name) {
        return StringUtils.hasText(title) ? title.trim() : nullToEmpty(name);
    }


    private void appendUrlPart(StringBuilder url, String part) {
        if (!StringUtils.hasText(part)) {
            return;
        }
        String value = part.trim();
        if (url.isEmpty()) {
            url.append(trimTrailingSlash(value));
            return;
        }
        url.append('/').append(trimSlashes(value));
    }

    private String trimTrailingSlash(String value) {
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private String trimSlashes(String value) {
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private String appendQuery(String url, Map<String, Object> input) {
        StringBuilder builder = new StringBuilder(url);
        builder.append(url.contains("?") ? '&' : '?');
        boolean first = true;
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            if (!first) {
                builder.append('&');
            }
            first = false;
            builder.append(encode(entry.getKey()))
                    .append('=')
                    .append(encode(String.valueOf(entry.getValue())));
        }
        return builder.toString();
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }


    private String text(Object value) {
        if (value == null) return null;
        String normalized = String.valueOf(value).trim();
        return StringUtils.hasText(normalized) ? normalized : null;
    }

    private Boolean booleanValue(Object value) {
        if (value instanceof Boolean bool) return bool;
        if (value == null) return null;
        if ("true".equalsIgnoreCase(String.valueOf(value))) return true;
        if ("false".equalsIgnoreCase(String.valueOf(value))) return false;
        return null;
    }

    private List<String> stringList(Object value) {
        if (!(value instanceof Iterable<?> iterable)) {
            return List.of();
        }
        java.util.ArrayList<String> result = new java.util.ArrayList<>();
        for (Object item : iterable) {
            if (item != null) result.add(String.valueOf(item));
        }
        return result;
    }
}
