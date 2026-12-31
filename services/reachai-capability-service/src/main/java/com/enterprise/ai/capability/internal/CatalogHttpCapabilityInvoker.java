package com.enterprise.ai.capability.internal;

import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import org.springframework.stereotype.Component;

import java.util.Map;

/** Routes an accepted business method to its signed HTTP executor. */
@Component
public class CatalogHttpCapabilityInvoker implements CapabilityInvoker {

    private final CapabilityToolExecutionService executionService;

    public CatalogHttpCapabilityInvoker(CapabilityToolExecutionService executionService) {
        this.executionService = executionService;
    }

    @Override
    public boolean supports(CapabilityInvocationAsset asset) {
        return asset.source() == CapabilityInvocationAsset.Source.BUSINESS_METHOD
                && "CATALOG_HTTP".equals(asset.executorType());
    }

    @Override
    public Map<String, Object> invoke(CapabilityInvocationAsset asset,
                                      CapabilityInvocationRequest request) {
        if (!asset.qualifiedName().equals(request.qualifiedName())) {
            throw new CapabilityInvocationPolicyException("CAPABILITY_POLICY_QUALIFIED_NAME_MISMATCH",
                    com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory.POLICY_REJECTED,
                    "Invocation target differs from the resolved method");
        }
        return executionService.execute(request);
    }
}
