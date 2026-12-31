package com.enterprise.ai.bizindex.controller;

import com.enterprise.ai.bizindex.domain.dto.*;
import com.enterprise.ai.bizindex.service.*;
import com.enterprise.ai.bizindex.service.BizIndexAccess.Project;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.internalauth.KnowledgeInternalAuthFilter;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Control authenticates the project credential and overwrites projectId before signing the internal body. */
@RestController
@RequestMapping("/internal/knowledge/project-ingress/projects/{projectCode}/biz-index/{indexCode}")
@RequiredArgsConstructor
public class BizIndexProjectIngressController {
    private final BizIndexDataService data;
    private final BizIndexService indexes;
    private final BizIndexSearchService searches;

    @PostMapping("/upsert")
    public ApiResult<BizReceipts.Write> upsert(HttpServletRequest req, @PathVariable String projectCode,
                                               @PathVariable String indexCode, @RequestBody byte[] body) {
        return write(req, projectCode, indexCode, BizSchema.request(body, ObjectNode.class), false);
    }

    @PostMapping("/delete")
    public ApiResult<BizReceipts.Write> delete(HttpServletRequest req, @PathVariable String projectCode,
                                               @PathVariable String indexCode, @RequestBody byte[] body) {
        return write(req, projectCode, indexCode, BizSchema.request(body, ObjectNode.class), true);
    }

    private ApiResult<BizReceipts.Write> write(HttpServletRequest req, String projectCode, String indexCode,
                                                ObjectNode body, boolean delete) {
        var id = body.remove("projectId");
        if (id == null || !id.isIntegralNumber() || !id.canConvertToLong()) throw BizIndexAccess.denied();
        return ApiResult.ok(data.write(project(req, projectCode, id.longValue()), indexCode, List.of(body), delete));
    }

    @PostMapping("/batch")
    public ApiResult<BizReceipts.Write> batch(HttpServletRequest req, @PathVariable String projectCode,
                                              @PathVariable String indexCode, @RequestBody byte[] bytes) {
        var body = BizSchema.request(bytes, BizBatchUpsertRequest.class);
        return ApiResult.ok(data.write(project(req, projectCode, body.projectId()), indexCode, body.items(), false));
    }

    @PostMapping("/status")
    public ApiResult<BizReceipts.Status> status(HttpServletRequest req, @PathVariable String projectCode,
                                                @PathVariable String indexCode, @RequestBody byte[] bytes) {
        var body = BizSchema.request(bytes, StatusRequest.class);
        return ApiResult.ok(data.status(project(req, projectCode, body.projectId()), indexCode, body.bizIds()));
    }

    @PostMapping("/search")
    public ApiResult<BizReceipts.Candidates> search(HttpServletRequest req, @PathVariable String projectCode,
                                                    @PathVariable String indexCode, @RequestBody byte[] bytes) {
        var body = BizSchema.request(bytes, BizSearchRequest.class);
        return ApiResult.ok(searches.candidates(project(req, projectCode, body.getProjectId()), indexCode, body));
    }

    @PostMapping("/declare")
    public ApiResult<BizReceipts.Declaration> declare(HttpServletRequest req, @PathVariable String projectCode,
                                                      @PathVariable String indexCode, @RequestBody byte[] bytes) {
        var body = BizSchema.request(bytes, DeclareRequest.class);
        return ApiResult.ok(indexes.declare(body.consoleTenantId(), project(req, projectCode, body.projectId()),
                indexCode, body.indexName(), body.sourceSystem(), body.fieldSchema(), body.textTemplate()));
    }

    private static Project project(HttpServletRequest request, String projectCode, Long id) {
        if (id == null || !projectCode.equals(request.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE))
                || !(request.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_CREDENTIAL_ATTRIBUTE) instanceof String actor)
                || actor.isBlank()) throw BizIndexAccess.denied();
        return new Project(id, projectCode);
    }

    public record StatusRequest(Long projectId, List<String> bizIds) {}
    public record DeclareRequest(Long projectId, String consoleTenantId, String indexName, String sourceSystem,
                                 String fieldSchema, String textTemplate) {}
}
