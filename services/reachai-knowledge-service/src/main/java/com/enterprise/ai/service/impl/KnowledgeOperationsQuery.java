package com.enterprise.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.ai.domain.dto.*;
import com.enterprise.ai.domain.entity.*;
import com.enterprise.ai.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.stream.Collectors;

/** Knowledge-owned operational read projections; import and mutation remain in their services. */
@Service
@RequiredArgsConstructor
public class KnowledgeOperationsQuery {
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final FileInfoRepository fileInfoRepository;
    private final ChunkRepository chunkRepository;
    private final KnowledgeHitLogRepository knowledgeHitLogRepository;
    private final KnowledgeBaseLookup knowledgeBaseLookup;

    @Value("${rag.score-threshold:0.5}")
    private float defaultScoreThreshold;
    private com.enterprise.ai.external.ExternalKnowledgeService external;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setExternalKnowledgeService(com.enterprise.ai.external.ExternalKnowledgeService external) {
        this.external = external;
    }

    public KnowledgeBaseVO getByCode(String kbCode) {
        KnowledgeBase kb = knowledgeBaseLookup.requireByCode(kbCode);
        return toKnowledgeBaseVO(kb, countFiles(kb.getId()), countChunks(kb.getId()), sumHitCount(kb.getId()));
    }

