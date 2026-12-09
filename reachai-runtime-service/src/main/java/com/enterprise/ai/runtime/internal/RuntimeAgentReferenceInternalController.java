package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.agent.RuntimeAgentToolReferenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class RuntimeAgentReferenceInternalController {

    private final RuntimeAgentToolReferenceService service;

    @GetMapping("/internal/runtime/agent-tool-references")
    public ResponseEntity<List<AgentToolReferenceView>> listAgentToolReferences() {
        return ResponseEntity.ok(service.listAgentToolReferences().stream()
                .map(ref -> new AgentToolReferenceView(
                        ref.agentId(),
                        ref.agentName(),
                        ref.tools()))
                .toList());
    }

    @GetMapping("/internal/runtime/skill-agent-bindings/{skillId}")
    public ResponseEntity<List<SkillAgentBindingView>> listSkillAgentBindings(@PathVariable("skillId") Long skillId) {
        return ResponseEntity.ok(service.listActiveSkillBindings(skillId).stream()
                .map(ref -> new SkillAgentBindingView(
                        ref.agentId(),
                        ref.agentName(),
                        ref.projectCode(),
                        ref.agentConfigVersionId(),
                        ref.skillVersionId(),
                        ref.version(),
                        ref.activationMode(),
                        ref.enabled()))
                .toList());
    }

    public record AgentToolReferenceView(String agentId, String agentName, List<String> tools) {
    }

    public record SkillAgentBindingView(
            String agentId,
            String agentName,
            String projectCode,
            Long agentConfigVersionId,
            Long skillVersionId,
            String version,
            String activationMode,
            boolean enabled) {
    }
}
