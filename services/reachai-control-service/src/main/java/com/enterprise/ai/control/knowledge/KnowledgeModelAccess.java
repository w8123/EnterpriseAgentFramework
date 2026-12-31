package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.ResourceAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Verify the selected instance server-side without requiring or exposing model administration. */
@Component
@RequiredArgsConstructor
final class KnowledgeModelAccess {
    private final ResourceAccessService resources;
    private final ControlModelCatalogClient models;

    void requireIndexModel(PlatformAuthenticatedSession actor, String project, String id, String type) {
        if (id == null || !id.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择有效的 " + type + " 模型实例");
        var response = models.get(id);
        if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null
                || !(response.getBody().get("data") instanceof Map<?, ?> model)
                || !id.equals(model.get("id")) || !type.equals(model.get("modelType"))
                || !"ACTIVE".equals(model.get("status"))) throw unavailable();
        Object owner = model.get("projectCode");
        if (owner == null || owner instanceof String s && s.isBlank()) {
            if (!actor.hasGlobalPermission(PlatformPermissions.MODEL_MANAGE)
                    && !resources.allows(actor, "MODEL", id, "USE")) throw unavailable();
        } else if (!project.equals(owner)
                || !actor.hasResourcePermission(PlatformPermissions.MODEL_READ, "PROJECT", null, project)) {
            throw unavailable();
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "当前项目不可使用该索引模型");
    }

    void require(PlatformAuthenticatedSession actor, String id, String type) {
        if (id == null || !id.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择有效的 " + type + " 模型实例");
        }
        if (!resources.allows(actor, "MODEL", id, "USE")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未获准使用该模型实例");
        }
        var response = models.get(id);
        if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null
                || !(response.getBody().get("data") instanceof Map<?, ?> model)
                || !id.equals(model.get("id")) || !type.equals(model.get("modelType"))
                || !"ACTIVE".equals(model.get("status"))
                || model.get("projectCode") != null && !(model.get("projectCode") instanceof String code && code.isBlank())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "独立知识库所选模型不可用");
        }
    }
}
