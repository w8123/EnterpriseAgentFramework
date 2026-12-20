package com.enterprise.ai.control.platform;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Control-owned multi-instance employee portal ticket and session state, keyed strictly
 * by SHA-256 {@code token_digest} (raw bearer tokens and tickets are never stored).
 */
@Data
@TableName("control_employee_portal_session")
public class EmployeePortalSessionEntity {

    @TableId(value = "token_digest", type = IdType.INPUT)
    private String tokenDigest;

    /** {@code TICKET} (single-use exchange ticket) or {@code SESSION} (live portal bearer session). */
    private String entryKind;

    private String tenantId;

    private String projectCode;

    private String externalUserId;

    private Long businessUserId;

    private String sessionJson;

    private LocalDateTime expiresAt;

    private LocalDateTime revokedAt;

    private LocalDateTime createdAt;

    private LocalDateTime lastAccessedAt;
}
