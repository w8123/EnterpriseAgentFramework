package com.enterprise.ai.capability.catalog.scan;

import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectMapper;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.CapabilitySyncLogMapper;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.enterprise.ai.reach.sdk.auth.ReachAiSignatureHeaders;
import com.enterprise.ai.reach.sdk.auth.ReachAiSigner;
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.ResourceAccessException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


@Service
@RequiredArgsConstructor
public class CapabilitySdkSyncTriggerService {
    private static final ObjectMapper RESPONSE_JSON = new ObjectMapper();

    private final ScanProjectMapper scanProjectMapper;
    private final ProjectInstanceMapper instanceMapper;
    private final RegistrySecurityService registrySecurityService;
    private final RestTemplateBuilder restTemplateBuilder;
    private final CapabilitySyncLogMapper syncLogMapper;

    public SdkSyncTriggerResponse triggerScan(Long projectId) {
        ScanProjectEntity project = scanProjectMapper.selectById(projectId);
        if (project == null) {
            throw new IllegalArgumentException("Scan project does not exist: " + projectId);
        }
        List<CapabilitySdkCallbackTarget> targets = CapabilitySdkCallbackTarget.resolveAll(project, instanceMapper);
        if (targets.isEmpty()) {
            throw new IllegalStateException("No online SDK instance found for project: " + project.getProjectCode());
        }
        RegistryCredentialEntity credential = registrySecurityService
                .findPrimaryActiveCredential(project.getProjectCode())
                .orElseThrow(() -> new IllegalStateException(
                        "No active SDK registry credential found for project: " + project.getProjectCode()));
        CapabilitySdkCallbackTarget first = targets.get(0);
        // Each callback lease encloses the documented 120s SDK lease.
        RestTemplate restTemplate = restTemplateBuilder.connectTimeout(Duration.ofSeconds(5))
                .readTimeout(Duration.ofSeconds(125)).build();
        if (targets.size() == 1) {
            VerifiedCallback initial = invoke(project, credential, first, restTemplate);
            return new SdkSyncTriggerResponse(project.getId(), project.getProjectCode(), first.instance().getInstanceId(),
                    first.url(), initial.capabilityCount(), initial.body());
        }

        List<Map<String, Object>> serviceResults = new ArrayList<>(targets.size());
        int totalCapabilities = 0;
        int totalHttpApis = 0;
        for (CapabilitySdkCallbackTarget target : targets) {
            VerifiedCallback result = invoke(project, credential, target, restTemplate);
            totalCapabilities += result.capabilityCount();
            totalHttpApis += result.httpApiCount();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("serviceCode", target.serviceCode());
            entry.put("instanceId", target.instance().getInstanceId());
            entry.put("targetUrl", target.url());
            entry.put("capabilityCount", result.capabilityCount());
            entry.put("httpApiCount", result.httpApiCount());
            entry.put("response", result.body());
            serviceResults.add(entry);
        }
        Map<String, Object> aggregated = new LinkedHashMap<>();
        aggregated.put("capabilityCount", totalCapabilities);
        aggregated.put("httpApiCount", totalHttpApis);
        aggregated.put("serviceCount", targets.size());
        aggregated.put("services", serviceResults);
        return new SdkSyncTriggerResponse(project.getId(), project.getProjectCode(), null, null,
                totalCapabilities, aggregated);
    }

    private record VerifiedCallback(Map<String, Object> body, int capabilityCount, int httpApiCount) { }

