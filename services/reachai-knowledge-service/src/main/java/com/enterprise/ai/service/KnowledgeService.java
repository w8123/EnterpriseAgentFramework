package com.enterprise.ai.service;

import com.enterprise.ai.domain.dto.*;
import com.enterprise.ai.domain.entity.KnowledgeBase;

import java.util.List;

/**
 * 知识库管理服务接口
 */
public interface KnowledgeService {

    /**
     * 导入文本块到知识库（embedding + 入向量库 + 存 MySQL）
     */
    void importChunks(KnowledgeImportRequest request);

    /**
     * 工作流文本原子分阶段覆盖写入（含内容摘要幂等快速返回）
     */
    com.enterprise.ai.service.impl.KnowledgeIndexWriteService.WorkflowUpsertOutcome upsertWorkflowText(
            com.enterprise.ai.service.impl.KnowledgeIndexWriteService.WorkflowUpsertCommand command);

    /**
     * 根据知识库编码列表解析 KnowledgeBase 实体。
     * 若为空，返回全部已启用的知识库。
     */
    List<KnowledgeBase> resolveKnowledgeBases(List<String> codes);

    /**
     * 按文件ID删除知识（向量 + 数据库）
     */
    void deleteByFileId(String knowledgeBaseCode, String fileId);

    // ==================== 知识库生命周期 ====================

    List<KnowledgeBaseVO> listAll();

    KnowledgeBaseVO getByCode(String code);

    void create(KnowledgeBaseRequest request);

    void deleteByCode(String code);

    // ==================== 内容管理与检索 ====================

    List<FileInfoVO> getFilesByKbCode(String kbCode);

    List<ChunkVO> getChunksByFileId(String fileId);

    List<ChunkVO> listChunks(String kbCode, String keyword, Integer enabled, Integer limit);

    ChunkVO updateChunk(Long chunkId, ChunkUpdateRequest request);

    ChunkVO toggleChunk(Long chunkId, Integer enabled);

    void reembedChunk(Long chunkId);

    List<KnowledgeHitLogDTO> listHitLogs(String kbCode, Integer limit, Boolean lowConfidenceOnly, String source);

    KnowledgeOpsDashboardVO getOpsDashboard(String kbCode);

    void deleteFileById(String fileId);

    RetrievalTestResponse retrievalTest(RetrievalTestRequest request);

    KnowledgeStatsVO getStats(String kbCode);
}
