package com.enterprise.ai.control.aicoding.work;

import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskView;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointEntity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.UUID;

/** Only server-authenticated creation and explicit console adoption can change the responsible account. */
@Service
@RequiredArgsConstructor
public class AiWorkAttribution {
    private final AiWorkSourceMapper mapper;

    public void created(PlatformAuthenticatedSession actor, TaskView task) {
        mapper.create("coding", task.taskId(), task.projectId(), task.projectCode(), actor.user().getId(),
                null, null, 0, 0, LocalDateTime.now());
    }

    /** Runtime accepts a managed decision only from the authenticated user who actually started it. */
    public void managed(String taskId, long projectId, String actor, String requestedBy, LocalDateTime now) {
        if (actor == null || !actor.equals(requestedBy) || !actor.matches("[1-9][0-9]*")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "托管执行发起人不匹配");
        }
        mapper.managedOwner(taskId, projectId, Long.parseLong(actor), now);
    }

    /** Commit only the local insert and attribution together. SDK synchronization happens outside this transaction. */
    @org.springframework.transaction.annotation.Transactional
    public void retrofit(String recordCode, long projectId, String projectCode, long userId, LocalDateTime now,
                         Runnable insert) {
        insert.run();
        mapper.create("retrofit", recordCode, projectId, projectCode, userId, null, null, 0, 0, now);
    }

    public void start(ProjectOnboardingCheckpointEntity checkpoint, ObjectNode root, long user, LocalDateTime now) {
        String ref = "batch_" + UUID.randomUUID().toString().replace("-", "");
        root.put("personalBatchId", ref);
        root.put("personalBatchOwner", user);
        mapper.create("onboarding", ref, checkpoint.getProjectId(), checkpoint.getProjectCode(), user,
                null, milestone(checkpoint.getStage(), root).phase(),
                checkpoint.getRevision() + 1, root.path("incrementalRound").asInt(0), now);
    }

    public void adopt(ProjectOnboardingCheckpointEntity checkpoint, ObjectNode root, long user, LocalDateTime now) {
        if (!root.hasNonNull("personalBatchId")) {
            start(checkpoint, root, user, now);
            return;
        }
        if (mapper.takeOver(root.path("personalBatchId").asText(), checkpoint.getProjectId(), user, now) != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "接入提醒已变化，请刷新后核对");
        }
        root.put("personalBatchOwner", user);
    }

    public void progress(ProjectOnboardingCheckpointEntity checkpoint, ObjectNode root, LocalDateTime now) {
        if (root.hasNonNull("personalBatchId")) {
            var current = milestone(checkpoint.getStage(), root);
            mapper.phase(root.get("personalBatchId").asText(), checkpoint.getProjectId(),
                    current.phase(), checkpoint.getRevision(), now, current.completed(), current.selected());
        }
    }

    /** Repeated progress, work log updates and heartbeats are not fresh reports. */
    private record Milestone(String phase, int completed, int selected) {}
    private static Milestone milestone(String stage, JsonNode root) {
        if ("OPENED".equals(stage)) return new Milestone(stage,0,0);
        for (JsonNode item : root.path("pendingRiskItems")) {
            if ("PENDING".equals(item.path("resolution").asText("PENDING"))) return new Milestone("AWAITING_RISK_CONFIRM",0,0);
        }
        if (!"RETROFITTING".equals(stage)) return new Milestone(stage,0,0);
        int selected = 0;
        int done = 0;
        for (JsonNode item : root.path("modules")) {
            if (!item.path("selected").asBoolean() || "OPENED".equals(item.path("status").asText())) continue;
            selected++;
            if ("DONE".equals(item.path("status").asText())) done++;
        }
        return new Milestone(selected > 1 && done * 2 >= selected ? "HALFWAY" : stage, done, selected);
    }
}
