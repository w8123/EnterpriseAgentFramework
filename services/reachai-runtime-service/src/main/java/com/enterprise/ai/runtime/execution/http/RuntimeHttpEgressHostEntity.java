package com.enterprise.ai.runtime.execution.http;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** One intranet host (optionally scoped by port and project) a platform administrator allowed the platform to call. */
@Data
@TableName("runtime_http_egress_host")
public class RuntimeHttpEgressHostEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String host;
    /** 0 means any non-ReachAI port on this host; 1..65535 restricts to that exact port. */
    private Integer port;
    /** Empty string means global (all projects); non-empty restricts this rule to that exact projectCode. */
    private String projectCode;
    private String note;
    private String createdBy;
    private LocalDateTime createdAt;
}
