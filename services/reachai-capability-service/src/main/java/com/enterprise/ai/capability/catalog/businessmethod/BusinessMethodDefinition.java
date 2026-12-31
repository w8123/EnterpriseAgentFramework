package com.enterprise.ai.capability.catalog.businessmethod;

import com.enterprise.ai.agent.registry.RegistryContracts.CapabilityRegistration;

import java.util.Objects;

/** An owner read, including its immutable accepted source and current source availability. */
public record BusinessMethodDefinition(BusinessMethodAssetEntity asset,
                                       BusinessMethodRevisionEntity revision,
                                       CapabilityRegistration declaration,
                                       String projectName,
                                       String sourceAvailability,
                                       String serviceCode) {
    /** Lightweight evidence used by both the detail and the project directory. No credentials or invocation grant. */
    public record Observation(Long projectId, String projectCode, String sourceHash, String acceptedHash, String availability) {}

    public static String sourceAvailability(Long projectId, String projectCode, String assetProjectCode,
                                            String assetStatus, String invocationHash, Observation source) {
        if (source == null) return "SOURCE_UNKNOWN";
        if (!Objects.equals(projectCode, assetProjectCode) || !Objects.equals(projectId, source.projectId())
                || !Objects.equals(assetProjectCode, source.projectCode())) return "CONTRACT_DRIFT";
        if (source.sourceHash() == null || "REMOVED".equals(assetStatus)) return "SOURCE_MISSING";
        if (!source.sourceHash().equals(invocationHash) || !source.sourceHash().equals(source.acceptedHash())
                || !"READY".equals(source.availability())) return "CONTRACT_DRIFT";
        return "READY";
    }
}
