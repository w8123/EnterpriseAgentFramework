package com.enterprise.ai.bizindex.domain.dto;

import lombok.Data;
import java.util.Map;

@Data
public class BizUpsertRequest {
    private String bizId;
    private Long revision;
    private String bizType;
    private Map<String, Object> fields;
    private String sourceVersion;
    private String ownerUserId;
    private String ownerOrgId;
}
