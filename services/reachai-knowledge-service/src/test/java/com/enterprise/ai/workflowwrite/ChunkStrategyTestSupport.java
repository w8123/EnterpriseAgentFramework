package com.enterprise.ai.workflowwrite;

import com.enterprise.ai.pipeline.chunk.ChunkStrategyFactory;
import com.enterprise.ai.pipeline.chunk.impl.FixedLengthChunkStrategy;
import com.enterprise.ai.pipeline.chunk.impl.ParagraphChunkStrategy;
import com.enterprise.ai.pipeline.chunk.impl.SemanticChunkStrategy;

import java.util.List;

public final class ChunkStrategyTestSupport {
    private ChunkStrategyTestSupport() {}

    public static ChunkStrategyFactory factory() {
        return new ChunkStrategyFactory(List.of(
                new FixedLengthChunkStrategy(), new ParagraphChunkStrategy(), new SemanticChunkStrategy()));
    }
}
