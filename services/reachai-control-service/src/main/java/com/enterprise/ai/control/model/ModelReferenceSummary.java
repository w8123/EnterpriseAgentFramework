package com.enterprise.ai.control.model;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
class ModelReferenceSummary {
    private final RuntimeProxyClient runtime;

    record Target(String id, String name) {}
    record Summary(List<Target> agents, List<Target> workflows, boolean incomplete) {}

    /** A missing category means the viewer cannot read it. An empty visible category is a real zero. */
    private static final class Category {
        final String permission;
        final boolean readable;
        final Map<String, Map<String, Target>> byModel = new HashMap<>();
        boolean incomplete;

        Category(PlatformAuthenticatedSession session, String permission) {
            this.permission = permission;
            readable = session.hasGlobalPermission(permission) || session.permissionGrants().stream()
                    .anyMatch(g -> g.grantsResource(permission, "PROJECT", null, g.scopeValue()));
        }

        void add(PlatformAuthenticatedSession session, RuntimeProxyClient.ModelBinding row) {
            if (!readable || !session.hasResourcePermission(permission, "PROJECT", null, row.projectCode())) return;
            if (!row.complete()) incomplete = true;
            var target = new Target(row.id(), row.name());
            for (String model : row.modelIds()) {
                byModel.computeIfAbsent(model, ignored -> new LinkedHashMap<>()).putIfAbsent(row.id(), target);
            }
        }

        List<Target> matches(String id) {
            return readable ? List.copyOf(byModel.getOrDefault(id, Map.of()).values()) : null;
        }
    }

    List<Map<String, Object>> attach(PlatformAuthenticatedSession session, List<?> visibleModels) {
        var agents = new Category(session, PlatformPermissions.AGENT_READ);
        var workflows = new Category(session, PlatformPermissions.WORKFLOW_READ);
        if (agents.readable || workflows.readable) {
            try {
                var response = runtime.modelReferences();
                var rows = response.getBody();
                if (!response.getStatusCode().is2xxSuccessful() || rows == null) {
                    throw new IllegalStateException("No model reference response");
                }
                for (var row : rows) {
                    switch (row.kind()) {
                        case "AGENT" -> agents.add(session, row);
                        case "WORKFLOW" -> workflows.add(session, row);
                        default -> throw new IllegalArgumentException("Unknown model reference type");
                    }
                }
            } catch (RuntimeException unavailable) {
                // A Runtime outage must never hide models or present an empty inventory as authoritative.
                log.warn("Runtime model reference lookup unavailable ({})", unavailable.getClass().getSimpleName());
                agents.incomplete = true;
                workflows.incomplete = true;
            }
        }
        return visibleModels.stream().map(item -> {
            var model = (Map<?, ?>) item;
            Map<String, Object> copy = new LinkedHashMap<>();
            model.forEach((key, value) -> copy.put((String) key, value));
            String id = (String) model.get("id");
            copy.put("references", new Summary(agents.matches(id), workflows.matches(id),
                    agents.incomplete || workflows.incomplete));
            return copy;
        }).toList();
    }
}
