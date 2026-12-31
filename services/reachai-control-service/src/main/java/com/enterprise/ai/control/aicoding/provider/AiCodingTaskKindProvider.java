package com.enterprise.ai.control.aicoding.provider;

import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.ArtifactApplyResult;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.ArtifactEnvelope;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.ReadinessItem;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskContract;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskDescriptor;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskRequiredResource;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.VerificationGuideItem;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

public interface AiCodingTaskKindProvider {

    String kind();

    TaskContract contract();

    JsonNode buildContext(TaskDescriptor task);

    default JsonNode materializeContext(
            TaskDescriptor task,
            JsonNode contextSnapshot,
            String publicBaseUrl) {
        return contextSnapshot;
    }

    List<ReadinessItem> readiness(TaskDescriptor task);

    default List<ReadinessItem> readiness(
            TaskDescriptor task,
            JsonNode applicationResult) {
        return readiness(task);
    }

    default List<String> acceptanceReadinessKeys() {
        return List.of();
    }

    /** Use immutable task scope for optional checks. Never infer scope from an uploaded report. */
    default List<String> acceptanceReadinessKeys(TaskDescriptor task) {
        return acceptanceReadinessKeys();
    }

    /** Whether an applied acceptance report may select a server-verified trace. */
    default boolean allowsAcceptanceTraceSelection() {
        return false;
    }

    default List<TaskRequiredResource> requiredResources(
            TaskDescriptor task,
            String publicBaseUrl) {
        return List.of();
    }

    default List<VerificationGuideItem> verificationGuide(TaskDescriptor task) {
        return List.of();
    }

    default JsonNode requestVerification(
            TaskDescriptor task,
            String verificationKey) {
        throw new IllegalArgumentException(
                "unsupported verificationKey for " + kind() + ": "
                        + verificationKey);
    }

    ArtifactApplyResult applyArtifact(TaskDescriptor task, ArtifactEnvelope artifact);
}
