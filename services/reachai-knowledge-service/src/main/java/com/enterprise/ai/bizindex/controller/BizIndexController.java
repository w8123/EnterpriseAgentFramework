package com.enterprise.ai.bizindex.controller;

import com.enterprise.ai.bizindex.domain.dto.*;
import com.enterprise.ai.bizindex.service.BizIndexAccess;
import com.enterprise.ai.bizindex.service.BizIndexService;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.internalauth.KnowledgeInternalAuthFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/internal/knowledge/console/biz-index")
@RequiredArgsConstructor
public class BizIndexController {
    private final BizIndexService indexes;

    static String tenant(HttpServletRequest request) {
        if (!(request.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_TENANT_ATTRIBUTE) instanceof String tenant)
                || tenant.isBlank()
                || !(request.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_ACTOR_ATTRIBUTE) instanceof String actor)
                || actor.isBlank()) throw BizIndexAccess.denied();
        return tenant;
    }

    @PostMapping
    public ApiResult<Void> create(HttpServletRequest req, @Valid @RequestBody BizIndexRequest body) {
        indexes.create(tenant(req), body);
        return ApiResult.ok();
    }

    @PutMapping("/{indexCode}")
    public ApiResult<Void> update(HttpServletRequest req, @PathVariable String indexCode,
                                  @Valid @RequestBody BizIndexRequest body) {
        indexes.update(tenant(req), indexCode, body);
        return ApiResult.ok();
    }

    @DeleteMapping("/{indexCode}")
    public ApiResult<Void> delete(HttpServletRequest req, @PathVariable String indexCode) {
        indexes.delete(tenant(req), indexCode);
        return ApiResult.ok();
    }

    @GetMapping("/list")
    public ApiResult<List<BizIndexVO>> list(HttpServletRequest req) {
        return ApiResult.ok(indexes.list(tenant(req)));
    }

    @GetMapping("/{indexCode}")
    public ApiResult<BizIndexVO> detail(HttpServletRequest req, @PathVariable String indexCode) {
        return ApiResult.ok(indexes.detail(tenant(req), indexCode));
    }

    @GetMapping("/{indexCode}/stats")
    public ApiResult<BizIndexStatsVO> stats(HttpServletRequest req, @PathVariable String indexCode) {
        return ApiResult.ok(indexes.stats(tenant(req), indexCode));
    }

    @PostMapping("/{indexCode}/rebuild")
    public ApiResult<Void> rebuild(HttpServletRequest req, @PathVariable String indexCode) {
        indexes.rebuild(tenant(req), indexCode);
        return ApiResult.ok();
    }

    @GetMapping("/{indexCode}/failures")
    public ApiResult<List<BizReceipts.Item>> failures(HttpServletRequest req, @PathVariable String indexCode) {
        return ApiResult.ok(indexes.failures(tenant(req), indexCode));
    }

    @PostMapping("/{indexCode}/retry")
    public ApiResult<BizReceipts.Retry> retry(HttpServletRequest req, @PathVariable String indexCode,
                                             @Valid @RequestBody RetryRequest body) {
        return ApiResult.ok(indexes.retry(tenant(req), indexCode, body.bizIds()));
    }

    public record RetryRequest(@NotEmpty @Size(max = 100) List<@NotBlank @Size(max = 128) String> bizIds) {}
}
