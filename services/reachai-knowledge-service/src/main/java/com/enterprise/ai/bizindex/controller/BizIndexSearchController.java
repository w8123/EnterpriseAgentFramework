package com.enterprise.ai.bizindex.controller;

import com.enterprise.ai.bizindex.domain.dto.BizSearchRequest;
import com.enterprise.ai.bizindex.domain.dto.BizSearchResponse;
import com.enterprise.ai.bizindex.service.BizIndexSearchService;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.enterprise.ai.common.dto.ApiResult;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/knowledge/console/biz-index")
@RequiredArgsConstructor
public class BizIndexSearchController {
    private final BizIndexSearchService searches;

    @PostMapping("/{indexCode}/search")
    public ApiResult<BizSearchResponse> search(HttpServletRequest req, @PathVariable String indexCode,
                                               @RequestBody byte[] body) {
        return ApiResult.ok(searches.search(BizIndexController.tenant(req), indexCode, BizSchema.request(body, BizSearchRequest.class)));
    }
}
