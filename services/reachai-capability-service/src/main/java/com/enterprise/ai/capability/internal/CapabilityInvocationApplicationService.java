package com.enterprise.ai.capability.internal;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/** Typed Capability application boundary: resolve -> policy -> invoke -> classify -> audit-safe result. */
@Service
public class CapabilityInvocationApplicationService {

    private final CapabilityInvocationAssetResolver assetResolver;
    private final CapabilityInvocationPolicyChain policyChain;
    private final CapabilityInvokerRegistry invokerRegistry;

    public CapabilityInvocationApplicationService(CapabilityInvocationAssetResolver assetResolver,
                                                  CapabilityInvocationPolicyChain policyChain,
                                                  CapabilityInvokerRegistry invokerRegistry) {
        this.assetResolver = assetResolver;
        this.policyChain = policyChain;
        this.invokerRegistry = invokerRegistry;
    }

    public CapabilityInvocationResponse invoke(CapabilityInvocationRequest request) {
        long startedAt = System.currentTimeMillis();
        CapabilityInvocationAsset asset = null;
        try {
            asset = assetResolver.require(request.qualifiedName());
            policyChain.validate(request, asset, startedAt);
            Map<String, Object> invoked = invokerRegistry.invoke(asset, request);
            Map<String, Object> correlated = new LinkedHashMap<>(invoked == null ? Map.of() : invoked);
            correlated.putIfAbsent("toolName", asset.name());
            correlated.putIfAbsent("toolTitle", asset.title());
            correlated.put("latencyMs", elapsedSince(startedAt));
            correlated.putIfAbsent("attempt", 1);
            CapabilityInvocationResponse response;
            try {
                response = CapabilityInvocationResponse.fromInvokerResult(request, correlated);
            } catch (IllegalArgumentException malformed) {
                return failed(request, asset, "CAPABILITY_RESPONSE_INVALID", "Invalid capability result",
                        CapabilityInvocationFailureCategory.RESPONSE_INVALID, false, startedAt);
            }
            if (response.status() == CapabilityInvocationStatus.TECHNICAL_FAILED
                    && response.failureCategory() == CapabilityInvocationFailureCategory.INTERNAL
                    && Boolean.FALSE.equals(correlated.get("success"))) {
                return failed(request, asset, text(correlated.get("code"), "CAPABILITY_RESPONSE_INVALID"),
                        "Capability invoker returned an invalid response",
                        CapabilityInvocationFailureCategory.RESPONSE_INVALID, false, startedAt);
            }
            return response;
        } catch (CapabilityInvocationPolicyException rejected) {
            return failed(request, asset, rejected.code(), rejected.getMessage(),
                    rejected.category(), false, startedAt, rejected.safeMetadata());
        } catch (IllegalStateException invalid) {
            return failed(request, asset, "CAPABILITY_TOOL_EXECUTION_REJECTED",
                    "业务能力配置不可用，请检查项目接入和调用配置。",
                    CapabilityInvocationFailureCategory.CONFIGURATION_INVALID, false, startedAt);
        } catch (RuntimeException failure) {
            CapabilityInvocationFailureCategory category = technicalCategory(failure);
            boolean retryable = category == CapabilityInvocationFailureCategory.TIMEOUT
                    || category == CapabilityInvocationFailureCategory.CONNECTIVITY;
            return failed(request, asset, "CAPABILITY_TOOL_EXECUTION_FAILED",
                    CapabilityFailureMessages.technicalFailure(failure, category),
                    category, retryable, startedAt);
        }
    }

    private CapabilityInvocationResponse failed(CapabilityInvocationRequest request,
                                                CapabilityInvocationAsset asset,
                                                String code,
                                                String message,
                                                CapabilityInvocationFailureCategory category,
                                                boolean retryable,
                                                long startedAt) {
        return failed(request, asset, code, message, category, retryable, startedAt, Map.of());
    }

    private CapabilityInvocationResponse failed(CapabilityInvocationRequest request,
                                                CapabilityInvocationAsset asset,
                                                String code,
                                                String message,
                                                CapabilityInvocationFailureCategory category,
                                                boolean retryable,
                                                long startedAt,
                                                Map<String, Object> safeMetadata) {
        CapabilityInvocationStatus status = isRejected(category)
                ? CapabilityInvocationStatus.REJECTED
                : CapabilityInvocationStatus.TECHNICAL_FAILED;
        return new CapabilityInvocationResponse(
                CapabilityInvocationRequest.CONTRACT_VERSION,
                request.invocationId(),
                request.qualifiedName(),
                asset == null ? null : asset.name(),
                asset == null ? null : asset.title(),
                status,
                false,
                null,
                code,
                safeFailureMessage(message),
                category,
                retryable,
                elapsedSince(startedAt),
                1,
                null,
                safeMetadata);
    }

    private static boolean isRejected(CapabilityInvocationFailureCategory category) {
        return category == CapabilityInvocationFailureCategory.NOT_FOUND
                || category == CapabilityInvocationFailureCategory.DISABLED
                || category == CapabilityInvocationFailureCategory.POLICY_REJECTED
                || category == CapabilityInvocationFailureCategory.IDENTITY_REQUIRED
                || category == CapabilityInvocationFailureCategory.CONFIGURATION_INVALID;
    }

    private static CapabilityInvocationFailureCategory technicalCategory(Throwable failure) {
        boolean connectivity = false;
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 8; depth++, current = current.getCause()) {
            if (current instanceof java.net.SocketTimeoutException
                    || current instanceof java.net.http.HttpTimeoutException
                    || current instanceof java.util.concurrent.TimeoutException) {
                return CapabilityInvocationFailureCategory.TIMEOUT;
            }
            if (current instanceof java.net.SocketException || current instanceof java.net.UnknownHostException
                    || current instanceof java.nio.channels.UnresolvedAddressException) {
                connectivity = true;
            }
        }
        return connectivity ? CapabilityInvocationFailureCategory.CONNECTIVITY
                : CapabilityInvocationFailureCategory.INTERNAL;
    }

    private static String safeFailureMessage(String value) {
        if (!StringUtils.hasText(value)) return "Capability invocation failed";
        String safe = value.replace('\r', ' ').replace('\n', ' ').trim();
        return safe.length() <= 500 ? safe : safe.substring(0, 500);
    }

    private static long elapsedSince(long startedAt) {
        return Math.max(0L, System.currentTimeMillis() - startedAt);
    }

    private static String text(Object value, String fallback) {
        if (value == null) return fallback;
        String result = String.valueOf(value).trim();
        return result.isEmpty() ? fallback : result;
    }
}
