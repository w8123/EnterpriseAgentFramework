package com.enterprise.ai.internal;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.retrieval.KnowledgeMetadataFilter;
import com.enterprise.ai.retrieval.KnowledgeRetrievalCore;
import com.enterprise.ai.retrieval.KnowledgeRetrievalCoreRequest;
import com.enterprise.ai.retrieval.KnowledgeRetrievalCoreResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import com.enterprise.ai.common.knowledge.ProjectKnowledgeBinding;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Internal retrieval API for Runtime Workflow KNOWLEDGE_RETRIEVAL nodes.
 * Calls {@link KnowledgeRetrievalCore} with Runtime DTOs — never RetrievalTestRequest/retrievalTest.
 */
@RestController
@RequestMapping("/internal/knowledge")
public class KnowledgeRetrievalInternalController {

    private static final int MAX_TOP_K = 20;
    private static final int MAX_CONTENT_CHARS = 4_000;
    private static final int MAX_TOTAL_CONTENT_CHARS = 24_000;
    private static final Set<String> UPSTREAM_DIAGNOSTIC_KEYS = Set.of(
            "knowledgeBaseCount",
            "failedKnowledgeBaseCount",
            "vectorRawCandidateCount",
            "vectorAcceptedCandidateCount",
            "keywordRawCandidateCount",
            "keywordAcceptedCandidateCount",
            "preMergeCandidateCount",
            "mergedCandidateCount",
            "rerankedCandidateCount",
            "scoreAcceptedCandidateCount",
            "scoreFilteredCandidateCount",
            "topKTruncatedCandidateCount",
            "returnedCandidateCount",
            "retrievalStageMs",
            "rerankStageMs",
            "totalCostMs");

    private final KnowledgeRetrievalCore knowledgeRetrievalCore;
    private final KnowledgeBaseRepository bases;

    @org.springframework.beans.factory.annotation.Autowired
    public KnowledgeRetrievalInternalController(KnowledgeRetrievalCore core, KnowledgeBaseRepository bases) {
        this.knowledgeRetrievalCore = core;
        this.bases = bases;
    }

    public KnowledgeRetrievalInternalController(KnowledgeRetrievalCore core) { this(core, null); }

