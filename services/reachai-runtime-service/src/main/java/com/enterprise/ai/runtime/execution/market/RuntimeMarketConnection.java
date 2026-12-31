package com.enterprise.ai.runtime.execution.market;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("runtime_market_connection")
public class RuntimeMarketConnection {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String environment;
    private String purpose;
    private String cost;
    private Long operationId;
    private Long versionId;
    private Long entryId;
    private String sourceRevision;
    private String origin;
    private String title;
    private String parametersJson;
    private String grantsJson;
    private Boolean enabled;
    private Long revision;
    private Long connectionRevision;
    private String savedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
