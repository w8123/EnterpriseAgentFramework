package com.enterprise.ai.domain.dto;

import lombok.Data;

@Data
public class ChunkUpdateRequest {
    /** 编辑时读到的完整版本。无向量或无标题时，对应字段传空字符串。 */
    private String expectedVectorId;
    private String expectedTitle;
    private Integer expectedEnabled;
    private String title;
    private String content;
    private Integer enabled;
}
