package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.dto.BizReceipts;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

public interface BizIndexDataService {
    BizReceipts.Write write(BizIndexAccess.Project project, String code, List<JsonNode> items, boolean delete);
    BizReceipts.Status status(BizIndexAccess.Project project, String code, List<String> ids);
}
