package com.enterprise.ai.capability.internal;

import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodDefinition;
import com.enterprise.ai.capability.catalog.httpapi.HttpApiCatalogService;
import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.HttpApiMcpToolContract;
import com.enterprise.ai.common.capability.HttpApiRequestPolicy;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** Resolves owner assets; independent Tool/Kernel stores are no longer invocation fallbacks. */
@Component
public class CapabilityInvocationAssetResolver {
    private final BusinessMethodCatalogService businessMethods;
    private final HttpApiCatalogService httpApis;

    public CapabilityInvocationAssetResolver(BusinessMethodCatalogService businessMethods,
                                             HttpApiCatalogService httpApis) {
        this.businessMethods = java.util.Objects.requireNonNull(businessMethods);
        this.httpApis = java.util.Objects.requireNonNull(httpApis);
    }

    public CapabilityInvocationAsset require(String qualifiedName) {
        if (!StringUtils.hasText(qualifiedName)) throw missing(qualifiedName);
        String trimmed = qualifiedName.trim();
        if (trimmed.startsWith("http-api:")) {
            return requireStarterMvcHttpApi(trimmed);
        }
        var method = businessMethods.find(trimmed).orElseThrow(() -> missing(qualifiedName));
        return businessMethod(method);
    }

    static CapabilityInvocationAsset businessMethod(BusinessMethodDefinition method) {
        var asset = method.asset();
        return new CapabilityInvocationAsset(CapabilityInvocationAsset.Source.BUSINESS_METHOD,
                asset.getQualifiedName(), asset.getInvocationName(), method.declaration().title(),
                asset.getProjectCode(), "CATALOG_HTTP", method.declaration().sideEffect(),
                Boolean.TRUE.equals(asset.getEnabled()));
    }

    private CapabilityInvocationAsset requireStarterMvcHttpApi(String qualifiedName) {
        HttpApiCatalogService.ApiDetail detail = httpApis.detailByQualifiedName(qualifiedName);
        if (detail == null) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_HTTP_API_NOT_FOUND",
                    CapabilityInvocationFailureCategory.NOT_FOUND, "HTTP API not found: " + qualifiedName);
        }
        HttpApiCatalogService.ApiSummary summary = detail.summary();
        if (!HttpApiCatalogService.hasCurrentAcceptance(detail)) {
            throw new CapabilityInvocationPolicyException("HTTP_API_SOURCE_NOT_READY",
                    CapabilityInvocationFailureCategory.POLICY_REJECTED,
                    "HTTP API 来源或已接纳契约尚未就绪: " + qualifiedName);
        }
        if (!HttpApiCatalogService.hasConfirmedStarterMvcSource(detail)) {
            throw new CapabilityInvocationPolicyException("HTTP_API_STARTER_MVC_SOURCE_REQUIRED",
                    CapabilityInvocationFailureCategory.CONFIGURATION_INVALID,
                    "该 HTTP API 不由 Starter MVC 来源托管，请在 Runtime 配置 HTTP 连接");
        }
        String unsupported = HttpApiRequestPolicy.unsupportedReason(detail.acceptedContract());
        if (unsupported != null) {
            throw new CapabilityInvocationPolicyException("HTTP_API_CONTRACT_UNSUPPORTED",
                    CapabilityInvocationFailureCategory.CONFIGURATION_INVALID, unsupported);
        }
        String sideEffect = detail.acceptedContract().path("sideEffect").asText("WRITE");
        String toolName = HttpApiMcpToolContract.defaultToolName(
                summary.httpMethod(), summary.routeTemplate(), summary.qualifiedName());
        return new CapabilityInvocationAsset(CapabilityInvocationAsset.Source.STARTER_MVC_HTTP_API,
                summary.qualifiedName(), toolName,
                summary.httpMethod() + " " + summary.routeTemplate(),
                summary.projectCode(), "STARTER_MVC_HTTP", sideEffect, true);
    }

    private CapabilityInvocationPolicyException missing(String reference) {
        return new CapabilityInvocationPolicyException("CAPABILITY_TOOL_NOT_FOUND",
                CapabilityInvocationFailureCategory.NOT_FOUND, "Business method not found: " + reference);
    }
}
