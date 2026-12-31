package com.enterprise.ai.bizindex.domain.dto;

import lombok.Builder;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Builder
public class BizIndexStatsVO {
    private String indexCode;
    private String indexName;
    private long recordCount;
    private long totalVectorCount;
    private long readyCount;
    private long pendingCount;
    private long failedCount;
    private long deletedCount;
    private LocalDateTime lastSyncAt;
    private long searchCount;
    private double avgCostMs;
    private String status;
    private long rebuildReadyCount;
    private long rebuildFailedCount;
}
