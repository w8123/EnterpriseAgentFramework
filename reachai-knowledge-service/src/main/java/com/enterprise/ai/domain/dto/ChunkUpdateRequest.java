package com.enterprise.ai.domain.dto;

import lombok.Data;

@Data
public class ChunkUpdateRequest {
    /** Editor's last observed version. Legacy callers may omit the snapshot. */
    private String expectedVectorId;
    private String expectedTitle;
    private Integer expectedEnabled;
    private String title;
    private String content;
    private Integer enabled;
}
