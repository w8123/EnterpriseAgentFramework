package com.enterprise.ai.control.aicoding.security;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.control.aicoding.application.AiCodingTaskProperties;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskValues.ActivationStatus;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskValues.ExecutionStatus;
import com.enterprise.ai.control.aicoding.persistence.AiCodingTaskEntity;
import com.enterprise.ai.control.aicoding.persistence.AiCodingTaskHandoffEntity;
import com.enterprise.ai.control.aicoding.persistence.AiCodingTaskHandoffMapper;
import com.enterprise.ai.control.aicoding.persistence.AiCodingTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class AiCodingTaskTokenGuard {

    private final AiCodingTaskMapper taskMapper;
    private final AiCodingTaskHandoffMapper handoffMapper;
    private final AiCodingTaskProperties properties;

    /** Session reference written when a platform AI connection claims a task over MCP. */
    public static String connectionSessionRef(long connectionId) {
        if (connectionId <= 0) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "invalid connection");
        return "mcp-connection:" + connectionId;
    }

    /** Recheck connection ownership, expiration and task state before renewing the lease. */
    public AiCodingTaskHandoffEntity requireConnectionTaskAccess(String taskId, long connectionId) {
        String sessionRef = connectionSessionRef(connectionId);
        String normalizedTaskId = requireText(taskId, "taskId");
        AiCodingTaskHandoffEntity handoff = handoffMapper.selectOne(
                Wrappers.<AiCodingTaskHandoffEntity>lambdaQuery()
                        .eq(AiCodingTaskHandoffEntity::getTaskId, normalizedTaskId)
                        .eq(AiCodingTaskHandoffEntity::getClientSessionRef, sessionRef)
                        .eq(AiCodingTaskHandoffEntity::getActivationStatus,
                                ActivationStatus.ACTIVATED.name())
                        .isNull(AiCodingTaskHandoffEntity::getClosedAt)
                        .orderByDesc(AiCodingTaskHandoffEntity::getActivatedAt)
                        .last("LIMIT 1"));
        if (handoff == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "this connection has not claimed the task; claim it with the one-time code first");
        }
        LocalDateTime now = LocalDateTime.now();
        if (handoff.getTokenExpiresAt() == null || !handoff.getTokenExpiresAt().isAfter(now)) {
            throw new ResponseStatusException(HttpStatus.GONE, "task claim has expired; issue a new claim code");
        }
        AiCodingTaskEntity task = taskMapper.selectById(normalizedTaskId);
        if (task == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "task not found");
        }
        ExecutionStatus executionStatus = ExecutionStatus.valueOf(task.getExecutionStatus());
        if (!executionStatus.acceptsClientAccess()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    executionStatus.terminal()
                            ? "task is already terminal"
                            : "task is waiting for ReachAI acceptance");
        }
        LocalDateTime leaseExpiresAt = now.plus(properties.getConnectionLease());
        int touched = handoffMapper.update(
                null,
                Wrappers.<AiCodingTaskHandoffEntity>lambdaUpdate()
                        .eq(AiCodingTaskHandoffEntity::getHandoffId, handoff.getHandoffId())
                        .eq(AiCodingTaskHandoffEntity::getClientSessionRef, sessionRef)
                        .eq(AiCodingTaskHandoffEntity::getActivationStatus,
                                ActivationStatus.ACTIVATED.name())
                        .isNull(AiCodingTaskHandoffEntity::getClosedAt)
                        .gt(AiCodingTaskHandoffEntity::getTokenExpiresAt, now)
                        .set(AiCodingTaskHandoffEntity::getLastSeenAt, now)
                        .set(AiCodingTaskHandoffEntity::getLeaseExpiresAt, leaseExpiresAt)
                        .set(AiCodingTaskHandoffEntity::getUpdatedAt, now));
        if (touched != 1) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "task claim was revoked while the request was processed");
        }
        handoff.setLastSeenAt(now);
        handoff.setLeaseExpiresAt(leaseExpiresAt);
        handoff.setUpdatedAt(now);
        return handoff;
    }

    private static String requireText(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    field + " is required");
        }
        return value.trim();
    }
}
