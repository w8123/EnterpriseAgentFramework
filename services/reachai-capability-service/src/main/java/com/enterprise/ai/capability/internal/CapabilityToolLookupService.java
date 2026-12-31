package com.enterprise.ai.capability.internal;

import com.enterprise.ai.agent.capability.catalog.tool.definition.ToolDefinitionEntity;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodCatalogService;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodInvocationProjection;
import com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodExecutionRevision;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class CapabilityToolLookupService {

    private final BusinessMethodCatalogService businessMethods;
    private final RegistrySecurityService registrySecurity;

    public Map<String, Object> getToolDefinition(String qualifiedName) {
        if (!StringUtils.hasText(qualifiedName)) {
            throw new IllegalArgumentException("Tool definition not found: " + qualifiedName);
        }
        var method = businessMethods.find(qualifiedName.trim())
                .orElseThrow(() -> new IllegalArgumentException("Business method not found: " + qualifiedName.trim()));
        return describe(method, registrySecurity.findPrimaryActiveCredential(method.asset().getProjectCode()).orElse(null));
    }

    public Map<String, Map<String, Object>> definitions(long id, String code, List<String> names) {
        if (names.isEmpty()) return Map.of();
        var credential = registrySecurity.findPrimaryActiveCredential(code).orElse(null);
        var result = new LinkedHashMap<String, Map<String, Object>>();
        for (var method : businessMethods.findByQualifiedNames(id, code, names)) {
            var row = describe(method, credential);
            row.keySet().retainAll(List.of("projectId", "projectCode", "assetType", "enabled", "sourceAvailability",
                    "qualifiedName", "contractHash", "sideEffect", "name", "parametersJson",
                    "title", "description", "executionRevision", "assetId", "createTime"));
            result.put(method.asset().getQualifiedName(), row);
        }
        return result;
    }

    private Map<String, Object> describe(com.enterprise.ai.capability.catalog.businessmethod.BusinessMethodDefinition method,
                                         com.enterprise.ai.agent.registry.RegistryCredentialEntity credential) {
        Map<String, Object> result = toMap(BusinessMethodInvocationProjection.from(method));
        result.put("assetId", method.asset().getId());
        result.put("acceptedRevisionId", method.revision().getId());
        if (method.declaration().metadata().containsKey("implementationRevision")) {
            result.put("implementationRevision", method.declaration().metadata().get("implementationRevision"));
        }
        result.put("businessContractHash", method.revision().getContractHash());
        result.put("bindingHash", method.revision().getBindingHash());
        result.put("contractHash", method.revision().getInvocationHash());
        result.put("executionRevision", BusinessMethodExecutionRevision.of(method, credential));
        result.put("sourceAvailability", method.sourceAvailability());
        return result;
    }

    private Map<String, Object> toMap(ToolDefinitionEntity entity) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", entity.getName());
        body.put("title", entity.getTitle());
        body.put("description", entity.getDescription());
        body.put("capabilityMetadataJson", entity.getCapabilityMetadataJson());
        body.put("parametersJson", entity.getParametersJson());
        body.put("source", entity.getSource());
        body.put("assetType", entity.getAssetType());
        body.put("sourceLocation", entity.getSourceLocation());
        body.put("httpMethod", entity.getHttpMethod());
        body.put("baseUrl", entity.getBaseUrl());
        body.put("contextPath", entity.getContextPath());
        body.put("endpointPath", entity.getEndpointPath());
        body.put("requestBodyType", entity.getRequestBodyType());
        body.put("responseType", entity.getResponseType());
        body.put("projectId", entity.getProjectId());
        body.put("projectCode", entity.getProjectCode());
        body.put("qualifiedName", entity.getQualifiedName());
        body.put("enabled", entity.getEnabled());
        body.put("sideEffect", entity.getSideEffect());
        body.put("createTime", String.valueOf(entity.getCreateTime()));
        body.put("updateTime", String.valueOf(entity.getUpdateTime()));
        return body;
    }
}
