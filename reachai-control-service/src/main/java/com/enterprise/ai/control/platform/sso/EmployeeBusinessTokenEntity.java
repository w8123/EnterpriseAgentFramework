package com.enterprise.ai.control.platform.sso;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Encrypted business-system token held on behalf of an employee so multi-replica Control clusters
 * and restarts share token state without ever storing plaintext tokens at rest.
 */
@Data
@TableName("control_employee_business_token")
public class EmployeeBusinessTokenEntity {

    @TableId(type = IdType.INPUT)
    private String tokenKey;

    private String tenantId;

    private String projectCode;

    private String externalUserId;

    private String providerCode;

    private String tokenCiphertext;

    private LocalDateTime expiresAt;

    private LocalDateTime updatedAt;
}