    public List<KnowledgeBaseVO> listAll() {
        List<KnowledgeBase> list = knowledgeBaseRepository.selectList(null);
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        Set<Long> kbIds = list.stream().map(KnowledgeBase::getId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Integer> fileCounts = new HashMap<>();
        Map<Long, Integer> chunkCounts = new HashMap<>();
        Map<Long, Integer> hitCounts = new HashMap<>();
        if (!kbIds.isEmpty()) {
            List<FileInfoRepository.KnowledgeBaseFileCount> files = fileInfoRepository.countByKnowledgeBaseIds(kbIds);
            if (files != null) {
                for (var row : files) {
                    if (row != null && row.knowledgeBaseId() != null) {
                        fileCounts.put(row.knowledgeBaseId(), row.fileCount() == null ? 0 : row.fileCount().intValue());
                    }
                }
            }
            List<ChunkRepository.KnowledgeBaseChunkAggregate> chunks = chunkRepository.aggregateByKnowledgeBaseIds(kbIds);
            if (chunks != null) {
                for (var row : chunks) {
                    if (row != null && row.knowledgeBaseId() != null) {
                        chunkCounts.put(row.knowledgeBaseId(), row.chunkCount() == null ? 0 : row.chunkCount().intValue());
                        hitCounts.put(row.knowledgeBaseId(), row.hitCount() == null ? 0 : row.hitCount().intValue());
                    }
                }
            }
        }
        return list.stream()
                .map(kb -> toKnowledgeBaseVO(
                        kb,
                        fileCounts.getOrDefault(kb.getId(), 0),
                        chunkCounts.getOrDefault(kb.getId(), 0),
                        hitCounts.getOrDefault(kb.getId(), 0)))
                .collect(Collectors.toList());
    }

    private KnowledgeBaseVO toKnowledgeBaseVO(KnowledgeBase kb, int fileCount, int chunkCount, int hitCount) {
        KnowledgeBaseVO vo = new KnowledgeBaseVO();
        BeanUtils.copyProperties(kb, vo);
        vo.setFileCount(fileCount);
        vo.setChunkCount(chunkCount);
        vo.setHitCount(hitCount);
        vo.setSourceType(com.enterprise.ai.domain.KnowledgeBaseSettings.isExternal(kb)
                ? com.enterprise.ai.domain.KnowledgeBaseSettings.SOURCE_EXTERNAL
                : com.enterprise.ai.domain.KnowledgeBaseSettings.SOURCE_LOCAL);
        if (external != null && com.enterprise.ai.domain.KnowledgeBaseSettings.isExternal(kb)) {
            try {
                vo.setExternal(external.view(kb));
            } catch (RuntimeException broken) {
                vo.setExternal(null);
            }
        }
        return vo;
    }

    public List<KnowledgeHitLogDTO> listHitLogs(String kbCode, Integer limit, Boolean lowConfidenceOnly, String source) {
        KnowledgeBase kb = knowledgeBaseLookup.requireByCode(kbCode);
        LambdaQueryWrapper<KnowledgeHitLog> query = new LambdaQueryWrapper<KnowledgeHitLog>()
                .eq(KnowledgeHitLog::getKnowledgeBaseId, kb.getId())
                .orderByDesc(KnowledgeHitLog::getCreateTime)
                .last("LIMIT " + Math.max(1, Math.min(limit != null ? limit : 50, 200)));
        if (source != null && !source.isBlank()) {
            query.eq(KnowledgeHitLog::getSource, source.trim().toUpperCase(java.util.Locale.ROOT));
        }
        if (Boolean.TRUE.equals(lowConfidenceOnly)) {
            query.lt(KnowledgeHitLog::getScore, valueOrDefault(kb.getSimilarityThreshold(), defaultScoreThreshold));
        }
        List<KnowledgeHitLog> logs = knowledgeHitLogRepository.selectList(query);
        return toHitLogDTOs(logs);
    }

    public KnowledgeOpsDashboardVO getOpsDashboard(String kbCode) {
        KnowledgeBase kb = knowledgeBaseLookup.requireByCode(kbCode);
        List<ChunkVO> hotChunks = chunkRepository.selectList(new LambdaQueryWrapper<Chunk>()
                        .eq(Chunk::getKnowledgeBaseId, kb.getId())
                        .gt(Chunk::getHitCount, 0)
                        .orderByDesc(Chunk::getHitCount)
                        .last("LIMIT 8"))
                .stream().map(KnowledgeChunkProjection::toChunkVO).collect(Collectors.toList());
        List<ChunkVO> zeroHitChunks = chunkRepository.selectList(new LambdaQueryWrapper<Chunk>()
                        .eq(Chunk::getKnowledgeBaseId, kb.getId())
                        .and(w -> w.eq(Chunk::getHitCount, 0).or().isNull(Chunk::getHitCount))
                        .orderByDesc(Chunk::getCreateTime)
                        .last("LIMIT 8"))
                .stream().map(KnowledgeChunkProjection::toChunkVO).collect(Collectors.toList());
        return KnowledgeOpsDashboardVO.builder()
                .hotChunks(hotChunks)
                .zeroHitChunks(zeroHitChunks)
                .build();
    }

    public KnowledgeStatsVO getStats(String kbCode) {
        KnowledgeBase kb = knowledgeBaseLookup.requireByCode(kbCode);
        return KnowledgeStatsVO.builder()
                .knowledgeBaseCode(kbCode)
                .fileCount(countFiles(kb.getId()))
                .chunkCount(countChunks(kb.getId()))
                .activeChunkCount(countActiveChunks(kb.getId()))
                .hitCount(sumHitCount(kb.getId()))
                .build();
    }

    private List<KnowledgeHitLogDTO> toHitLogDTOs(List<KnowledgeHitLog> logs) {
        if (logs == null || logs.isEmpty()) {
            return List.of();
        }
        Set<Long> chunkIds = logs.stream()
                .map(KnowledgeHitLog::getChunkId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Chunk> chunkMap = chunkIds.isEmpty()
                ? Map.of()
                : chunkRepository.selectList(new LambdaQueryWrapper<Chunk>().in(Chunk::getId, chunkIds))
                        .stream().collect(Collectors.toMap(Chunk::getId, c -> c));
        Set<String> fileIds = chunkMap.values().stream()
                .map(Chunk::getFileId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<String, String> fileNameMap = fileIds.isEmpty()
                ? Map.of()
                : fileInfoRepository.selectList(new LambdaQueryWrapper<FileInfo>().in(FileInfo::getFileId, fileIds))
                        .stream().collect(Collectors.toMap(FileInfo::getFileId, FileInfo::getFileName, (a, b) -> a));
        return logs.stream().map(log -> {
            Chunk chunk = log.getChunkId() != null ? chunkMap.get(log.getChunkId()) : null;
            return KnowledgeHitLogDTO.builder()
                    .id(log.getId())
                    .chunkId(log.getChunkId())
                    .queryText(log.getQueryText())
                    .searchMode(log.getSearchMode())
                    .score(log.getScore())
                    .source(log.getSource())
                    .fileId(chunk != null ? chunk.getFileId() : null)
                    .fileName(chunk != null ? fileNameMap.get(chunk.getFileId())
                            : "external".equals(log.getSearchMode()) && log.getScore() != null && log.getScore() > 0 ? "外部知识库" : null)
                    .chunkIndex(chunk != null ? chunk.getChunkIndex() : null)
                    .userId(log.getUserId())
                    .traceId(log.getTraceId())
                    .createTime(log.getCreateTime())
                    .build();
        }).collect(Collectors.toList());
    }

    private int countFiles(Long kbId) {
        Long count = fileInfoRepository.selectCount(new LambdaQueryWrapper<FileInfo>().eq(FileInfo::getKnowledgeBaseId, kbId));
        return count != null ? count.intValue() : 0;
    }

    private int countChunks(Long kbId) {
        Long count = chunkRepository.selectCount(new LambdaQueryWrapper<Chunk>().eq(Chunk::getKnowledgeBaseId, kbId));
        return count != null ? count.intValue() : 0;
    }

    private int countActiveChunks(Long kbId) {
        Long count = chunkRepository.selectCount(new LambdaQueryWrapper<Chunk>()
                .eq(Chunk::getKnowledgeBaseId, kbId)
                .ne(Chunk::getEnabled, 0));
        return count != null ? count.intValue() : 0;
    }

    private int sumHitCount(Long kbId) {
        Long total = chunkRepository.sumHitCount(kbId);
        return total != null ? total.intValue() : 0;
    }

    private float valueOrDefault(Float value, float fallback) {
        return value != null ? value : fallback;
    }
}
