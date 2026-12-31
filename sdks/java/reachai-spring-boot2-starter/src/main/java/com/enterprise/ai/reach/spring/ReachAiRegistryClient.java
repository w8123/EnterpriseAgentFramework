package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.auth.ReachAiSignatureHeaders;
import com.enterprise.ai.reach.sdk.auth.ReachAiSigner;
import com.enterprise.ai.reach.sdk.capability.ReachCapabilityDescriptor;
import com.enterprise.ai.reach.sdk.capability.ReachCapabilityParameter;
import com.enterprise.ai.reach.sdk.capability.ReachHttpApiDescriptor;
import com.enterprise.ai.reach.sdk.capability.ReachHttpApiMappingCondition;
import com.enterprise.ai.reach.sdk.capability.ReachHttpApiParameter;
import com.enterprise.ai.reach.sdk.capability.ReachHttpApiRequestBody;
import com.enterprise.ai.reach.sdk.capability.ReachHttpApiResponse;
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.net.InetAddress;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

public class ReachAiRegistryClient {

    private static final Logger log = LoggerFactory.getLogger(ReachAiRegistryClient.class);
    private static final ObjectMapper RECEIPTS = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern SERVICE_CODE_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,63}$");
    static final String DEFAULT_SYNC_SOURCE = "SDK";
    static final String CALLBACK_SYNC_SOURCE = "SDK_CALLBACK";
    static final String ENROLLMENT_TOKEN_HEADER = "X-ReachAI-Registry-Enrollment-Token";

    private final ReachAiRegistryProperties properties;
    private final ReachCapabilityBeanScanner capabilityBeanScanner;
    private final ReachCapabilityInvoker invoker;
    private final ReachAiRegistryTransport transport;
    private final String registryBaseUrl;
    private final String instanceId;
    private final ReachAiRegistryCredentialStore credentialStore;
    private final AtomicBoolean configurationErrorLogged = new AtomicBoolean(false);
    private final AtomicBoolean registrationConfirmed = new AtomicBoolean(false);

    public ReachAiRegistryClient(ReachAiRegistryProperties properties,
                                 ReachCapabilityBeanScanner capabilityBeanScanner) {
        this(properties, capabilityBeanScanner, new ReachAiHttpRegistryTransport());
    }

    public ReachAiRegistryClient(ReachAiRegistryProperties properties,
                                 ReachCapabilityBeanScanner capabilityBeanScanner,
                                 ReachAiRegistryTransport transport) {
        this(properties, capabilityBeanScanner, transport, null);
    }

    ReachAiRegistryClient(ReachAiRegistryProperties properties, ReachCapabilityBeanScanner capabilityBeanScanner,
                          ReachAiRegistryTransport transport, ReachCapabilityInvoker invoker) {
        this.properties = properties;
        this.capabilityBeanScanner = capabilityBeanScanner;
        this.invoker = invoker;
        this.transport = transport;
        this.credentialStore = new ReachAiRegistryCredentialStore(properties);
        this.credentialStore.loadIntoProperties();
        this.registryBaseUrl = trimTrailingSlash(properties == null ? null : properties.getRegistry().getUrl());
        this.instanceId = resolveInstanceId();
    }

    public ReachAiRegistryProperties getProperties() {
        return properties;
    }

    public List<ReachCapabilityDescriptor> capabilities() {
        return capabilityBeanScanner == null
                ? Collections.<ReachCapabilityDescriptor>emptyList()
                : capabilityBeanScanner.scan();
    }

    public List<ReachHttpApiDescriptor> httpApis() {
        return capabilityBeanScanner == null
                ? Collections.<ReachHttpApiDescriptor>emptyList()
                : capabilityBeanScanner.scanHttpApis();
    }

    public void registerAndSync() {
        if (!isConfigured()) {
            logConfigurationErrorIfNecessary("registerAndSync");
            return;
        }
        try {
            registerProject();
            heartbeat();
            registrationConfirmed.set(true);
        } catch (Exception e) {
            registrationConfirmed.set(false);
            log.warn("[ReachAI Registry] registerAndSync failed project={} registryUrl={} error={}",
                    properties.getProject().getCode(), properties.getRegistry().getUrl(), e.toString());
        }
    }

    public void heartbeat() {
        if (!isConfigured()) {
            logConfigurationErrorIfNecessary("heartbeat");
            return;
        }
        post("/api/registry/projects/{projectCode}/instances/heartbeat", heartbeatBody());
    }

    public void markOffline() {
        if (!isConfigured()) {
            log.debug("[ReachAI Registry] skip markOffline because configuration is incomplete");
            return;
        }
        try {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("instanceId", instanceId);
            post("/api/registry/projects/{projectCode}/instances/offline", body);
            registrationConfirmed.set(false);
        } catch (Exception e) {
            log.warn("[ReachAI Registry] markOffline failed project={} registryUrl={} error={}",
                    properties.getProject().getCode(), properties.getRegistry().getUrl(), e.toString());
        }
    }

    boolean registrationConfirmed() { return registrationConfirmed.get(); }

    void heartbeatOrRetryRegistration() {
        if (registrationConfirmed.get()) {
            heartbeat();
            return;
        }
        registerProject();
        heartbeat();
        registrationConfirmed.set(true);
    }

    public ManualCapabilitySyncResponse scanAndSyncCapabilities() {
        return scanAndSyncCapabilities(DEFAULT_SYNC_SOURCE);
    }

    ManualCapabilitySyncResponse scanAndSyncCapabilitiesFromPlatformCallback() {
        return scanAndSyncCapabilities(CALLBACK_SYNC_SOURCE);
    }

    private ManualCapabilitySyncResponse scanAndSyncCapabilities(String source) {
        if (!isConfigured()) {
            throw new IllegalStateException("ReachAI registry configuration is incomplete: " + configurationProblems());
        }
        if (!properties.getCapability().isScanBeans() || capabilityBeanScanner == null) {
            throw new ScanDisabledException();
        }
        ReachCapabilityBeanScanner.ScanResult scan = capabilityBeanScanner.scanResult();
        List<ReachCapabilityDescriptor> descriptors = scan.getBusinessMethods();
        List<ReachHttpApiDescriptor> httpApis = scan.getHttpApis();
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("syncId", UUID.randomUUID().toString());
        body.put("source", source);
        String serviceCode = normalizedServiceCode();
        if (serviceCode != null) {
            body.put("serviceCode", serviceCode);
        }
        body.put("capabilities", capabilityRegistrations(descriptors));
        body.put("httpApis", httpApiRegistrations(httpApis));
        String response = post("/api/registry/projects/{projectCode}/capabilities/sync", body);
        verifyCapabilityReceipt(response, descriptors.size(), httpApis.size());
        return new ManualCapabilitySyncResponse(instanceId, descriptors.size(), httpApis.size(), response);
    }

    private void verifyCapabilityReceipt(String response, int methods, int httpApis) {
        JsonNode receipt;
        try {
            receipt = response == null ? null : RECEIPTS.readTree(response);
        } catch (java.io.IOException invalid) {
            // Do not propagate parser excerpts from a response that may contain business data.
            throw invalidCapabilityReceipt();
        }
        if (receipt == null || !receipt.isObject()) throw invalidCapabilityReceipt();
        JsonNode snapshot = receipt.path("syncId");
        JsonNode projectId = receipt.path("projectId");
        JsonNode http = receipt.path("httpApis");
        // A repeated inventory can legitimately reference an earlier snapshot.
        if (receipt.has("success") || receipt.has("code") || receipt.has("data")
                || !properties.getProject().getCode().equals(receipt.path("projectCode").textValue())
                || !projectId.isIntegralNumber() || !projectId.canConvertToLong() || projectId.longValue() <= 0
                || !StringUtils.hasText(snapshot.textValue()) || snapshot.textValue().length() > 64
                || !matchesCount(receipt.path("received"), methods)
                || !http.path("supported").booleanValue()
                || !matchesCount(http.path("received"), httpApis)
                || !matchesCount(http.path("observed"), httpApis)) {
            throw invalidCapabilityReceipt();
        }
    }

    private static boolean matchesCount(JsonNode count, int expected) {
        return count.isIntegralNumber() && count.canConvertToInt() && count.intValue() == expected;
    }

    private static IllegalStateException invalidCapabilityReceipt() {
        // Startup follows the existing heartbeat backoff for an unconfirmed transport response.
        String message = "Invalid ReachAI capability sync receipt";
        return new IllegalStateException(message, new java.net.ProtocolException(message));
    }

    List<Map<String, Object>> capabilityRegistrations(List<ReachCapabilityDescriptor> capabilities) {
        List<Map<String, Object>> registrations = new ArrayList<Map<String, Object>>();
        for (ReachCapabilityDescriptor descriptor : capabilities) {
            if (descriptor == null || !StringUtils.hasText(descriptor.getName())) {
                throw new IllegalStateException("Incomplete business method inventory");
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("name", descriptor.getName());
            item.put("title", descriptor.getTitle());
            item.put("description", descriptor.getDescription());
            item.put("httpMethod", "POST");
            item.put("baseUrl", defaultString(properties.getProject().getBaseUrl(), ""));
            item.put("contextPath", defaultString(properties.getProject().getContextPath(), ""));
            String revision = descriptor.getImplementationRevision();
            String endpointPath = revision == null
                    ? "/reachai/capabilities/" + urlEncodePathSegment(descriptor.getName()) + "/invoke"
                    : com.enterprise.ai.reach.sdk.capability.ReachCapabilityRevision.endpoint(descriptor.getName(), revision);
            item.put("endpointPath", endpointPath);
            item.put("requestBodyType", "java.util.Map");
            item.put("responseType", descriptor.getReturnType());
            item.put("sideEffect", descriptor.getSideEffect() == null ? "WRITE" : descriptor.getSideEffect().name());
            item.put("enabled", Boolean.TRUE);
            item.put("parameters", parameterRegistrations(descriptor.getParameters()));
            item.put("metadata", capabilityMetadata(descriptor));
            registrations.add(item);
        }
        return registrations;
    }

    List<Map<String, Object>> httpApiRegistrations(List<ReachHttpApiDescriptor> httpApis) {
        List<Map<String, Object>> registrations = new ArrayList<Map<String, Object>>();
        String serviceCode = normalizedServiceCode();
        for (ReachHttpApiDescriptor descriptor : httpApis) {
            if (descriptor == null || !StringUtils.hasText(descriptor.getSourceKey())) {
                throw new IllegalStateException("Incomplete HTTP API inventory");
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("sourceKey", partitionHttpSourceKey(serviceCode, descriptor.getSourceKey()));
            item.put("sourceLocation", descriptor.getSourceLocation());
            item.put("businessGroups", descriptor.getBusinessGroups());
            item.put("httpMethod", descriptor.getHttpMethod());
            item.put("contextPath", defaultString(properties.getProject().getContextPath(), ""));
            item.put("endpointPath", descriptor.getEndpointPath());
            item.put("consumes", descriptor.getConsumes());
            item.put("produces", descriptor.getProduces());
            item.put("mappingConditions", mappingConditionRegistrations(descriptor.getMappingConditions()));
            item.put("parameters", httpParameterRegistrations(descriptor.getParameters()));
            item.put("requestBody", requestBodyRegistration(descriptor.getRequestBody()));
            item.put("responses", responseRegistrations(descriptor.getResponses()));
            item.put("authenticationState", descriptor.getAuthenticationState());
            item.put("authenticationSchemes", descriptor.getAuthenticationSchemes());
            item.put("requiredHeaderNames", descriptor.getRequiredHeaderNames());
            item.put("sideEffect", descriptor.getSideEffect());
            registrations.add(item);
        }
        return registrations;
    }

    private String partitionHttpSourceKey(String serviceCode, String rawKey) {
        if (serviceCode == null || rawKey == null) {
            return rawKey;
        }
        String prefix = "mvc@" + serviceCode + ":";
        if (rawKey.startsWith(prefix)) {
            return rawKey;
        }
        return prefix + (rawKey.startsWith("mvc:") ? rawKey.substring(4) : rawKey);
    }

    private List<Map<String, Object>> mappingConditionRegistrations(List<ReachHttpApiMappingCondition> conditions) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (conditions == null) {
            return out;
        }
        for (ReachHttpApiMappingCondition condition : conditions) {
            if (condition == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("kind", condition.getKind());
            item.put("name", condition.getName());
            item.put("operator", condition.getOperator());
            item.put("value", condition.getValue());
            out.add(item);
        }
        return out;
    }

    private List<Map<String, Object>> httpParameterRegistrations(List<ReachHttpApiParameter> parameters) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (parameters == null) {
            return out;
        }
        for (ReachHttpApiParameter parameter : parameters) {
            if (parameter == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("name", parameter.getName());
            item.put("location", parameter.getLocation());
            item.put("required", parameter.isRequired());
            item.put("schema", parameter.getSchema());
            item.put("contentTypes", parameter.getContentTypes());
            out.add(item);
        }
        return out;
    }

    private Map<String, Object> requestBodyRegistration(ReachHttpApiRequestBody requestBody) {
        if (requestBody == null) {
            return null;
        }
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("location", "BODY");
        item.put("required", requestBody.isRequired());
        item.put("schema", requestBody.getSchema());
        item.put("contentTypes", requestBody.getContentTypes());
        return item;
    }

    private List<Map<String, Object>> responseRegistrations(List<ReachHttpApiResponse> responses) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (responses == null) {
            return out;
        }
        for (ReachHttpApiResponse response : responses) {
            if (response == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("status", response.getStatus());
            item.put("schema", response.getSchema());
            item.put("contentTypes", response.getContentTypes());
            out.add(item);
        }
        return out;
    }

    private List<Map<String, Object>> parameterRegistrations(List<ReachCapabilityParameter> parameters) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (parameters == null) {
            return out;
        }
        for (ReachCapabilityParameter parameter : parameters) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("name", parameter.getName());
            item.put("type", parameter.getType());
            item.put("description", parameter.getDescription());
            item.put("required", parameter.isRequired());
            item.put("location", "BODY");
            Map<String, Object> metadata = new LinkedHashMap<String, Object>();
            metadata.put("example", parameter.getExample());
            metadata.put("sourceHint", parameter.getSourceHint());
            metadata.put("dictType", parameter.getDictType());
            metadata.put("sensitive", parameter.isSensitive());
            if (StringUtils.hasText(parameter.getItemsType())) {
                metadata.put("itemsType", parameter.getItemsType());
            }
            if (parameter.isOpenObject()) {
                metadata.put("openObject", true);
            }
            item.put("metadata", metadata);
            out.add(item);
        }
        return out;
    }

    private Map<String, Object> capabilityMetadata(ReachCapabilityDescriptor descriptor) {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("assetType", descriptor.getAssetType().name());
        metadata.put("declared", Boolean.TRUE);
        metadata.put("source", "ReachCapability");
        metadata.put("domain", descriptor.getDomain());
        metadata.put("module", descriptor.getModule());
        metadata.put("tags", descriptor.getTags());
        metadata.put("requiredRoles", descriptor.getRequiredRoles());
        if (descriptor.isBusinessIdentityRequired()) {
            metadata.put("businessIdentityRequired", true);
        }
        metadata.put("timeoutMs", descriptor.getTimeoutMs());
        metadata.put("retryLimit", descriptor.getRetryLimit());
        metadata.put("className", descriptor.getClassName());
        metadata.put("methodName", descriptor.getMethodName());
        if (descriptor.getImplementationRevision() != null) metadata.put("implementationRevision", descriptor.getImplementationRevision());
        metadata.put("invokeProtocol", "REACHAI_CAPABILITY_HTTP");
        return metadata;
    }

    Map<String, Object> heartbeatBody() {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put("runtimePlacement", "CAPABILITY_HOST");
        metadata.put("sdkLanguage", "java");
        metadata.put("runtimeTypes", Collections.singletonList("SPRING_BOOT2_CAPABILITY_HOST"));
        metadata.put("supportsGraph", Boolean.FALSE);
        metadata.put("supportsTools", Boolean.TRUE);
        metadata.put("supportsWorkflow", Boolean.FALSE);
        String serviceCode = normalizedServiceCode();
        if (serviceCode != null) {
            metadata.put("serviceCode", serviceCode);
            metadata.put("contextPath", defaultString(properties.getProject().getContextPath(), ""));
        }
        if (invoker != null) {
            try {
                metadata.put("methodRevisions", invoker.methodRevisions());
            } catch (RuntimeException unavailable) {
                log.warn("[ReachAI Registry] cannot report versioned method routes for instance={} error={}",
                        instanceId, unavailable.toString());
            }
        }

        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("instanceId", instanceId);
        body.put("baseUrl", defaultString(properties.getProject().getBaseUrl(), ""));
        body.put("host", hostName());
        body.put("sdkVersion", sdkVersion());
        body.put("metadata", metadata);
        return body;
    }

    private synchronized void registerProject() {
        credentialStore.prepareForRegistration();
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("projectCode", properties.getProject().getCode());
        body.put("name", defaultString(properties.getProject().getName(), properties.getProject().getCode()));
        body.put("environment", defaultString(properties.getProject().getEnvironment(), "default"));
        body.put("owner", defaultString(properties.getProject().getOwner(), ""));
        body.put("visibility", defaultString(properties.getProject().getVisibility(), "PRIVATE"));
        body.put("baseUrl", defaultString(properties.getProject().getBaseUrl(), ""));
        body.put("contextPath", defaultString(properties.getProject().getContextPath(), ""));
        String serviceCode = normalizedServiceCode();
        if (serviceCode != null) {
            body.put("metadata", Collections.<String, Object>singletonMap("serviceCode", serviceCode));
        }
        if (properties.getEmbed().getAllowedOrigins() != null && !properties.getEmbed().getAllowedOrigins().isEmpty()) {
            body.put("allowedOrigins", properties.getEmbed().getAllowedOrigins());
        }
        if (properties.getEmbed().getAllowedAgentIds() != null && !properties.getEmbed().getAllowedAgentIds().isEmpty()) {
            body.put("allowedAgentIds", properties.getEmbed().getAllowedAgentIds());
        }
        if (properties.getEmbed().getTokenTtlSeconds() != null && properties.getEmbed().getTokenTtlSeconds() > 0) {
            body.put("tokenTtlSeconds", properties.getEmbed().getTokenTtlSeconds());
        }
        boolean enrollment = !credentialsConfigured() && StringUtils.hasText(properties.getRegistry().getEnrollmentToken());
        String response = transportExchange("POST", "/api/registry/projects/register", body, enrollment);
        if (enrollment) {
            credentialStore.persistFromRegistrationResponse(response);
        }
    }

    private String post(String uriTemplate, Object body) {
        return transportExchange("POST", uriTemplate, body, false);
    }

    private String transportExchange(String method, String uriTemplate, Object body, boolean enrollment) {
        try {
            return transport.exchange(method, registryBaseUrl + expandProjectCode(uriTemplate),
                    requestHeaders(enrollment), body);
        } catch (Exception e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    private Map<String, String> requestHeaders(boolean enrollment) {
        if (enrollment) {
            Map<String, String> headers = new LinkedHashMap<String, String>();
            headers.put(ENROLLMENT_TOKEN_HEADER, properties.getRegistry().getEnrollmentToken().trim());
            return headers;
        }
        return signedHeaders();
    }

    private Map<String, String> signedHeaders() {
        ReachAiSignatureHeaders signatureHeaders = ReachAiSigner.sign(clientConfig());
        return signatureHeaders.toHttpHeaders();
    }

    private ReachAiClientConfig clientConfig() {
        return ReachAiClientConfig.builder()
                .endpoint(properties.getRegistry().getUrl())
                .projectCode(properties.getProject().getCode())
                .appKey(defaultString(properties.getRegistry().getAppKey(), properties.getProject().getCode()))
                .appSecret(defaultString(properties.getRegistry().getAppSecret(), ""))
                .build();
    }

    public boolean isConfigured() {
        return configurationProblems().isEmpty();
    }

    public void logConfigurationSummary() {
        if (properties == null) {
            log.error("[ReachAI Registry] config missing: reachai properties are not available");
            return;
        }
        log.info("[ReachAI Registry] config registryEnabled={} registryUrl={} projectCode={} projectName={} baseUrl={} contextPath={} appKeyConfigured={} appSecretConfigured={} enrollmentTokenConfigured={} scanBeans={} scanMode={} heartbeatIntervalMs={}",
                properties.getRegistry().isEnabled(),
                properties.getRegistry().getUrl(),
                properties.getProject().getCode(),
                properties.getProject().getName(),
                properties.getProject().getBaseUrl(),
                properties.getProject().getContextPath(),
                StringUtils.hasText(properties.getRegistry().getAppKey()),
                StringUtils.hasText(properties.getRegistry().getAppSecret()),
                StringUtils.hasText(properties.getRegistry().getEnrollmentToken()),
                properties.getCapability().isScanBeans(),
                properties.getCapability().getScanMode(),
                properties.getRegistry().getHeartbeatIntervalMs());
    }

    public void logConfigurationErrorIfNecessary(String action) {
        List<String> problems = configurationProblems();
        if (problems.isEmpty() || !configurationErrorLogged.compareAndSet(false, true)) {
            return;
        }
        log.error("[ReachAI Registry] skip {} because configuration is incomplete: {}. Set reachai.registry.url and either app-key/app-secret or enrollment-token, plus reachai.project.code; do not log credential values.",
                action, problems);
    }

    List<String> configurationProblems() {
        List<String> problems = new ArrayList<String>();
        if (properties == null) {
            problems.add("reachai properties missing");
            return problems;
        }
        if (!properties.getRegistry().isEnabled()) {
            problems.add("reachai.registry.enabled=false");
            return problems;
        }
        if (!StringUtils.hasText(properties.getRegistry().getUrl())) {
            problems.add("reachai.registry.url missing");
        }
        boolean appKey = StringUtils.hasText(properties.getRegistry().getAppKey());
        boolean appSecret = StringUtils.hasText(properties.getRegistry().getAppSecret());
        if (appKey != appSecret) {
            problems.add("reachai.registry.app-key and app-secret must be configured together");
        }
        if (!appKey && !StringUtils.hasText(properties.getRegistry().getEnrollmentToken())) {
            problems.add("reachai.registry app-key/app-secret or enrollment-token missing");
        }
        if (!StringUtils.hasText(properties.getProject().getCode())) {
            problems.add("reachai.project.code missing");
        }
        String serviceCode = normalizedServiceCode();
        if (serviceCode != null && !SERVICE_CODE_PATTERN.matcher(serviceCode).matches()) {
            problems.add("reachai.project.service-code must match [a-z0-9][a-z0-9._-]{0,63}");
        }
        return problems;
    }

    private String normalizedServiceCode() {
        String raw = properties == null ? null : properties.getProject().getServiceCode();
        return StringUtils.hasText(raw) ? raw.trim().toLowerCase(Locale.ROOT) : null;
    }

    private String expandProjectCode(String uriTemplate) {
        return uriTemplate.replace("{projectCode}", urlEncode(properties.getProject().getCode()));
    }

    private String urlEncode(String text) {
        try {
            return URLEncoder.encode(text, "UTF-8");
        } catch (Exception e) {
            throw new IllegalArgumentException("projectCode encoding failed", e);
        }
    }

    private String urlEncodePathSegment(String text) {
        return urlEncode(text).replace("+", "%20");
    }

    private String resolveInstanceId() {
        if (properties != null && StringUtils.hasText(properties.getProject().getInstanceId())) {
            return properties.getProject().getInstanceId().trim();
        }
        String host = hostName();
        String serviceCode = normalizedServiceCode();
        if (serviceCode != null && SERVICE_CODE_PATTERN.matcher(serviceCode).matches()) {
            String hostPrefix = host.substring(0, Math.min(host.length(), Math.max(1, 90 - serviceCode.length())));
            return serviceCode + ":" + hostPrefix + ":" + UUID.randomUUID();
        }
        return host.substring(0, Math.min(host.length(), 91)) + ":" + UUID.randomUUID();
    }

    private String trimTrailingSlash(String url) {
        if (url == null) {
            return "";
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private String sdkVersion() {
        String version = ReachAiRegistryClient.class.getPackage().getImplementationVersion();
        return version == null ? "dev" : version;
    }

    private String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown-host";
        }
    }

    private String defaultString(String value, String fallback) {
        return StringUtils.hasText(value) ? value : fallback;
    }

    private boolean credentialsConfigured() {
        return StringUtils.hasText(properties.getRegistry().getAppKey())
                && StringUtils.hasText(properties.getRegistry().getAppSecret());
    }

    public static final class ScanDisabledException extends IllegalStateException {
        ScanDisabledException() {
            super("ReachAI capability scanning is disabled or unavailable");
        }
    }

    public static class ManualCapabilitySyncResponse {
        private final String instanceId;
        private final int capabilityCount;
        private final int httpApiCount;
        private final String registryResponse;

        ManualCapabilitySyncResponse(String instanceId, int capabilityCount, int httpApiCount, String registryResponse) {
            this.instanceId = instanceId;
            this.capabilityCount = capabilityCount;
            this.httpApiCount = httpApiCount;
            this.registryResponse = registryResponse;
        }

        public String getInstanceId() {
            return instanceId;
        }

        public int getCapabilityCount() {
            return capabilityCount;
        }

        public int getHttpApiCount() {
            return httpApiCount;
        }

        public String getRegistryResponse() {
            return registryResponse;
        }
    }
}
