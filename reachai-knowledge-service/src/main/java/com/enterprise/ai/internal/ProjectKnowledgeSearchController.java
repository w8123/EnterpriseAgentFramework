package com.enterprise.ai.internal;

import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.internalauth.KnowledgeInternalAuthFilter;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import com.enterprise.ai.retrieval.KnowledgeRetrievalCore;
import com.enterprise.ai.retrieval.KnowledgeRetrievalCoreRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

@RestController
@RequiredArgsConstructor
public class ProjectKnowledgeSearchController {
    private final KnowledgeBaseRepository bases;
    private final KnowledgeRetrievalCore retrieval;

    @PostMapping("/internal/knowledge/project-ingress/projects/{project}/knowledge/search")
    public List<Evidence> search(HttpServletRequest servlet, @PathVariable String project,
                                 @Valid @RequestBody Search request) {
        if (!project.equals(servlet.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE))) {
            throw denied();
        }
        String code = requireReadableBase(request, project).getCode();
        var result = retrieval.retrievePinnedBase(KnowledgeRetrievalCoreRequest.builder()
                .query(request.query())
                .knowledgeBaseCodes(List.of(code))
                .topK(request.topK())
                .queries(request.queries())
                .contextWindowChunks(request.contextWindowChunks())
                .recordHit(false)
                .build(), request.baseId());
        if (result == null || result.getItems() == null
                || !code.equals(requireReadableBase(request, project).getCode())) {
            throw denied();
        }
        List<Evidence> evidence = new ArrayList<>();
        int remaining = 24_000;
        for (var item : result.getItems()) {
            if (!code.equals(item.getKnowledgeBaseCode()) || item.getExternalProvider() != null
                    || item.getChunkDbId() == null || item.getContent() == null) {
                throw denied();
            }
            int length = Math.min(item.getContent().length(), Math.min(4_000, remaining));
            String parentCtx = null;
            if (item.getParentContext() != null && !item.getParentContext().isBlank()) {
                int pLen = Math.min(item.getParentContext().length(), Math.min(4_000, Math.max(0, remaining - length)));
                if (pLen > 0) {
                    parentCtx = item.getParentContext().substring(0, pLen);
                }
            }
            evidence.add(new Evidence(
                    item.getChunkId(),
                    item.getFileId(),
                    item.getFileName(),
                    item.getScore(),
                    item.getContent().substring(0, length),
                    item.getSectionPath(),
                    parentCtx));
            remaining -= length + (parentCtx == null ? 0 : parentCtx.length());
            if (evidence.size() >= request.topK() || remaining == 0) {
                break;
            }
        }
        return evidence;
    }

    private KnowledgeBase requireReadableBase(Search request, String project) {
        KnowledgeBase base = bases.selectById(request.baseId());
        return requireReadable(base, project, request.workspaceId());
    }

    @PostMapping("/internal/knowledge/project-ingress/projects/{project}/knowledge/resolve")
    public java.util.Map<String, Object> resolve(HttpServletRequest servlet, @PathVariable String project, @RequestBody Lookup request) {
        if (!project.equals(servlet.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE))
                || request == null || (request.baseId() == null) == (request.code() == null)) {
            throw denied();
        }
        var base = request.baseId() == null
                ? bases.selectOne(com.baomidou.mybatisplus.core.toolkit.Wrappers.<KnowledgeBase>lambdaQuery()
                        .eq(KnowledgeBase::getCode, request.code()))
                : bases.selectById(request.baseId());
        requireReadable(base, project, request.workspaceId());
        return java.util.Map.of("baseId", base.getId(), "code", base.getCode());
    }

    public record Lookup(Long baseId, String code, String workspaceId) { }

    static KnowledgeBase requireReadable(KnowledgeBase base, String project, String workspaceId) {
        if (base == null || !Integer.valueOf(1).equals(base.getStatus())
                || !"LOCAL".equals(base.getSourceType())
                || base.getCode() == null || base.getCode().isBlank()) {
            throw denied();
        }
        boolean sharedScope = "SHARED".equals(base.getScope());
        boolean projectScope = "PROJECT".equals(base.getScope()) && project.equals(base.getProjectCode());
        boolean workspaceMatches = workspaceId != null && !workspaceId.isBlank()
                && workspaceId.equals(base.getWorkspaceId());
        boolean workspaceScope = "WORKSPACE".equals(base.getScope()) && workspaceMatches
                && (base.getProjectCode() == null || base.getProjectCode().isBlank());
        if (!(sharedScope || projectScope || workspaceScope)
                || (!sharedScope && workspaceId != null && !workspaceMatches)) {
            throw denied();
        }
        return base;
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "knowledge base is not readable by project");
    }

    public record Search(@Min(1) long baseId,
                         @NotBlank @Size(max = 2000) String query,
                         @Min(1) @Max(20) int topK,
                         @Size(max = 128) String workspaceId,
                         @Size(max = 4) List<String> queries,
                         @Min(0) @Max(3) Integer contextWindowChunks) {
        public Search(long baseId, String query, int topK, String workspaceId) {
            this(baseId, query, topK, workspaceId, null, null);
        }
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record Evidence(String chunkId,
                           String fileId,
                           String title,
                           Float score,
                           String content,
                           String sectionPath,
                           String parentContext) {
        public Evidence(String chunkId, String fileId, String title, Float score, String content) {
            this(chunkId, fileId, title, score, content, null, null);
        }
    }
}
