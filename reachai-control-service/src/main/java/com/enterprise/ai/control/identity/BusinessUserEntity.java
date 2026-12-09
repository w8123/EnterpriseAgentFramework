package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("control_business_user")
public class BusinessUserEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;

    private String globalUserId;

    private String displayName;

    private String email;

    private String mobile;

    private String wecomUserId;

    private String feishuUserId;

    private String status;

    private String source;

    private LocalDateTime lastSeenAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
