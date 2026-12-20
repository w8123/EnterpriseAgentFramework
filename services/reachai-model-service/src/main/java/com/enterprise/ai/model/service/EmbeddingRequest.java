package com.enterprise.ai.model.service;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EmbeddingRequest {

    private String modelInstanceId;
    private List<String> fallbackModelInstanceIds;
    private List<String> texts;

    public EmbeddingRequest(String modelInstanceId, List<String> texts) {
        this(modelInstanceId, null, texts);
    }
}
