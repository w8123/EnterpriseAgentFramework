package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.dto.*;
import java.util.List;

public interface BizIndexService {
    void create(String tenant, BizIndexRequest request);
    void update(String tenant, String indexCode, BizIndexRequest request);
    void delete(String tenant, String indexCode);
    List<BizIndexVO> list(String tenant);
    BizIndexVO detail(String tenant, String indexCode);
    BizIndexStatsVO stats(String tenant, String indexCode);
    void rebuild(String tenant, String indexCode);
    List<BizReceipts.Item> failures(String tenant, String indexCode);
    BizReceipts.Retry retry(String tenant, String indexCode, List<String> ids);
    BizReceipts.Declaration declare(String tenant, BizIndexAccess.Project project, String indexCode,
                                    String name, String source, String fields, String template);
}
