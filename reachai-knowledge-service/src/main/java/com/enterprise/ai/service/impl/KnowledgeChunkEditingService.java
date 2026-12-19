package com.enterprise.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.enterprise.ai.domain.dto.ChunkUpdateRequest;
import com.enterprise.ai.domain.dto.ChunkVO;
import com.enterprise.ai.domain.entity.Chunk;
import com.enterprise.ai.repository.ChunkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.enterprise.ai.service.impl.KnowledgeChunkProjection.toChunkVO;

/** 知识片段人工编辑；保留字段更新、归属条件及调用方事务。 */
@Service
@RequiredArgsConstructor
public class KnowledgeChunkEditingService {
    private final ChunkRepository chunkRepository;

    static void requireSnapshot(Chunk chunk, ChunkUpdateRequest request) {
        if ((request.getExpectedVectorId() != null && !request.getExpectedVectorId().equals(chunk.getVectorId()))
                || (request.getExpectedTitle() != null && !request.getExpectedTitle().equals(
                        java.util.Objects.toString(chunk.getTitle(), "")))
                || (request.getExpectedEnabled() != null && !request.getExpectedEnabled().equals(chunk.getEnabled()))) {
            throw new IllegalStateException("段落已被其他人修改，请刷新后核对");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public ChunkVO updateChunk(Long chunkId, ChunkUpdateRequest request) {
        Chunk chunk = findChunk(chunkId);
        chunk = chunkRepository.lockById(chunkId);
        if (chunk == null) throw new IllegalStateException("段落已删除");
        requireSnapshot(chunk, request);
        var change = new LambdaUpdateWrapper<Chunk>().eq(Chunk::getId, chunkId)
                .eq(Chunk::getKnowledgeBaseId, chunk.getKnowledgeBaseId()).eq(Chunk::getFileId, chunk.getFileId());
        boolean changed = false;
        if (request.getTitle() != null) {
            change.set(Chunk::getTitle, request.getTitle()); changed = true;
        }
        if (request.getContent() != null) {
            if (!request.getContent().equals(chunk.getContent())) {
                throw new IllegalStateException("段落正文已变化，请刷新后核对");
            }
        }
        if (request.getEnabled() != null) {
            change.set(Chunk::getEnabled, request.getEnabled() == 0 ? 0 : 1); changed = true;
        }
        if (!changed) return toChunkVO(chunk);
        if (chunkRepository.update(null, change) != 1) throw new IllegalStateException("知识片段已删除或归属已变化");
        return toChunkVO(chunkRepository.lockById(chunkId));
    }

    @Transactional(rollbackFor = Exception.class)
    public ChunkVO toggleChunk(Long chunkId, Integer enabled) {
        Chunk chunk = findChunk(chunkId);
        if (chunkRepository.update(null, new LambdaUpdateWrapper<Chunk>().eq(Chunk::getId, chunkId)
                .eq(Chunk::getKnowledgeBaseId, chunk.getKnowledgeBaseId()).eq(Chunk::getFileId, chunk.getFileId())
                .set(Chunk::getEnabled, enabled != null && enabled == 0 ? 0 : 1)) != 1) {
            throw new IllegalStateException("知识片段已删除或归属已变化");
        }
        return toChunkVO(chunkRepository.lockById(chunkId));
    }

    private Chunk findChunk(Long chunkId) {
        Chunk chunk = chunkRepository.selectById(chunkId);
        if (chunk == null) {
            throw new IllegalArgumentException("chunk not found: " + chunkId);
        }
        return chunk;
    }

}
