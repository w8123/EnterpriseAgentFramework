package com.enterprise.ai.bizindex.domain.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/** Decode each item independently so malformed fields do not discard receipts for its siblings. */
public record BizBatchUpsertRequest(Long projectId, List<JsonNode> items) {}
