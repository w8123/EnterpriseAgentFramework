package com.enterprise.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.enterprise.ai.domain.dto.ChunkUpdateRequest;
import com.enterprise.ai.domain.dto.ChunkVO;
import com.enterprise.ai.domain.entity.Chunk;
import com.enterprise.ai.repository.ChunkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.enterprise.ai.service.impl.KnowledgeChunkProjection.toChunkVO;

/** 知识片段人工编辑；保留字段更新、归属条件及调用方事务。 */
@Service
@RequiredArgsConstructor
public class KnowledgeChunkEditingService {
    private final ChunkRepository chunkRepository;

    static void requireSnapshot(Chunk chunk, ChunkUpdateRequest request) {
        if (request == null || request.getExpectedVectorId() == null || request.getExpectedTitle() == null
                || request.getExpectedEnabled() == null || !isFlag(request.getExpectedEnabled())
                || (request.getEnabled() != null && !isFlag(request.getEnabled()))) {
            throw new IllegalArgumentException("段落版本或启用状态无效，请刷新后核对");
        }
        if (!request.getExpectedVectorId().equals(java.util.Objects.toString(chunk.getVectorId(), ""))
                || !request.getExpectedTitle().equals(java.util.Objects.toString(chunk.getTitle(), ""))
                || !request.getExpectedEnabled().equals(chunk.getEnabled())) {
            throw new OptimisticLockingFailureException("段落已被其他人修改，请刷新后核对");
        }
    }

    private static boolean isFlag(int value) {
        return value == 0 || value == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public ChunkVO updateChunk(Long chunkId, ChunkUpdateRequest request) {
        Chunk chunk = chunkRepository.lockById(chunkId);
        if (chunk == null) throw new OptimisticLockingFailureException("段落已删除");
        requireSnapshot(chunk, request);
        var change = new LambdaUpdateWrapper<Chunk>().eq(Chunk::getId, chunkId)
                .eq(Chunk::getKnowledgeBaseId, chunk.getKnowledgeBaseId()).eq(Chunk::getFileId, chunk.getFileId());
        boolean changed = false;
        if (request.getTitle() != null) {
            change.set(Chunk::getTitle, request.getTitle()); changed = true;
        }
        if (request.getContent() != null) {
            if (!request.getContent().equals(chunk.getContent())) {
                throw new OptimisticLockingFailureException("段落正文已变化，请刷新后核对");
            }
        }
        if (request.getEnabled() != null) {
            change.set(Chunk::getEnabled, request.getEnabled()); changed = true;
        }
        if (!changed) return toChunkVO(chunk);
        if (chunkRepository.update(null, change) != 1) throw new OptimisticLockingFailureException("知识片段已删除或归属已变化");
        return toChunkVO(chunkRepository.lockById(chunkId));
    }

}