    private VerifiedCallback invoke(ScanProjectEntity project, RegistryCredentialEntity credential,
                                    CapabilitySdkCallbackTarget target, RestTemplate restTemplate) {
        ProjectInstanceEntity instance = target.instance();
        String targetUrl = target.url();
        if (targetUrl == null) throw new IllegalStateException("SDK instance baseUrl is empty for project: " + project.getProjectCode());
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("schema", "reachai.registry-capability-scan-request.v1");
        requestBody.put("projectId", project.getId());
        requestBody.put("projectCode", project.getProjectCode());
        HttpEntity<Map<String, Object>> request = new HttpEntity<>(requestBody,
                signedHeaders(project, credential, targetUrl));
        try {
            LocalDateTime startedAt = LocalDateTime.now().withNano(0); // last_seen_at is stored to seconds
            ResponseEntity<?> response = restTemplate.exchange(targetUrl, HttpMethod.POST, request, Map.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> body = response.getBody() == null
                    ? Map.of()
                    : new LinkedHashMap<>((Map<String, Object>) response.getBody());
            CallbackReceipt verified = verifiedResponse(body, project, instance, targetUrl);
            String language = CapabilitySdkCallbackTarget.languageHint(instance, RESPONSE_JSON);
            // A callback response alone cannot bind SDK language to a successful platform-side intake.
            boolean bound = StringUtils.hasText(language) && CapabilityProjectInstanceOnlineSupport.isOnline(instance)
                    && verified.syncId().equals(syncLogMapper.observedSnapshot(project.getId(), project.getProjectCode(),
                    verified.syncId(), verified.methods(), startedAt));
            syncLogMapper.recordVerifiedCallback(project.getId(), project.getProjectCode(), targetUrl,
                    instance.getInstanceId(), bound ? language : null, bound ? verified.syncId() : null);
            return new VerifiedCallback(body, verified.methods(), verified.httpApis());
        } catch (RestClientResponseException ex) {
            throw downstreamHttpFailure(targetUrl, ex);
        } catch (ResourceAccessException ex) {
            Throwable cause = ex.getMostSpecificCause();
            if (cause instanceof java.net.SocketTimeoutException
                    || cause instanceof java.net.http.HttpTimeoutException
                    || cause instanceof java.util.concurrent.TimeoutException) {
                throw syncRequestFailure(
                        "SDK_SYNC_TIMEOUT",
                        targetUrl,
                        "等待业务系统同步回执超时，当前无法确认同步结果。请先核对实例心跳、最近的能力快照和变更记录，"
                                + "再决定是否重新同步。大批量同步时请检查服务处理耗时和网关超时设置。",
                        ex);
            }
            throw syncRequestFailure(
                    "SDK_SYNC_TARGET_UNREACHABLE",
                    targetUrl,
                    "ReachAI 无法连接业务系统同步接口 " + targetUrl
                            + "。请检查 reachai.project.base-url 是否为 ReachAI 服务端可达地址；"
                            + "分机、容器或集群部署不要使用 localhost，并检查网关路由、防火墙和连接超时。",
                    ex);
        } catch (RestClientException ex) {
            throw syncRequestFailure(
                    "SDK_SYNC_REQUEST_FAILED",
                    targetUrl,
                    "ReachAI 调用业务系统同步接口失败 " + targetUrl + "：" + ex.getMessage(),
                    ex);
        }
    }

    private record CallbackReceipt(String syncId, int methods, int httpApis) { }

    /** HTTP 200 alone cannot prove that the business callback reached the Starter and Registry. */
    private CallbackReceipt verifiedResponse(Map<String, Object> body, ScanProjectEntity project,
                                                  ProjectInstanceEntity instance, String targetUrl) {
        JsonNode root = RESPONSE_JSON.valueToTree(body);
        if (explicitFailure(root)) {
            throw syncRequestFailure("SDK_SYNC_BUSINESS_FAILED", targetUrl,
                    "业务系统返回同步失败；尚不能确认本次同步回执。请核对业务服务日志与来源记录，超时不代表平台已回滚。", null);
        }
        JsonNode nativeResponse = root.path("success").asBoolean(false) && root.path("data").isObject()
                ? root.path("data") : root;
        if (!nativeResponse.isObject() || explicitFailure(nativeResponse)
                || !instance.getInstanceId().equals(nativeResponse.path("instanceId").asText())
                || !nonNegativeCount(nativeResponse.get("capabilityCount"))
                || !nonNegativeCount(nativeResponse.get("httpApiCount"))
                || !nativeResponse.path("registryResponse").isTextual()) throw invalidResponse(targetUrl);
        JsonNode receipt;
        try {
            receipt = RESPONSE_JSON.readTree(nativeResponse.path("registryResponse").asText());
        } catch (Exception invalidJson) {
            // Do not retain the parser exception: its source excerpt could contain business data.
            throw invalidResponse(targetUrl);
        }
        int methods = nativeResponse.path("capabilityCount").intValue();
        int httpApis = nativeResponse.path("httpApiCount").intValue();
        if (receipt == null || !receipt.isObject() || explicitFailure(receipt)
                || !receipt.path("syncId").isTextual() || !StringUtils.hasText(receipt.path("syncId").asText())
                || receipt.path("syncId").asText().length() > 64
                || !receipt.path("projectId").isIntegralNumber()
                || receipt.path("projectId").longValue() != project.getId()
                || !project.getProjectCode().equals(receipt.path("projectCode").asText())
                || !nonNegativeCount(receipt.get("received")) || receipt.path("received").intValue() != methods) {
            throw invalidResponse(targetUrl);
        }
        JsonNode inventory = receipt.path("httpApis");
        if (!inventory.path("supported").isBoolean()
                || httpApis > 0 && !inventory.path("supported").booleanValue()
                || !nonNegativeCount(inventory.get("received"))
                || !nonNegativeCount(inventory.get("observed"))
                || inventory.path("received").intValue() != httpApis
                || inventory.path("observed").intValue() != httpApis) throw invalidResponse(targetUrl);
        return new CallbackReceipt(receipt.path("syncId").textValue(), methods, httpApis);
    }

    private boolean nonNegativeCount(JsonNode value) {
        return value != null && value.isIntegralNumber() && value.canConvertToInt() && value.intValue() >= 0;
    }

    private boolean explicitFailure(JsonNode value) {
        if (value.path("success").isBoolean() && !value.path("success").booleanValue()) return true;
        if (value.hasNonNull("errorCode") && !"0".equals(value.path("errorCode").asText())) return true;
        if (!value.hasNonNull("code")) return false;
        String code = value.path("code").asText();
        return !"0".equals(code) && !"200".equals(code);
    }

    private SdkSyncRequestException invalidResponse(String targetUrl) {
        return syncRequestFailure("SDK_SYNC_RESPONSE_INVALID", targetUrl,
                "业务系统未返回可验证的 Starter 同步回执，或项目、实例、接口数量不一致；请检查业务服务日志与来源记录。", null);
    }

    private SdkSyncRequestException downstreamHttpFailure(String targetUrl,
                                                          RestClientResponseException ex) {
        int status = ex.getStatusCode().value();
        if (status == 409 && ex.getResponseHeaders() != null
                && "SDK_SCAN_DISABLED".equals(ex.getResponseHeaders().getFirst("X-ReachAI-Registry-Error"))) {
            return syncRequestFailure("SDK_SCAN_DISABLED", targetUrl,
                    "业务服务已关闭扫描或未配置扫描器，未上报清单。请检查 reachai.capability.scan-beans 和 Starter 配置。", ex);
        }
        if (status == 401 || status == 403) {
            return syncRequestFailure(
                    "SDK_SYNC_AUTH_REJECTED",
                    targetUrl,
                    "业务系统返回 HTTP " + status + "。请确认业务登录/JWT和 CSRF 已允许 POST "
                            + targetUrl
                            + " 到达 ReachAI Starter Controller；同时保留 Starter 签名校验，并确认项目 appKey/appSecret 一致。",
                    ex);
        }
        if (status == 404 || status == 405) {
            return syncRequestFailure(
                    "SDK_SYNC_ROUTE_NOT_FOUND",
                    targetUrl,
                    "业务系统返回 HTTP " + status + "。请检查 reachai.project.base-url、context-path，"
                            + "以及网关是否已将 /reachai/registry/** 转发到 Starter 所在业务服务并允许 POST。",
                    ex);
        }
        return syncRequestFailure(
                "SDK_SYNC_DOWNSTREAM_ERROR",
                targetUrl,
                "业务系统同步接口 " + targetUrl + " 返回 HTTP " + status
                        + "。请查看业务系统和网关日志中的同一请求时间点。",
                ex);
    }

    private SdkSyncRequestException syncRequestFailure(String code,
                                                       String targetUrl,
                                                       String message,
                                                       Throwable cause) {
        return new SdkSyncRequestException(code, targetUrl, message, cause);
    }

    private HttpHeaders signedHeaders(ScanProjectEntity project,
                                      RegistryCredentialEntity credential,
                                      String targetUrl) {
        ReachAiSignatureHeaders signatureHeaders = ReachAiSigner.sign(ReachAiClientConfig.builder()
                .endpoint(targetUrl)
                .projectCode(project.getProjectCode())
                .appKey(credential.getAppKey())
                .appSecret(credential.getAppSecret())
                .build());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        signatureHeaders.toHttpHeaders().forEach(headers::set);
        return headers;
    }

    public record SdkSyncTriggerResponse(
            Long projectId,
            String projectCode,
            String instanceId,
            String targetUrl,
            int capabilityCount,
            Map<String, Object> businessResponse
    ) {
    }

    public static class SdkSyncRequestException extends IllegalStateException {

        private final String code;
        private final String targetUrl;

        public SdkSyncRequestException(String code, String targetUrl, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
            this.targetUrl = targetUrl;
        }

        public String code() {
            return code;
        }

        public String targetUrl() {
            return targetUrl;
        }
    }
}
