package com.enterprise.ai.bizindex.domain.dto;

import lombok.Data;
import java.util.List;

@Data
public class BizSearchRequest {
    private Long projectId;
    private String query;
    private String similarBizId;
    private String mode;
    private Integer topK;
    private Float scoreThreshold;
    private List<Condition> conditions;

    public record Condition(String field, String op, Object value) {}
}
