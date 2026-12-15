package com.enterprise.ai.model.service;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RerankRequest {

    private String modelInstanceId;

    private List<String> fallbackModelInstanceIds;

    private String query;

    private List<String> documents;

    private Integer topN;

    private Map<String, Object> options;

    public RerankRequest(String modelInstanceId,
                         String query,
                         List<String> documents,
                         Integer topN,
                         Map<String, Object> options) {
        this(modelInstanceId, null, query, documents, topN, options);
    }
}
