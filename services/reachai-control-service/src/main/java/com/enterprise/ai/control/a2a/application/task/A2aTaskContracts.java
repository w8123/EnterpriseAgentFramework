package com.enterprise.ai.control.a2a.application.task;

import com.enterprise.ai.control.a2a.application.port.A2aTaskRepository.OutboxRecord;
import com.enterprise.ai.control.a2a.application.port.A2aTaskRepository.TaskRecord;
import com.enterprise.ai.control.a2a.domain.A2aTaskState;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class A2aTaskContracts {

    static OutboxRecord outbox(TaskRecord task, String eventType, LocalDateTime now, Long messageRefId) {
        String eventId = "outbox_" + UUID.randomUUID().toString().replace("-", "");
        // Only server-generated identifiers belong in the outbox, never the caller's message ID or text.
        String safeRef = "{\"executionId\":\"" + task.executionId() + "\",\"taskId\":\"" + task.taskId() + "\""
                + (messageRefId == null ? "" : ",\"messageRefId\":" + messageRefId) + "}";
        return new OutboxRecord(null, eventId, "A2A_TASK", task.taskId(), eventType,
                safeRef, "PENDING", 0, now, null, null, null, null, now, null, null);
    }

    public record SendCommand(
            String tenant,
            String messageId,
            String contextId,
            String taskId,
            byte[] canonicalMessage,
            String payloadSha256,
            long payloadBytes,
            String safeSummary,
            String safeMetadataJson,
            String contentClassification,
            PartProfile parts,
            List<String> acceptedOutputModes,
            Integer historyLength,
            boolean returnImmediately,
            boolean pushNotificationRequested) {
        public SendCommand {
            canonicalMessage = canonicalMessage == null ? null : canonicalMessage.clone();
            acceptedOutputModes = acceptedOutputModes == null
                    ? List.of() : List.copyOf(acceptedOutputModes);
        }

        @Override
        public byte[] canonicalMessage() {
            return canonicalMessage == null ? null : canonicalMessage.clone();
        }
    }

    public record PartProfile(
            boolean containsText,
            boolean containsRaw,
            boolean containsUrl,
            boolean containsData,
            Set<String> mediaTypes) {
        public PartProfile {
            mediaTypes = mediaTypes == null ? Set.of() : Set.copyOf(mediaTypes);
        }
    }

    public record ListQuery(
            String tenant,
            String contextId,
            A2aTaskState state,
            int pageSize,
            int offset,
            Integer historyLength,
            LocalDateTime statusTimestampAfter,
            boolean includeArtifacts) {
    }

    public record TaskResource(
            String taskId,
            String contextId,
            A2aTaskState state,
            LocalDateTime statusTimestamp,
            List<String> historyCanonicalJson,
            List<String> artifactCanonicalJson) {
        public TaskResource {
            historyCanonicalJson = historyCanonicalJson == null
                    ? List.of() : List.copyOf(historyCanonicalJson);
            artifactCanonicalJson = artifactCanonicalJson == null
                    ? null : List.copyOf(artifactCanonicalJson);
        }
    }

    public record ListResult(
            List<TaskResource> tasks,
            long totalSize,
            int pageSize,
            int offset) {
        public ListResult {
            tasks = tasks == null ? List.of() : List.copyOf(tasks);
        }
    }

    private A2aTaskContracts() {
    }
}
