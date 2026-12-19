package com.enterprise.ai.service.impl;

import com.enterprise.ai.domain.dto.*;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import com.enterprise.ai.retrieval.KnowledgeRetrievalEngine;
import com.enterprise.ai.service.KnowledgeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class KnowledgeServiceImpl implements KnowledgeService {

    private final KnowledgeOperationsQuery operations;
    private final KnowledgeIndexWriteService indexWrites;
    private final KnowledgeBaseLookup knowledgeBaseLookup;
    private final KnowledgeRetrievalEngine retrievalEngine;
    private final KnowledgeFileDeletionService fileDeletion;
    private final KnowledgeBaseLifecycleService baseLifecycle;
    private final KnowledgeContentQuery contentQuery;
    private final KnowledgeChunkEditingService chunkEditing;

    @Override
    public void importChunks(KnowledgeImportRequest request) {
        indexWrites.importChunks(request);
    }

    @Override
    public KnowledgeIndexWriteService.WorkflowUpsertOutcome upsertWorkflowText(
            KnowledgeIndexWriteService.WorkflowUpsertCommand command) {
        return indexWrites.upsertWorkflowText(command);
    }

    @Override
    public List<KnowledgeBase> resolveKnowledgeBases(List<String> codes) {
        return knowledgeBaseLookup.resolveActive(codes);
    }

    @Override
    public void deleteByFileId(String knowledgeBaseCode, String fileId) {
        fileDeletion.deleteByFileId(knowledgeBaseCode, fileId);
    }

    @Override
    public List<KnowledgeBaseVO> listAll() {
        return operations.listAll();
    }

    @Override
    public KnowledgeBaseVO getByCode(String code) {
        return operations.getByCode(code);
    }

    @Override
    public void create(KnowledgeBaseRequest request) {
        baseLifecycle.create(request);
    }

    @Override
    public void deleteByCode(String code) {
        baseLifecycle.deleteByCode(code);
    }

    @Override
    public List<FileInfoVO> getFilesByKbCode(String kbCode) {
        return contentQuery.getFilesByKbCode(kbCode);
    }

    @Override
    public List<ChunkVO> getChunksByFileId(String fileId) {
        return contentQuery.getChunksByFileId(fileId);
    }

    @Override
    public List<ChunkVO> listChunks(String kbCode, String keyword, Integer enabled, Integer limit) {
        return contentQuery.listChunks(kbCode, keyword, enabled, limit);
    }

    @Override
    public ChunkVO updateChunk(Long chunkId, ChunkUpdateRequest request) {
        if (request == null) throw new IllegalArgumentException("缺少段落修改内容");
        if (request.getContent() != null) {
            if (request.getContent().isBlank()) throw new IllegalArgumentException("段落正文不能为空");
            return indexWrites.editChunk(chunkId, request, chunkEditing);
        }
        return chunkEditing.updateChunk(chunkId, request);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ChunkVO toggleChunk(Long chunkId, Integer enabled) {
        return chunkEditing.toggleChunk(chunkId, enabled);
    }

    @Override
    public void reembedChunk(Long chunkId) {
        indexWrites.reembedChunk(chunkId);
    }

    @Override
    public List<KnowledgeHitLogDTO> listHitLogs(String kbCode, Integer limit, Boolean lowConfidenceOnly, String source) {
        return operations.listHitLogs(kbCode, limit, lowConfidenceOnly, source);
    }

    @Override
    public KnowledgeOpsDashboardVO getOpsDashboard(String kbCode) {
        return operations.getOpsDashboard(kbCode);
    }

    @Override
    public void deleteFileById(String fileId) {
        fileDeletion.deleteFileById(fileId);
    }

    @Override
    public RetrievalTestResponse retrievalTest(RetrievalTestRequest request) {
        return retrievalEngine.execute(request);
    }

    @Override
    public KnowledgeStatsVO getStats(String kbCode) {
        return operations.getStats(kbCode);
    }
}
