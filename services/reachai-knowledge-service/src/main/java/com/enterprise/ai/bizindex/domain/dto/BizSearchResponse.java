package com.enterprise.ai.bizindex.domain.dto;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 控制台检索测试结果。项目 SDK 只接收 {@link BizReceipts.Candidates}。
 */
@Data
@Builder
public class BizSearchResponse {

    /** 搜索结果列表（已按 bizId 去重，取最高分） */
    private List<BizSearchItem> results;

    /** 去重后的结果总数 */
    private int total;

    /** 检索耗时（毫秒） */
    private long costMs;

    /**
     * 单条搜索结果
     */
    @Data
    @Builder
    public static class BizSearchItem {

        /** 业务主键 */
        private String bizId;
        private String sourceVersion;
        private String matchSource;

        /** 业务子类型 */
        private String bizType;

        /** 最高相似度分数 */
        private float score;

        /** 命中的索引文本，仅供控制台核对匹配效果。 */
        private String matchContent;
    }
}