    @PostMapping("/retrieval/query")
    public ApiResult<RetrievalData> retrieve(@Valid @RequestBody RetrievalRequest request) {
        String userId = StringUtils.hasText(request.userId()) ? request.userId().trim() : null;
        String identityDomain = StringUtils.hasText(request.identityDomain())
                ? request.identityDomain().trim().toUpperCase(Locale.ROOT) : null;
        // Only a verified PLATFORM identity domain may resolve platform-scoped file ACL grants.
        // Bare runtime user IDs or external business-project domains remain fail-closed (ALL_CALLERS only).
        String aclUserId = ("PLATFORM".equals(identityDomain) && userId != null) ? userId : null;
        String traceId = StringUtils.hasText(request.traceId()) && request.traceId().trim().length() <= 128
                ? request.traceId().trim() : null;

        // Unset node values fall back to the knowledge base's own retrieval settings inside the engine.
        Integer requestedTopK = request.topK() == null ? null : Math.max(1, Math.min(MAX_TOP_K, request.topK()));
        int topK = requestedTopK == null ? MAX_TOP_K : requestedTopK;
        String requestedSearchMode = StringUtils.hasText(request.searchMode()) ? normalizeSearchMode(request.searchMode()) : null;
        Boolean rerankEnabled = request.rerankEnabled();

        var coreRequest = KnowledgeRetrievalCoreRequest.builder()
                .query(request.query().trim())
                .knowledgeBaseCodes(request.knowledgeBaseCodes())
                .userId(aclUserId)
                .auditUserId(userId)
                .topK(requestedTopK)
                .scoreThreshold(request.similarityThreshold())
                .searchMode(requestedSearchMode)
                .rerankEnabled(rerankEnabled)
                .recordHit(true)
                // Identity-less runs (evaluation, Studio trial) are tests, not real conversations.
                .hitSource(userId == null ? "CONSOLE" : "RUNTIME")
                .traceId(traceId)
                .metadataFilters(sanitizeMetadataFilters(request.metadataFilters()))
                .metadataFilterLogic(normalizeFilterLogic(request.metadataFilterLogic()))
                .build();
        KnowledgeRetrievalCoreResponse response;
        if (request.sdkKnowledgeBindings() == null) {
            response = knowledgeRetrievalCore.retrieve(coreRequest);
        } else {
            Set<Long> allowed = requireBoundBases(request);
            response = knowledgeRetrievalCore.retrieveOpenBases(coreRequest, allowed);
            requireBoundBases(request);
        }
        // A failed base can make an empty or partial result look authoritative. Do not
        // turn an infrastructure failure into NO_EVIDENCE or release partial answers.
        if (response == null || response.getDiagnostics() != null
                && response.getDiagnostics().get("failedKnowledgeBaseCount") instanceof Number failed
                && failed.longValue() > 0) {
            return ApiResult.fail("知识检索暂时不可用，请稍后重试");
        }
        String searchMode = response != null && StringUtils.hasText(response.getSearchMode())
                ? response.getSearchMode() : normalizeSearchMode(requestedSearchMode);

        List<KnowledgeRetrievalCoreResponse.RetrievalItem> items = response == null || response.getItems() == null
                ? List.of()
                : response.getItems();
        List<KnowledgeRetrievalCoreResponse.RetrievalItem> allowedItems = items.stream()
                .filter(item -> item != null)
                .filter(item -> StringUtils.hasText(item.getFileId()))
                .toList();
        List<RetrievalHit> hits = new ArrayList<>();
        int totalContent = 0;
        int contentTruncatedCount = 0;
        int budgetOmittedHitCount = 0;
        boolean contentBudgetExhausted = false;
        for (int index = 0; index < allowedItems.size(); index++) {
            KnowledgeRetrievalCoreResponse.RetrievalItem item = allowedItems.get(index);
            String content = item.getContent() == null ? "" : item.getContent();
            boolean contentTruncated = false;
            if (content.length() > MAX_CONTENT_CHARS) {
                content = content.substring(0, MAX_CONTENT_CHARS);
                contentTruncated = true;
            }
            if (totalContent + content.length() > MAX_TOTAL_CONTENT_CHARS) {
                contentBudgetExhausted = true;
                budgetOmittedHitCount = allowedItems.size() - index;
                break;
            }
            if (contentTruncated) {
                contentTruncatedCount++;
            }
            totalContent += content.length();
            Map<String, Object> metadata = new LinkedHashMap<>();
            if (StringUtils.hasText(item.getFileId())) {
                metadata.put("fileId", item.getFileId());
            }
            if (StringUtils.hasText(item.getFileType())) {
                metadata.put("fileType", item.getFileType());
            }
            if (StringUtils.hasText(item.getElementType())) {
                metadata.put("elementType", item.getElementType());
            }
            if (StringUtils.hasText(item.getSectionPath())) {
                metadata.put("sectionPath", item.getSectionPath());
            }
            if (StringUtils.hasText(item.getTitle())) {
                metadata.put("title", item.getTitle());
            }
            metadata.put("searchMode", searchMode);
            metadata.put("rerankApplied", !Boolean.FALSE.equals(rerankEnabled) && item.getRerankScore() != null);
            hits.add(new RetrievalHit(
                    item.getChunkId(),
                    item.getChunkId(),
                    item.getKnowledgeBaseCode(),
                    item.getFileName(),
                    item.getFileName(),
                    content,
                    item.getScore(),
                    metadata));
            if (hits.size() >= topK) {
                break;
            }
        }
        boolean empty = hits.isEmpty();
        Map<String, Object> diagnostics = contentDiagnostics(
                response == null ? Map.of() : response.getDiagnostics(),
                hits.size(),
                totalContent,
                contentTruncatedCount,
                budgetOmittedHitCount,
                contentBudgetExhausted);
        return ApiResult.ok(new RetrievalData(
                request.query().trim(),
                hits,
                hits.size(),
                empty ? "NO_EVIDENCE" : "HIT",
                empty,
                diagnostics));
    }

    private static Map<String, Object> contentDiagnostics(Map<String, Object> upstream,
                                                          int returnedHitCount,
                                                          int returnedContentChars,
                                                          int contentTruncatedCount,
                                                          int budgetOmittedHitCount,
                                                          boolean contentBudgetExhausted) {
        Map<String, Object> diagnostics = new LinkedHashMap<>();
        if (upstream != null) {
            upstream.forEach((key, value) -> {
                if (UPSTREAM_DIAGNOSTIC_KEYS.contains(key)
                        && (value instanceof Number || value instanceof Boolean)) {
                    diagnostics.put(key, value);
                }
            });
        }
        diagnostics.put("returnedHitCount", returnedHitCount);
        diagnostics.put("returnedContentChars", returnedContentChars);
        diagnostics.put("contentTruncatedCount", contentTruncatedCount);
        diagnostics.put("budgetOmittedHitCount", budgetOmittedHitCount);
        diagnostics.put("contentBudgetExhausted", contentBudgetExhausted);
        diagnostics.put("perHitContentLimit", MAX_CONTENT_CHARS);
        diagnostics.put("totalContentLimit", MAX_TOTAL_CONTENT_CHARS);
        return diagnostics;
    }

