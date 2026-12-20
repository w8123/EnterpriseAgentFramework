package com.enterprise.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.ai.domain.dto.ChunkVO;
import com.enterprise.ai.domain.dto.FileInfoVO;
import com.enterprise.ai.domain.entity.Chunk;
import com.enterprise.ai.domain.entity.FileInfo;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.repository.ChunkRepository;
import com.enterprise.ai.repository.FileInfoRepository;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import org.springframework.beans.BeanUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 知识文件与片段的管理查询，不执行索引或生命周期写入。 */
@Service
@RequiredArgsConstructor
public class KnowledgeContentQuery {
    private final FileInfoRepository fileInfoRepository;
    private final ChunkRepository chunkRepository;
    private final KnowledgeBaseLookup knowledgeBaseLookup;

    public List<FileInfoVO> getFilesByKbCode(String kbCode) {
        KnowledgeBase kb = knowledgeBaseLookup.requireByCode(kbCode);
        List<FileInfo> files = fileInfoRepository.selectList(
                new LambdaQueryWrapper<FileInfo>()
                        .eq(FileInfo::getKnowledgeBaseId, kb.getId())
                        .orderByDesc(FileInfo::getCreateTime));
        if (files.isEmpty()) return List.of();
        var counts = chunkRepository.countsByFile(kb.getId()).stream().collect(
                Collectors.toMap(ChunkRepository.FileChunkCounts::fileId, row -> row));
        return files.stream().map(file -> toFileInfoVO(file, counts.get(file.getFileId()))).toList();
    }

    public List<ChunkVO> getChunksByFileId(String fileId) {
        List<Chunk> chunks = chunkRepository.selectList(
                new LambdaQueryWrapper<Chunk>()
                        .eq(Chunk::getFileId, fileId)
                        .orderByAsc(Chunk::getChunkIndex));
        return chunks.stream().map(KnowledgeChunkProjection::toChunkVO).collect(Collectors.toList());
    }

    public List<ChunkVO> listChunks(String kbCode, String keyword, Integer enabled, Integer limit) {
        KnowledgeBase kb = knowledgeBaseLookup.requireByCode(kbCode);
        LambdaQueryWrapper<Chunk> query = new LambdaQueryWrapper<Chunk>()
                .eq(Chunk::getKnowledgeBaseId, kb.getId())
                .orderByDesc(Chunk::getHitCount)
                .orderByAsc(Chunk::getChunkIndex);
        if (keyword != null && !keyword.isBlank()) {
            query.and(w -> w.like(Chunk::getContent, keyword).or().like(Chunk::getTitle, keyword));
        }
        if (enabled != null) {
            query.eq(Chunk::getEnabled, enabled);
        }
        query.last("LIMIT " + Math.max(1, Math.min(limit != null ? limit : 200, 500)));
        return chunkRepository.selectList(query).stream().map(KnowledgeChunkProjection::toChunkVO).collect(Collectors.toList());
    }

    private FileInfoVO toFileInfoVO(FileInfo file, ChunkRepository.FileChunkCounts counts) {
        FileInfoVO vo = new FileInfoVO();
        BeanUtils.copyProperties(file, vo);
        vo.setChunkCount(counts == null ? 0 : counts.totalCount());
        vo.setActiveChunkCount(counts == null ? 0 : counts.activeCount());
        return vo;
    }

}
