package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigVersionView;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class RuntimeAgentConfigController {

    private final RuntimeAgentConfigService configService;

    @ExceptionHandler(RuntimeAgentConfigService.HttpApiRiskDowngradeException.class)
    public ResponseEntity<Map<String, Object>> riskDowngrade(RuntimeAgentConfigService.HttpApiRiskDowngradeException rejected) {
        return ResponseEntity.badRequest().body(Map.of("code", "HTTP_API_WORKFLOW_RISK_DOWNGRADE", "message", rejected.getMessage()));
    }

    @GetMapping("/api/agents/{agentId}/config-versions")
    public ResponseEntity<List<AgentConfigVersionView>> list(@PathVariable String agentId) {
        return ResponseEntity.ok(configService.list(agentId));
    }

    @GetMapping("/api/agents/{agentId}/config-versions/history")
    public RuntimeAgentConfigService.VersionPage history(@PathVariable String agentId,
            @org.springframework.web.bind.annotation.RequestParam int page,
            @org.springframework.web.bind.annotation.RequestParam int size) {
        return configService.history(agentId, page, size);
    }

    @GetMapping("/api/agents/{agentId}/config-versions/{versionId}")
    public AgentConfigVersionView detail(@PathVariable String agentId, @PathVariable Long versionId) {
        return configService.detail(agentId, versionId);
    }
}