    private static String normalizeSearchMode(String raw) {
        String mode = StringUtils.hasText(raw) ? raw.trim().toLowerCase(Locale.ROOT) : "hybrid";
        return switch (mode) {
            case "vector", "keyword", "hybrid" -> mode;
            default -> "hybrid";
        };
    }

    private Set<Long> requireBoundBases(RetrievalRequest request) {
        var pins = request.sdkKnowledgeBindings();
        if (bases == null || pins == null || pins.isEmpty() || pins.size() > 20 || pins.size() != request.knowledgeBaseCodes().size()) {
            throw new IllegalArgumentException("Invalid SDK knowledge bindings");
        }
        var ids = new java.util.HashSet<Long>();
        for (int i = 0; i < pins.size(); i++) {
            var pin = pins.get(i);
            if (pin == null || pin.baseId() <= 0 || !StringUtils.hasText(pin.projectCode())
                    || !request.knowledgeBaseCodes().get(i).equals(pin.code())) throw new IllegalArgumentException("Invalid SDK knowledge binding");
            var base = ProjectKnowledgeSearchController.requireReadable(bases.selectById(pin.baseId()), pin.projectCode(), pin.workspaceId());
            if (!pin.code().equals(base.getCode())) throw new IllegalArgumentException("SDK knowledge binding has changed");
            ids.add(pin.baseId());
        }
        return ids;
    }

    private static List<KnowledgeMetadataFilter> sanitizeMetadataFilters(List<KnowledgeMetadataFilter> raw) {
        if (raw == null || raw.isEmpty()) return null;
        List<KnowledgeMetadataFilter> clean = raw.stream()
                .filter(f -> f != null && StringUtils.hasText(f.field()))
                .limit(KnowledgeMetadataFilter.MAX_FILTERS)
                .toList();
        return clean.isEmpty() ? null : clean;
    }

    private static String normalizeFilterLogic(String raw) {
        return "OR".equalsIgnoreCase(raw == null ? "" : raw.trim()) ? "OR" : "AND";
    }

    public record RetrievalRequest(
            @NotBlank String query,
            @NotEmpty List<String> knowledgeBaseCodes,
            String userId,
            Integer topK,
            Float similarityThreshold,
            String searchMode,
            Boolean rerankEnabled,
            String traceId,
            List<ProjectKnowledgeBinding> sdkKnowledgeBindings,
            List<KnowledgeMetadataFilter> metadataFilters,
            String metadataFilterLogic,
            String identityDomain
    ) {
        public RetrievalRequest(String query, List<String> knowledgeBaseCodes, String userId, Integer topK,
                                Float similarityThreshold, String searchMode, Boolean rerankEnabled, String traceId,
                                List<ProjectKnowledgeBinding> sdkKnowledgeBindings,
                                List<KnowledgeMetadataFilter> metadataFilters,
                                String metadataFilterLogic) {
            this(query, knowledgeBaseCodes, userId, topK, similarityThreshold, searchMode, rerankEnabled, traceId,
                    sdkKnowledgeBindings, metadataFilters, metadataFilterLogic, null);
        }
        public RetrievalRequest(String query, List<String> knowledgeBaseCodes, String userId, Integer topK,
                                Float similarityThreshold, String searchMode, Boolean rerankEnabled, String traceId,
                                List<ProjectKnowledgeBinding> sdkKnowledgeBindings) {
            this(query, knowledgeBaseCodes, userId, topK, similarityThreshold, searchMode, rerankEnabled, traceId,
                    sdkKnowledgeBindings, null, null, null);
        }
        public RetrievalRequest(String query, List<String> knowledgeBaseCodes, String userId, Integer topK,
                                Float similarityThreshold, String searchMode, Boolean rerankEnabled, String traceId) {
            this(query, knowledgeBaseCodes, userId, topK, similarityThreshold, searchMode, rerankEnabled, traceId,
                    null, null, null, null);
        }
        public RetrievalRequest(String query, List<String> knowledgeBaseCodes, String userId, Integer topK,
                                Float similarityThreshold, String searchMode, Boolean rerankEnabled) {
            this(query, knowledgeBaseCodes, userId, topK, similarityThreshold, searchMode, rerankEnabled, null,
                    null, null, null, null);
        }
    }

    public record RetrievalData(
            String query,
            List<RetrievalHit> hits,
            Integer hitCount,
            String outcome,
            Boolean empty,
            Map<String, Object> diagnostics
    ) {
    }

    public record RetrievalHit(
            String id,
            String chunkId,
            String knowledgeBaseCode,
            String title,
            String source,
            String content,
            Float score,
            Map<String, Object> metadata
    ) {
    }
}
