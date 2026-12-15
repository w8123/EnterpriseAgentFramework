package com.enterprise.ai.embedding;

import java.util.List;

public interface EmbeddingService {

    List<Float> embed(String modelInstanceId, String text);

    List<List<Float>> embedBatch(String modelInstanceId, List<String> texts);
}
