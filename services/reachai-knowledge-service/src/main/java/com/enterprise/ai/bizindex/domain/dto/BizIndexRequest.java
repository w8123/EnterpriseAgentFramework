package com.enterprise.ai.bizindex.domain.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class BizIndexRequest {
    @Positive
    private Long projectId;
    @NotBlank
    private String projectCode;
    @Size(max = 96)
    private String tenantId;
    @NotBlank
    @Pattern(regexp = "^[a-zA-Z][a-zA-Z0-9_]{1,62}$")
    private String indexCode;
    @NotBlank
    @Size(max = 128)
    private String indexName;
    @NotBlank
    @Size(max = 96)
    private String sourceSystem;
    private String textTemplate;
    @NotBlank
    private String fieldSchema;
    @NotBlank
    @Size(max = 64)
    private String embeddingModelInstanceId;
    private Integer dimension;
    @Size(max = 64)
    private String rerankModelInstanceId;
    @Size(max = 512)
    private String remark;
    private Boolean sdkWriteEnabled;
    private Boolean sdkSearchEnabled;
    /** Both snapshot flags are mandatory on update and absent on creation. */
    private Boolean expectedSdkWriteEnabled;
    private Boolean expectedSdkSearchEnabled;
}
