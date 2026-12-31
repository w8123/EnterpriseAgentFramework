package com.enterprise.ai.capability.internal;

import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityRegistration;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.capability.catalog.businessmethod.*;
import com.enterprise.ai.capability.catalog.tool.CapabilityParameterContractCodec;
import com.enterprise.ai.capability.registry.CapabilityChangePolicy;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Builds accepted owner facts from the same normalized declarations and hashes as Registry. */
public final class BusinessMethodExecutionFixtures {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final CapabilityChangePolicy POLICY = new CapabilityChangePolicy(JSON);
    private static final BusinessMethodAssetStore HASHES =
            new BusinessMethodAssetStore(null, null, null, null, POLICY, JSON);

    final String qualifiedName;
    long assetId = 9L;
    String title = "查询订单";
    boolean enabled = true;
    String httpMethod = "POST";
    String baseUrl = "http://orders";
    String contextPath = "/api";
    String endpointPath = "/orders/query";
    String sideEffect = "READ_ONLY";
    String parametersJson = "[]";
    Map<String, Object> metadata = Map.of();

    BusinessMethodExecutionFixtures(String qualifiedName) {
        this.qualifiedName = qualifiedName;
    }

    BusinessMethodDefinition definition() {
        String[] parts = qualifiedName.split(":", 2);
        var facts = new java.util.LinkedHashMap<>(metadata);
        facts.put("assetType", "BUSINESS_METHOD");
        var registration = new CapabilityRegistration(parts[1], title, title, httpMethod, baseUrl,
                contextPath, endpointPath, "json", "json", sideEffect, enabled,
                CapabilityParameterContractCodec.parse(JSON, parametersJson), facts);
        return accepted(assetId, parts[0], registration);
    }

    public static BusinessMethodDefinition accepted(long id, String projectCode, CapabilityRegistration registration) {
        var project = new ScanProjectEntity();
        project.setId(7L);
        project.setProjectCode(projectCode);
        var declaration = POLICY.normalize(project, List.of(registration)).get(0);
        var asset = new BusinessMethodAssetEntity();
        asset.setId(id);
        asset.setProjectId(project.getId());
        asset.setProjectCode(projectCode);
        asset.setMethodCode(declaration.name());
        asset.setQualifiedName(projectCode + ":" + declaration.name());
        asset.setInvocationName(BusinessMethodAssetStore.invocationName(projectCode, declaration.name()));
        asset.setSideEffect(declaration.sideEffect());
        asset.setStatus("ACCEPTED");
        asset.setEnabled(declaration.enabled());
        asset.setCreatedAt(LocalDateTime.of(2026, 6, 29, 10, 0));
        asset.setUpdatedAt(LocalDateTime.of(2026, 6, 29, 10, 5));
        var revision = new BusinessMethodRevisionEntity();
        revision.setAssetId(id);
        revision.setId(1L);
        revision.setInvocationHash(POLICY.contractHash(declaration));
        revision.setContractHash(HASHES.businessContractHash(declaration));
        revision.setBindingHash(HASHES.bindingHash(declaration));
        asset.setAcceptedRevisionId(revision.getId());
        return new BusinessMethodDefinition(asset, revision, declaration, projectCode, "READY", null);
    }

    BusinessMethodCatalogService catalog() {
        var catalog = mock(BusinessMethodCatalogService.class);
        when(catalog.find(qualifiedName)).thenAnswer(call -> Optional.of(definition()));
        return catalog;
    }

    String invocationHash() {
        return definition().revision().getInvocationHash();
    }

    String executionRevision() {
        var method = definition();
        var credential = new RegistryCredentialEntity();
        credential.setId(1L);
        credential.setRevision(1L);
        credential.setStatus("ACTIVE");
        credential.setProjectId(method.asset().getProjectId());
        credential.setProjectCode(method.asset().getProjectCode());
        credential.setAppKey("fixture-key");
        credential.setAppSecret("fixture-secret");
        return BusinessMethodExecutionRevision.of(method, credential);
    }
}
