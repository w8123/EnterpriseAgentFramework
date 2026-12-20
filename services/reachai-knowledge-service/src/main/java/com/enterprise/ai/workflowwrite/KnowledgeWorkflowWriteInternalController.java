package com.enterprise.ai.workflowwrite;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.domain.KnowledgeBaseSettings;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.internalauth.KnowledgeInternalAuthFilter;
import com.enterprise.ai.pipeline.chunk.ChunkStrategy;
import com.enterprise.ai.pipeline.chunk.ChunkStrategyFactory;
import com.enterprise.ai.pipeline.chunk.impl.FixedLengthChunkStrategy;
import com.enterprise.ai.pipeline.chunk.impl.ParagraphChunkStrategy;
import com.enterprise.ai.pipeline.chunk.impl.SemanticChunkStrategy;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import com.enterprise.ai.service.KnowledgeService;
import com.enterprise.ai.service.impl.KnowledgeIndexWriteService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Runtime workflow KNOWLEDGE_WRITE: upserts one text document to a local knowledge base of the same project.
 * Authenticated by {@link KnowledgeInternalAuthFilter}. Uses the target knowledge base's configured chunking strategy,
 * chunkSize, and chunkOverlap.
 */
@RestController
@RequestMapping(KnowledgeInternalAuthFilter.WORKFLOW_WRITE_PREFIX)
public class KnowledgeWorkflowWriteInternalController {

    static final int MAX_TEXT = 200_000;
    static final int DEFAULT_CHUNK_SIZE = 800;
    static final int DEFAULT_CHUNK_OVERLAP = 50;

    private final KnowledgeBaseLookup knowledgeBases;
    private final KnowledgeService knowledgeService;
    private final ChunkStrategyFactory chunkStrategies;

    @Autowired
    public KnowledgeWorkflowWriteInternalController(KnowledgeBaseLookup knowledgeBases,
                                                    KnowledgeService knowledgeService,
                                                    ChunkStrategyFactory chunkStrategies) {
        this.knowledgeBases = knowledgeBases;
        this.knowledgeService = knowledgeService;
        this.chunkStrategies = chunkStrategies;
    }

    public KnowledgeWorkflowWriteInternalController(KnowledgeBaseLookup knowledgeBases,
                                                    KnowledgeService knowledgeService) {
        this(knowledgeBases, knowledgeService, defaultFactory());
    }

    @PostMapping("/text")
    public ApiResult<Map<String, Object>> writeText(@Valid @RequestBody WriteTextRequest request) {
        KnowledgeBase kb;
        try {
            kb = knowledgeBases.requireByCode(request.knowledgeBaseCode().trim());
        } catch (IllegalArgumentException missing) {
            return ApiResult.fail("知识库不存在");
        }
        if (kb.getStatus() == null || kb.getStatus() != 1) {
            return ApiResult.fail("知识库已停用");
        }
        if (!StringUtils.hasText(kb.getProjectCode())
                || !kb.getProjectCode().equals(request.projectCode() == null ? null : request.projectCode().trim())) {
            return ApiResult.fail("只能写入同一项目的知识库");
        }
        if (!KnowledgeBaseSettings.isLocal(kb)) {
            return ApiResult.fail("外部知识库不支持工作流直接写入");
        }
        String normalizedText = request.text() == null ? "" : request.text().trim();
        List<String> chunks = chunk(normalizedText, kb, chunkStrategies);
        if (chunks.isEmpty()) return ApiResult.fail("要写入的内容为空");
        String fileId = "wf-" + sha256(kb.getCode() + "|" + request.idempotencyKey()).substring(0, 32);
        String rawTitle = StringUtils.hasText(request.title()) ? request.title().trim() : "工作流写入";
        String normalizedTitle = rawTitle.length() > 120 ? rawTitle.substring(0, 120) : rawTitle;
        String contentHash = sha256(normalizedTitle + "\0" + normalizedText);
        KnowledgeIndexWriteService.WorkflowUpsertOutcome outcome = knowledgeService.upsertWorkflowText(
                new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                        kb.getCode(),
                        fileId,
                        normalizedTitle,
                        normalizedText,
                        contentHash,
                        chunks));
        if (outcome != null && outcome.idempotentReplay()) {
            return ApiResult.ok(Map.of(
                    "fileId", outcome.fileId(),
                    "chunkCount", outcome.chunkCount(),
                    "knowledgeBaseCode", outcome.knowledgeBaseCode(),
                    "idempotentReplay", true));
        }
        int chunkCount = outcome != null ? outcome.chunkCount() : chunks.size();
        return ApiResult.ok(Map.of("fileId", fileId, "chunkCount", chunkCount, "knowledgeBaseCode", kb.getCode()));
    }

    static List<String> chunk(String text, KnowledgeBase kb, ChunkStrategyFactory factory) {
        if (!StringUtils.hasText(text)) {
            return List.of();
        }
        String splitType = (kb == null || !StringUtils.hasText(kb.getSplitType()))
                ? "PARAGRAPH" : kb.getSplitType();
        int chunkSize = (kb == null || kb.getChunkSize() == null || kb.getChunkSize() <= 0)
                ? DEFAULT_CHUNK_SIZE
                : Math.max(100, Math.min(4_000, kb.getChunkSize()));
        int rawOverlap = (kb == null || kb.getChunkOverlap() == null)
                ? DEFAULT_CHUNK_OVERLAP
                : Math.max(0, kb.getChunkOverlap());
        int chunkOverlap = Math.min(rawOverlap, Math.max(0, chunkSize - 1));
        ChunkStrategy strategy = (factory == null ? defaultFactory() : factory).getStrategy(splitType);
        return strategy.split(text.trim(), chunkSize, chunkOverlap).stream()
                .filter(StringUtils::hasText)
                .toList();
    }

    private static ChunkStrategyFactory defaultFactory() {
        return new ChunkStrategyFactory(List.of(
                new FixedLengthChunkStrategy(),
                new ParagraphChunkStrategy(),
                new SemanticChunkStrategy()));
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    public record WriteTextRequest(
            @NotBlank @Size(max = 128) String knowledgeBaseCode,
            @NotBlank @Size(max = MAX_TEXT) String text,
            @Size(max = 200) String title,
            @Size(max = 128) String projectCode,
            @NotBlank @Size(max = 256) String idempotencyKey) {
    }
}
