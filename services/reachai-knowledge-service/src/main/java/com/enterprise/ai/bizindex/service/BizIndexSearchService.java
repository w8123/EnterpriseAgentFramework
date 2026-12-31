package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.dto.*;

public interface BizIndexSearchService {
    BizSearchResponse search(String tenant, String code, BizSearchRequest request);
    BizReceipts.Candidates candidates(BizIndexAccess.Project project, String code, BizSearchRequest request);
}
