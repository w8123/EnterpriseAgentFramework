package com.enterprise.ai.control.resources;

import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Map;

/** Validates the current Model owner record behind a project resource binding. */
@Component
@RequiredArgsConstructor
public class GrantedProjectModelCatalog {
    private final ControlModelCatalogClient modelCatalogClient;

    /** Resolve an explicitly granted SDK model against the owner's current project and instance state. */
    public String resolveGrantedProjectModel(String projectCode, String grantedId) {
        return resolve(projectCode,grantedId,"LLM");
    }
    public String resolve(String projectCode,String grantedId,String type) {
        if (!java.util.Set.of("LLM","OCR","ASR","TTS").contains(type)) throw new IllegalArgumentException("Unsupported operation");
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(grantedId))
            throw new IllegalArgumentException("Missing project model binding");
        var response = modelCatalogClient.get(grantedId);
        if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null
                || !Integer.valueOf(200).equals(response.getBody().get("code"))
                || !(response.getBody().get("data") instanceof Map<?, ?> model)
                || !grantedId.equals(model.get("id")) || !"ACTIVE".equals(model.get("status"))
                || !type.equals(model.get("modelType")) || !model.containsKey("projectCode")
                || !(model.get("projectCode") == null || projectCode.equals(model.get("projectCode")))) {
            throw new IllegalArgumentException("Granted model is unavailable in this project");
        }
        return grantedId;
    }
}
