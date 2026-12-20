package com.enterprise.ai.control.client.capability;

import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

/**
 * Global Feign interceptor in Control that signs any unsigned {@code /internal/capability/**}
 * request (such as {@code CapabilityProxyClient} embed policy and tool definition calls)
 * without touching public {@code /api/registry/**} or non-Capability Feign clients.
 */
@Component
public class CapabilityInternalAuthFeignInterceptor implements RequestInterceptor {

    private final InternalServiceAuthSigner signer;

    @Autowired
    public CapabilityInternalAuthFeignInterceptor(@Nullable InternalServiceAuthSigner signer) {
        this.signer = signer;
    }

    @Override
    public void apply(RequestTemplate template) {
        CapabilityProjectOnboardingFeignConfig.signCapabilityInternalRequest(template, signer);
    }
}
