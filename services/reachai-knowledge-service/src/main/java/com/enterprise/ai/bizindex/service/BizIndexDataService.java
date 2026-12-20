package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.dto.BizUpsertRequest;

import java.util.List;

/**
 * 业务索引数据同步服务 —— 结构化数据推送（upsert）、批量同步、删除及索引重建。
 */
public interface BizIndexDataService {

    /** 推送单条结构化业务数据 */
    void upsert(String indexCode, BizUpsertRequest request);

    /** Project-credential variant; the target index must belong to the verified project. */
    void upsertForProject(String projectCode, String indexCode, BizUpsertRequest request);

    /** 批量推送结构化业务数据 */
    void batchUpsert(String indexCode, List<BizUpsertRequest> items);

    /** Project-credential batch variant with mandatory index ownership enforcement. */
    void batchUpsertForProject(String projectCode, String indexCode, List<BizUpsertRequest> items);

    /** 删除单条业务记录（含向量） */
    void deleteRecord(String indexCode, String bizId);

    /** Project-credential delete variant with mandatory index ownership enforcement. */
    void deleteRecordForProject(String projectCode, String indexCode, String bizId);

    /** 重建索引 —— 使用最新模板重新渲染所有记录的 searchText 并批量刷新向量 */
    void rebuild(String indexCode);
}
