package com.enterprise.ai.workflowwrite;

import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.vector.MilvusTextTruncator;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnowledgeWorkflowWriteChunkTest {

    @Test
    void respectsTargetKnowledgeBaseSplitTypeChunkSizeAndOverlap() {
        KnowledgeBase paragraphKb = new KnowledgeBase();
        paragraphKb.setSplitType("PARAGRAPH");
        paragraphKb.setChunkSize(800);
        paragraphKb.setChunkOverlap(0);

        String longParagraph = "x".repeat(1700);
        List<String> chunks = KnowledgeWorkflowWriteInternalController.chunk(
                "第一段\n\n第二段\n\n" + longParagraph, paragraphKb, ChunkStrategyTestSupport.factory());
        assertEquals("第一段\n第二段", chunks.get(0));
        assertTrue(chunks.stream().allMatch(chunk -> chunk.length() <= 800));
        assertEquals(1700, chunks.stream().skip(1).mapToInt(String::length).sum());
        assertTrue(KnowledgeWorkflowWriteInternalController.chunk("  ", paragraphKb, ChunkStrategyTestSupport.factory()).isEmpty());
    }

    @Test
    void semanticStrategySplitsOversizedUnpunctuatedTextWithinChunkSize() {
        KnowledgeBase semanticKb = new KnowledgeBase();
        semanticKb.setSplitType("SEMANTIC");
        semanticKb.setChunkSize(200);
        semanticKb.setChunkOverlap(20);

        String unpunctuated = "汉".repeat(550);
        List<String> chunks = KnowledgeWorkflowWriteInternalController.chunk(unpunctuated, semanticKb, ChunkStrategyTestSupport.factory());
        assertTrue(chunks.size() >= 3);
        assertTrue(chunks.stream().allMatch(chunk -> chunk.length() <= 200));
    }

    @Test
    void milvusUtf8TruncatorNeverExceedsByteLimitOrSplitsMultiByteCodePoints() {
        String cjk = "知识库向量检索".repeat(500); // 3500 chars = 10500 UTF-8 bytes
        String truncated = MilvusTextTruncator.truncateContent(cjk);
        byte[] utf8 = truncated.getBytes(StandardCharsets.UTF_8);
        assertTrue(utf8.length <= MilvusTextTruncator.DEFAULT_MAX_CONTENT_UTF8_BYTES);
        assertTrue(utf8.length >= MilvusTextTruncator.DEFAULT_MAX_CONTENT_UTF8_BYTES - 3);
        assertEquals(truncated, new String(utf8, StandardCharsets.UTF_8));
    }
}
