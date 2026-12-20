package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SkillSandboxConfiguration {

    @Bean
    public SkillSandboxExecutor skillSandboxExecutor(SkillSandboxProperties properties, ObjectMapper objectMapper) {
        return switch (properties.backend()) {
            case "sidecar" -> new SidecarHttpSkillSandboxExecutor(properties, objectMapper);
            case "opensandbox" -> new OpenSandboxSkillSandboxExecutor(properties, objectMapper);
            default -> new DisabledSkillSandboxExecutor();
        };
    }
}
