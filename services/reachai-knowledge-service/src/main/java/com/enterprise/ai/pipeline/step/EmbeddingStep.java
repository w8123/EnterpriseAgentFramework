package com.enterprise.ai.pipeline.step;

import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.pipeline.PipelineContext;
import com.enterprise.ai.pipeline.PipelineException;
import com.enterprise.ai.pipeline.PipelineStep;
import com.enterprise.ai.pipeline.document.DocumentChunkSource;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import static com.enterprise.ai.domain.KnowledgeBaseSettings.requireVectorCollectionName;

/**
 * 步骤五：文本向量化 — 对所有 chunk 进行批量 Embedding。
 *
 * <p>使用知识库绑定的模型实例批量向量化，并将结果写入上下文。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmbeddingStep implements PipelineStep {

    private final EmbeddingService embeddingService;
    private final KnowledgeBaseRepository knowledgeBaseRepository;

    @Override
    public void process(PipelineContext context) {
        List<String> chunks = context.getChunks();
        if (chunks == null || chunks.isEmpty()) {
            throw new PipelineException(getName(), context.getFileId(), "chunks 为空，无法向量化");
        }

        KnowledgeBase kb = context.getKnowledgeBaseId() == null ? null
                : knowledgeBaseRepository.selectById(context.getKnowledgeBaseId());
        if (kb == null || !Objects.equals(kb.getCode(), context.getKnowledgeBaseCode())
                || !Objects.equals(requireVectorCollectionName(kb), context.getVectorCollectionName())) {
            throw new PipelineException(getName(), context.getFileId(), "导入知识库身份已失效");
        }
        if (kb.getEmbeddingModelInstanceId() == null || kb.getEmbeddingModelInstanceId().isBlank()) {
            throw new PipelineException(getName(), context.getFileId(), "embeddingModelInstanceId is required");
        }

        List<String> embeddingInputs = buildEmbeddingInputs(chunks, context.getChunkSources());
        List<List<Float>> vectors = embeddingService.embedBatch(kb.getEmbeddingModelInstanceId(), embeddingInputs);

        if (vectors.size() != chunks.size()) {
            throw new PipelineException(getName(), context.getFileId(),
                    String.format("向量数量(%d)与chunk数量(%d)不匹配", vectors.size(), chunks.size()));
        }

        context.setVectors(vectors);
        log.debug("EmbeddingStep 完成: fileId={}, 向量数量={}, 维度={}",
                context.getFileId(), vectors.size(),
                vectors.isEmpty() ? 0 : vectors.get(0).size());
    }

    @Override
    public String getName() {
        return "EMBEDDING";
    }

    static List<String> buildEmbeddingInputs(List<String> chunks, List<DocumentChunkSource> sources) {
        if (sources == null || sources.isEmpty()) {
            return chunks;
        }
        List<String> inputs = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            DocumentChunkSource source = i < sources.size() ? sources.get(i) : null;
            inputs.add(contextualEmbeddingText(source == null ? null : source.getSectionPath(), chunks.get(i)));
        }
        return inputs;
    }

    /**
     * Prepends section heading hierarchy to the embedding input (without mutating stored chunk content)
     * when a sectionPath exists and is not already part of the chunk text.
     */
    public static String contextualEmbeddingText(String sectionPath, String content) {
        if (content == null) {
            return "";
        }
        if (sectionPath == null || sectionPath.isBlank()) {
            return content;
        }
        String trimmedSection = sectionPath.trim();
        if (content.contains(trimmedSection)) {
            return content;
        }
        return trimmedSection + "\n" + content;
    }
}
