package com.enterprise.ai.control.config;

import com.enterprise.ai.control.compat.CapabilityCompatibilityProxyController;
import com.enterprise.ai.control.platform.PlatformEmbedOriginPolicy;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;

@Configuration
@RequiredArgsConstructor
public class EmbedOriginInvalidationWiringConfig {

    private final CapabilityCompatibilityProxyController compatibilityProxyController;
    private final PlatformEmbedOriginPolicy embedOriginPolicy;

    @PostConstruct
    void wire() {
        compatibilityProxyController.setProjectMutationHook(embedOriginPolicy::invalidate);
    }
}
