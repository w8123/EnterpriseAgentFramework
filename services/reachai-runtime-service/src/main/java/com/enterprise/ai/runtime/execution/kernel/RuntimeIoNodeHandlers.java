package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.response.BusinessResponseEnvelope;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeHit;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalData;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalRequest;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalResult;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionRequest;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionResult;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Executes read-oriented Knowledge and governed HTTP GraphSpec nodes. */
final class RuntimeIoNodeHandlers {

    private static final Set<String> KNOWLEDGE_DIAGNOSTIC_KEYS = Set.of(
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
            "queryVariantCount",
            "contextWindowChunks",
            "returnedHitCount",
            "returnedContentChars",
            "contentTruncatedCount",
            "budgetOmittedHitCount",
            "contentBudgetExhausted",
            "perHitContentLimit",
            "totalContentLimit",
            "retrievalStageMs",
            "rerankStageMs",
            "totalCostMs");

    private final ObjectMapper objectMapper;
    private final RuntimeKnowledgeRetrievalClient knowledgeClient;
    private final WorkflowHttpClient httpClient;
    private final RuntimeNodeValueResolver valueResolver;
    private volatile RuntimeWorkflowFileResolver workflowFileResolver;
    private volatile RuntimeModelUsageTap modelUsage;

    RuntimeIoNodeHandlers(ObjectMapper objectMapper,
                          RuntimeKnowledgeRetrievalClient knowledgeClient,
                          WorkflowHttpClient httpClient,
                          RuntimeNodeValueResolver valueResolver) {
        this.objectMapper = objectMapper;
        this.knowledgeClient = knowledgeClient;
        this.httpClient = httpClient;
        this.valueResolver = valueResolver;
    }

    void setWorkflowFileResolver(RuntimeWorkflowFileResolver workflowFileResolver) {
        this.workflowFileResolver = workflowFileResolver;
    }

    void setModelUsage(RuntimeModelUsageTap modelUsage) {
        this.modelUsage = modelUsage;
    }

    RuntimeGraphSpecExecutionResult executeKnowledgeRetrieval(GraphSpec.Node node,
                                                              RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        RuntimeGraphSpecExecutionCancellation cancel = execution.cancellation();
        if (knowledgeClient == null) {
            return failure("RUNTIME_KNOWLEDGE_CLIENT_UNAVAILABLE",
                    "Knowledge retrieval client is unavailable", node.getId(), "KNOWLEDGE_RETRIEVAL");
        }
        Map<String, Object> config = mergedConfig(node, "knowledgeConfig");
        List<String> codes = stringList(config.get("knowledgeBaseCodes"));
        if (codes.isEmpty() && StringUtils.hasText(text(config.get("knowledgeBaseCode")))) {
            codes = List.of(text(config.get("knowledgeBaseCode")));
        }
        if (codes.isEmpty()) {
            return failure("RUNTIME_KNOWLEDGE_BASE_REQUIRED",
                    "KNOWLEDGE_RETRIEVAL requires knowledgeBaseCodes", node.getId(), "KNOWLEDGE_RETRIEVAL");
        }
        String queryExpression = firstText(text(config.get("query")), "input");
        String query = inputText(queryExpression, context);
        if (!StringUtils.hasText(query)) {
            return failure("RUNTIME_KNOWLEDGE_QUERY_REQUIRED",
                    "KNOWLEDGE_RETRIEVAL query resolved to empty", node.getId(), "KNOWLEDGE_RETRIEVAL");
        }
        if (cancel.isCancelled()) {
            return cancelled(node.getId(), "KNOWLEDGE_RETRIEVAL");
        }
        // Unset values are left to the knowledge base's own retrieval settings.
        Integer topK = config.get("topK") == null || String.valueOf(config.get("topK")).isBlank()
                ? null : Math.max(1, Math.min(20, intValue(config.get("topK"), 5)));
        Object rawThreshold = config.get("similarityThreshold") != null
                ? config.get("similarityThreshold")
                : config.get("minScore");
        Float threshold = rawThreshold == null
                ? null : (float) doubleValue(rawThreshold, 0.5D);
        Boolean rerankRequested = config.get("rerankEnabled") instanceof Boolean enabled ? enabled : null;
        String evidencePolicy = normalizeKnowledgeEvidencePolicy(config.get("evidencePolicy"));
        WorkflowExecutionIdentity identity = RuntimeTrustedExecutionContexts.identity(context);
        // Only a Control-verified platform console user carries the PLATFORM identity domain for
        // platform-scoped file ACL grants; business-system users carry PROJECT:<code> for audit
        // isolation without colliding with platform user IDs.
        String userId = identity.canResolveUserAcl() ? identity.userId() : null;
        String identityDomain = null;
        if (identity.canResolveUserAcl()) {
            if (identity.source() == WorkflowExecutionIdentity.Source.AGENT) {
                identityDomain = "PLATFORM";
            } else if (StringUtils.hasText(identity.projectCode())) {
                identityDomain = "PROJECT:" + identity.projectCode();
            }
        }
        List<RuntimeKnowledgeRetrievalClient.MetadataFilter> metadataFilters =
                parseMetadataFilters(config.get("metadataFilters"), context);
        String metadataFilterLogic = "OR".equalsIgnoreCase(text(config.get("metadataFilterLogic"))) ? "OR" : "AND";
        Integer contextWindowChunks = config.get("contextWindowChunks") == null
                || String.valueOf(config.get("contextWindowChunks")).isBlank()
                ? null : Math.max(0, Math.min(3, intValue(config.get("contextWindowChunks"), 0)));
        List<String> extraQueries = resolveExpandedQueries(query, config, context);
        try {
            KnowledgeRetrievalResult result = knowledgeClient.retrieve(KnowledgeRetrievalRequest.builder()
                    .query(query)
                    .knowledgeBaseCodes(codes)
                    .sdkKnowledgeBindings(config.containsKey("sdkKnowledgeBindings") ? objectMapper.convertValue(
                            config.get("sdkKnowledgeBindings"), new com.fasterxml.jackson.core.type.TypeReference<List<com.enterprise.ai.common.knowledge.ProjectKnowledgeBinding>>() { }) : null)
                    .userId(userId)
                    .identityDomain(identityDomain)
                    .executionProjectCode(identity.projectTrusted() ? identity.projectCode() : null)
                    .expectedBaseId(config.get("expectedBaseId") == null ? null
                            : Long.valueOf(String.valueOf(config.get("expectedBaseId"))))
                    .traceId(firstText(text(context.get("supervisorTraceId")), text(context.get("traceId"))))
                    .topK(topK)
                    .similarityThreshold(threshold)
                    .searchMode(text(config.get("searchMode")))
                    .rerankEnabled(rerankRequested)
                    .metadataFilters(metadataFilters.isEmpty() ? null : metadataFilters)
                    .metadataFilterLogic(metadataFilters.isEmpty() ? null : metadataFilterLogic)
                    .queries(extraQueries.isEmpty() ? null : extraQueries)
                    .contextWindowChunks(contextWindowChunks)
                    .build());
            if (cancel.isCancelled()) {
                return cancelled(node.getId(), "KNOWLEDGE_RETRIEVAL");
            }
            if (result == null || (result.getCode() != 0 && result.getCode() != 200)) {
                boolean retryable = result == null
                        || RuntimeTransientFailureClassifier.isRetryableHttpStatus(result.getCode());
                return failure("RUNTIME_KNOWLEDGE_FAILED",
                        result == null ? "Knowledge service returned empty response"
                                : firstText(result.getMessage(), "Knowledge retrieval failed"),
                        node.getId(), "KNOWLEDGE_RETRIEVAL", retryable);
            }
            KnowledgeRetrievalData data = result.getData();
            List<KnowledgeHit> hits = data == null || data.getHits() == null ? List.of() : data.getHits();
            List<Map<String, Object>> hitMaps = hits.stream().map(RuntimeIoNodeHandlers::toKnowledgeHitMap).toList();
            String joinedContext = hitMaps.stream()
                    .map(h -> {
                        String c = text(h.get("content"));
                        String t = text(h.get("title"));
                        if (!StringUtils.hasText(c)) return null;
                        return StringUtils.hasText(t) ? "[" + t + "]\n" + c : c;
                    })
                    .filter(StringUtils::hasText)
                    .collect(java.util.stream.Collectors.joining("\n\n"));
            boolean empty = hitMaps.isEmpty();
            String outcome = empty ? "NO_EVIDENCE" : "HIT";
            Map<String, Object> diagnostics = data == null || data.getDiagnostics() == null
                    ? Map.of() : sanitizeKnowledgeDiagnostics(data.getDiagnostics());
            Map<String, Object> structured = new LinkedHashMap<>();
            structured.put("query", query);
            if (!extraQueries.isEmpty()) {
                structured.put("rewrittenQueries", extraQueries);
            }
            if (contextWindowChunks != null && contextWindowChunks > 0) {
                structured.put("contextWindowChunks", contextWindowChunks);
            }
            structured.put("hits", hitMaps);
            structured.put("hitCount", hitMaps.size());
            structured.put("total", hitMaps.size());
            structured.put("context", joinedContext);
            structured.put("outcome", outcome);
            structured.put("empty", empty);
            if (!diagnostics.isEmpty()) {
                structured.put("diagnostics", diagnostics);
            }
            Map<String, Object> metadata = nodeMetadata(node, "KNOWLEDGE_RETRIEVAL");
            metadata.put("structuredOutput", structured);
            metadata.put("evidencePolicy", evidencePolicy);
            metadata.put("retrievalOutcome", outcome);
            metadata.put("empty", empty);
            if ("REQUIRED".equals(evidencePolicy)) {
                metadata.put("route", empty ? "no_evidence" : "evidence");
            }
            Map<String, Object> knowledgeTrace = new LinkedHashMap<>();
            knowledgeTrace.put("queryLength", query.length());
            knowledgeTrace.put("hitCount", hits.size());
            // KNOWLEDGE_BASE means the node left the value to the knowledge base settings.
            knowledgeTrace.put("topK", topK == null ? "KNOWLEDGE_BASE" : topK);
            knowledgeTrace.put("searchMode", firstText(text(config.get("searchMode")), "KNOWLEDGE_BASE"));
            knowledgeTrace.put("rerankApplied", rerankRequested == null ? "KNOWLEDGE_BASE" : rerankRequested);
            knowledgeTrace.put("evidencePolicy", evidencePolicy);
            knowledgeTrace.put("outcome", outcome);
            knowledgeTrace.put("empty", empty);
            if ("REQUIRED".equals(evidencePolicy)) {
                knowledgeTrace.put("route", empty ? "no_evidence" : "evidence");
            }
            copyKnowledgeDiagnostics(knowledgeTrace, diagnostics);
            metadata.put("traceSummary", knowledgeTrace);
            String answer;
            try {
                answer = objectMapper.writeValueAsString(structured);
            } catch (Exception ex) {
                answer = "hitCount=" + hits.size();
            }
            return success(node, "KNOWLEDGE_RETRIEVAL", answer, metadata);
        } catch (Exception ex) {
            if (cancel.isCancelled()) {
                return cancelled(node.getId(), "KNOWLEDGE_RETRIEVAL");
            }
            boolean retryable = RuntimeTransientFailureClassifier.isTransient(ex);
            return failure("RUNTIME_KNOWLEDGE_FAILED",
                    "KNOWLEDGE_RETRIEVAL failed: " + ex.getMessage(), node.getId(), "KNOWLEDGE_RETRIEVAL", retryable);
        }
    }

    private static Map<String, Object> toKnowledgeHitMap(KnowledgeHit hit) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (hit == null) return map;
        if (hit.getId() != null) map.put("id", hit.getId());
        if (hit.getChunkId() != null) map.put("chunkId", hit.getChunkId());
        if (hit.getKnowledgeBaseCode() != null) map.put("knowledgeBaseCode", hit.getKnowledgeBaseCode());
        if (hit.getTitle() != null) map.put("title", hit.getTitle());
        if (hit.getSource() != null) map.put("source", hit.getSource());
        if (hit.getContent() != null) map.put("content", hit.getContent());
        if (hit.getScore() != null) map.put("score", hit.getScore());
        if (hit.getMetadata() != null) map.put("metadata", hit.getMetadata());
        return map;
    }

    private List<RuntimeKnowledgeRetrievalClient.MetadataFilter> parseMetadataFilters(
            Object raw, Map<String, Object> context) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<RuntimeKnowledgeRetrievalClient.MetadataFilter> out = new java.util.ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) continue;
            String field = text(map.get("field"));
            if (!StringUtils.hasText(field)) continue;
            String operator = firstText(text(map.get("operator")), "equals");
            String rawValue = text(map.get("value"));
            String renderedValue = rawValue == null ? "" : valueResolver.renderTemplate(rawValue, context);
            out.add(RuntimeKnowledgeRetrievalClient.MetadataFilter.builder()
                    .field(field)
                    .operator(operator)
                    .value(renderedValue)
                    .build());
            if (out.size() >= 20) break;
        }
        return out;
    }

    private List<String> resolveExpandedQueries(String primaryQuery,
                                                Map<String, Object> config,
                                                Map<String, Object> context) {
        return RuntimeKnowledgeQueryRewriter.expand(
                primaryQuery, config, context, valueResolver, this.modelUsage, objectMapper);
    }

    RuntimeGraphSpecExecutionResult executeHttpRequest(GraphSpec.Node node,
                                                       RuntimeNodeExecutionContext execution) {
        Map<String, Object> context = execution.variables();
        RuntimeGraphSpecExecutionCancellation cancel = execution.cancellation();
        RuntimeEvalExecutionContext evaluation = RuntimeTrustedExecutionContexts.evaluation(context);
        if (evaluation.blocksRawExternalCalls()) {
            return evalSideEffectBlocked(node, "HTTP_REQUEST",
                    "Eval execution blocks raw HTTP_REQUEST nodes until a sandbox HTTP adapter is configured",
                    evaluation);
        }
        Map<String, Object> raw = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> nested = mapValue(raw.get("httpConfig"));
        if (raw.containsKey("marketRef") || nested != null && nested.containsKey("marketRef")) {
            return failure("RUNTIME_HTTP_API_MARKET_BINDING_REQUIRED",
                    "旧市场 HTTP_REQUEST+marketRef 不具备受控来源证明；请从市场接入项目并在 API 详情验证后选择 API 节点",
                    node.getId(), "HTTP_REQUEST");
        }
        if (httpClient == null) {
            return failure("RUNTIME_HTTP_CLIENT_UNAVAILABLE", "HTTP client is unavailable",
                    node.getId(), "HTTP_REQUEST");
        }
        Map<String, Object> config = httpConfig(node);
        String method = firstText(text(config.get("method")), "GET");
        String urlTemplate = text(config.get("url"));
        if (!StringUtils.hasText(urlTemplate)) {
            return failure("RUNTIME_HTTP_URL_REQUIRED", "HTTP_REQUEST requires url",
                    node.getId(), "HTTP_REQUEST");
        }
        String url = firstText(valueResolver.renderTemplate(urlTemplate, context), urlTemplate);
        Map<String, String> queryParams = renderStringMap(mapValue(config.get("queryParams")), context);
        Map<String, String> headers = renderStringMap(mapValue(config.get("headers")), context);
        String bodyType = firstText(text(config.get("bodyType")), "none");
        String body;
        try {
            body = resolveHttpBody(config, bodyType, context);
        } catch (IllegalArgumentException ex) {
            return failure("RUNTIME_HTTP_FILE_RESOLVE_FAILED", ex.getMessage(), node.getId(), "HTTP_REQUEST", false);
        }
        if (cancel.isCancelled()) {
            return cancelled(node.getId(), "HTTP_REQUEST");
        }
        HttpExecutionResult result = httpClient.execute(new HttpExecutionRequest(
                method,
                url,
                queryParams,
                headers,
                bodyType,
                body,
                intValue(config.get("timeoutMs"), WorkflowHttpClient.DEFAULT_TIMEOUT_MS),
                text(config.get("credentialRef")),
                RuntimeTrustedExecutionContexts.identity(context)));
        if (cancel.isCancelled()) {
            return cancelled(node.getId(), "HTTP_REQUEST");
        }
        Map<String, Object> metadata = nodeMetadata(node, "HTTP_REQUEST");
        metadata.put("traceSummary", result.traceSummary());
        metadata.put("retryableFailure", result.retryableFailure());
        if (isDispatchedWriteHttpRequest(method, result)) {
            metadata.put("nonRecoverableWrite", true);
            metadata.put("sideEffectCommitted", true);
        }
        if (!result.success()) {
            metadata.put("structuredOutput", result.structuredOutput());
            return new RuntimeGraphSpecExecutionResult(
                    false, result.code(), result.body(), node.getId(), "HTTP_REQUEST",
                    List.of(step("execute-node", node.getId())), metadata);
        }
        Map<String, Object> structured = result.structuredOutput();
        metadata.put("structuredOutput", structured);
        Optional<BusinessResponseEnvelope.Failure> businessFailure =
                BusinessResponseEnvelope.failure(result.parsedBody());
        if (businessFailure.isPresent()) {
            BusinessResponseEnvelope.Failure failure = businessFailure.get();
            metadata.put("retryableFailure", false);
            if (failure.businessCode() != null) {
                metadata.put("businessCode", failure.businessCode());
            }
            return new RuntimeGraphSpecExecutionResult(
                    false, "RUNTIME_HTTP_BUSINESS_RESPONSE_FAILED", failure.message(),
                    node.getId(), "HTTP_REQUEST", List.of(step("execute-node", node.getId())), metadata);
        }
        String answer;
        try {
            answer = objectMapper.writeValueAsString(structured);
        } catch (Exception ex) {
            answer = "statusCode=" + result.statusCode();
        }
        return success(node, "HTTP_REQUEST", answer, metadata);
    }

    private static boolean isDispatchedWriteHttpRequest(String method, HttpExecutionResult result) {
        if (result == null || !StringUtils.hasText(method)) {
            return false;
        }
        String normalizedMethod = method.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("POST", "PUT", "PATCH", "DELETE").contains(normalizedMethod)) {
            return false;
        }
        if (result.success() || result.statusCode() > 0) {
            return true;
        }
        String code = result.code();
        return "RUNTIME_HTTP_TIMEOUT".equals(code)
                || "RUNTIME_HTTP_RESPONSE_TOO_LARGE".equals(code)
                || "RUNTIME_HTTP_FAILED".equals(code);
    }

    boolean allowsAutomaticHttpRetry(GraphSpec.Node node) {
        Map<String, Object> config = httpConfig(node);
        String method = firstText(text(config.get("method")), "GET");
        boolean allowNonIdempotent = Boolean.TRUE.equals(config.get("retryAllowNonIdempotent"));
        return httpClient == null || httpClient.isIdempotentMethod(method) || allowNonIdempotent;
    }

    boolean isRetryableHttpStatus(int status) {
        return httpClient != null && httpClient.isRetryableStatus(status);
    }

    private String inputText(String expression, Map<String, Object> context) {
        if (!StringUtils.hasText(expression)) {
            return valueResolver.userInputText(context);
        }
        if (expression.contains("{{")) {
            return firstText(valueResolver.renderTemplate(expression, context), "");
        }
        if ("input".equals(expression.trim()) || "userInput".equals(expression.trim())
                || "query".equals(expression.trim())) {
            return valueResolver.userInputText(context);
        }
        Object value = valueResolver.resolveContextValue(expression, context);
        return value == null ? "" : String.valueOf(value);
    }

    private String normalizeKnowledgeEvidencePolicy(Object rawPolicy) {
        String policy = firstText(text(rawPolicy), "OPTIONAL").toUpperCase(Locale.ROOT);
        return "REQUIRED".equals(policy) ? "REQUIRED" : "OPTIONAL";
    }

    private void copyKnowledgeDiagnostics(Map<String, Object> trace, Map<String, Object> diagnostics) {
        if (trace == null || diagnostics == null || diagnostics.isEmpty()) {
            return;
        }
        for (String key : KNOWLEDGE_DIAGNOSTIC_KEYS) {
            Object value = diagnostics.get(key);
            if (value instanceof Number || value instanceof Boolean) {
                trace.put(key, value);
            }
        }
    }

    private Map<String, Object> sanitizeKnowledgeDiagnostics(Map<String, Object> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (String key : KNOWLEDGE_DIAGNOSTIC_KEYS) {
            Object value = diagnostics.get(key);
            if (value instanceof Number || value instanceof Boolean) {
                sanitized.put(key, value);
            }
        }
        return sanitized;
    }

    private Map<String, Object> httpConfig(GraphSpec.Node node) {
        return mergedConfig(node, "httpConfig");
    }

    private Map<String, Object> mergedConfig(GraphSpec.Node node, String nestedKey) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        Map<String, Object> nested = mapValue(config.get(nestedKey));
        if (nested == null || nested.isEmpty()) {
            return config;
        }
        Map<String, Object> merged = new LinkedHashMap<>(nested);
        config.forEach((key, value) -> {
            if (!nestedKey.equals(key) && value != null) {
                merged.put(key, value);
            }
        });
        return merged;
    }

    private String resolveHttpBody(Map<String, Object> config, String bodyType, Map<String, Object> context) {
        String normalizedType = bodyType == null ? "" : bodyType.trim().toLowerCase(Locale.ROOT);
        boolean isMultipart = normalizedType.equals("form-data")
                || normalizedType.equals("multipart")
                || normalizedType.equals("multipart/form-data");
        Object rawBody = config.get("body");
        if (rawBody instanceof Map<?, ?> || rawBody instanceof List<?>) {
            Object rendered = valueResolver.renderInputValue(rawBody, context);
            if (isMultipart && rendered instanceof Map<?, ?> renderedMap) {
                rendered = resolveMultipartBodyMap(renderedMap, context);
            }
            try {
                return objectMapper.writeValueAsString(rendered);
            } catch (Exception ignored) {
                return String.valueOf(rendered);
            }
        }
        String body = text(rawBody);
        if (StringUtils.hasText(body)) {
            String renderedBody = body.contains("{{") ? valueResolver.renderTemplate(body, context) : body;
            if (isMultipart && renderedBody != null && renderedBody.trim().startsWith("{")
                    && renderedBody.contains(RuntimeWorkflowFileResolver.FILE_REF_PREFIX)) {
                try {
                    Map<?, ?> parsed = objectMapper.readValue(renderedBody, LinkedHashMap.class);
                    return objectMapper.writeValueAsString(resolveMultipartBodyMap(parsed, context));
                } catch (IllegalArgumentException ex) {
                    throw ex;
                } catch (Exception ignored) {
                    // Fall through to raw renderedBody.
                }
            }
            return renderedBody;
        }
        if ((normalizedType.equals("form-urlencoded") || normalizedType.equals("x-www-form-urlencoded") || isMultipart)
                && config.get("formFields") instanceof List<?> formFields && !formFields.isEmpty()) {
            Map<String, Object> formMap = new LinkedHashMap<>();
            for (Object item : formFields) {
                if (!(item instanceof Map<?, ?> field)) continue;
                String key = text(field.get("key"));
                if (!StringUtils.hasText(key)) key = text(field.get("name"));
                if (!StringUtils.hasText(key)) continue;
                Object rawVal = field.get("value");
                Object renderedVal = rawVal == null ? "" : valueResolver.renderInputValue(rawVal, context);
                String fType = firstText(text(field.get("type")), "text").toLowerCase(Locale.ROOT);
                String fileRef = extractWorkflowFileRef(renderedVal, "file".equals(fType));
                if (isMultipart && fileRef != null) {
                    formMap.put(key, resolveWorkflowFilePartObject(fileRef, field, context));
                } else if ("file".equals(fType) && renderedVal instanceof CharSequence cs) {
                    String s = cs.toString().trim();
                    Map<String, Object> fileObj = new LinkedHashMap<>();
                    String fn = firstText(text(field.get("fileName")), text(field.get("filename")), "upload.bin");
                    fileObj.put("fileName", fn);
                    String mime = firstText(text(field.get("mimeType")), text(field.get("contentType")));
                    if (StringUtils.hasText(mime)) fileObj.put("mimeType", mime);
                    if (s.regionMatches(true, 0, "data:", 0, 5)) {
                        fileObj.put("dataUri", s);
                    } else {
                        fileObj.put("base64", s);
                    }
                    formMap.put(key, fileObj);
                } else {
                    formMap.put(key, renderedVal);
                }
            }
            if (!formMap.isEmpty()) {
                try {
                    return objectMapper.writeValueAsString(formMap);
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        return body;
    }

    private Map<String, Object> resolveMultipartBodyMap(Map<?, ?> source, Map<String, Object> context) {
        Map<String, Object> out = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            String key = String.valueOf(k);
            String fileRef = extractWorkflowFileRef(v, false);
            if (fileRef != null) {
                out.put(key, resolveWorkflowFilePartObject(fileRef, v instanceof Map<?, ?> m ? m : null, context));
            } else {
                out.put(key, v);
            }
        });
        return out;
    }

    private String extractWorkflowFileRef(Object value, boolean allowBareWffId) {
        if (value instanceof CharSequence cs) {
            String s = cs.toString().trim();
            if (RuntimeWorkflowFileResolver.isFileRef(s) || (allowBareWffId && s.startsWith("wff_"))) {
                return s;
            }
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            String ref = firstText(text(map.get("fileRef")), text(map.get("fileId")));
            if (StringUtils.hasText(ref) && (RuntimeWorkflowFileResolver.isFileRef(ref) || ref.startsWith("wff_"))) {
                return ref;
            }
        }
        return null;
    }

    private Map<String, Object> resolveWorkflowFilePartObject(String fileRef,
                                                              Map<?, ?> fieldMeta,
                                                              Map<String, Object> context) {
        RuntimeWorkflowFileResolver resolver = this.workflowFileResolver;
        if (resolver == null) {
            throw new IllegalArgumentException("HTTP_REQUEST 文件引用解析服务未配置，无法读取：" + fileRef);
        }
        String workflowId = text(context.get("workflowId"));
        if (!StringUtils.hasText(workflowId)) {
            throw new IllegalArgumentException("HTTP_REQUEST 缺少 workflowId 上下文，无法校验临时文件归属：" + fileRef);
        }
        RuntimeWorkflowFileResolver.ResolvedWorkflowFile resolved = resolver.resolve(workflowId, fileRef);
        if (resolved == null || (!StringUtils.hasText(resolved.base64()) && !StringUtils.hasText(resolved.dataUri()))) {
            throw new IllegalArgumentException("HTTP_REQUEST 未找到临时文件内容：" + fileRef);
        }
        Map<String, Object> fileObj = new LinkedHashMap<>();
        String fn = firstText(
                fieldMeta == null ? null : text(fieldMeta.get("fileName")),
                fieldMeta == null ? null : text(fieldMeta.get("filename")),
                resolved.fileName(),
                "upload.bin");
        fileObj.put("fileName", fn);
        String mime = firstText(
                fieldMeta == null ? null : text(fieldMeta.get("mimeType")),
                fieldMeta == null ? null : text(fieldMeta.get("contentType")),
                resolved.contentType(),
                "application/octet-stream");
        fileObj.put("mimeType", mime);
        if (StringUtils.hasText(resolved.base64())) {
            fileObj.put("base64", resolved.base64());
        } else {
            fileObj.put("dataUri", resolved.dataUri());
        }
        return fileObj;
    }

    private Map<String, String> renderStringMap(Map<String, Object> source, Map<String, Object> context) {
        Map<String, String> rendered = new LinkedHashMap<>();
        if (source == null) {
            return rendered;
        }
        source.forEach((key, value) -> {
            if (StringUtils.hasText(key)) {
                Object resolved = valueResolver.renderInputValue(value, context);
                rendered.put(key, resolved == null ? "" : String.valueOf(resolved));
            }
        });
        return rendered;
    }

    private List<String> stringList(Object value) {
        if (value instanceof List<?> items) {
            return items.stream().map(this::text).filter(StringUtils::hasText).toList();
        }
        if (value instanceof String raw && StringUtils.hasText(raw)) {
            return List.of(raw.trim());
        }
        return List.of();
    }

    private RuntimeGraphSpecExecutionResult success(GraphSpec.Node node,
                                                    String nodeType,
                                                    String answer,
                                                    Map<String, Object> metadata) {
        return new RuntimeGraphSpecExecutionResult(
                true, "RUNTIME_GRAPH_EXECUTED", answer, node.getId(), nodeType,
                List.of(step("execute-node", node.getId())), metadata);
    }

    private RuntimeGraphSpecExecutionResult cancelled(String nodeId, String nodeType) {
        return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", nodeId, nodeType);
    }

    private RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String nodeType) {
        return failure(code, answer, nodeId, nodeType, false);
    }

    private RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String nodeType,
                                                    boolean retryableFailure) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (StringUtils.hasText(nodeId)) metadata.put("nodeId", nodeId);
        if (StringUtils.hasText(nodeType)) metadata.put("nodeType", nodeType);
        if (retryableFailure) metadata.put("retryableFailure", true);
        return new RuntimeGraphSpecExecutionResult(false, code, answer, nodeId, nodeType, List.of(), metadata);
    }

    private RuntimeGraphSpecExecutionResult evalSideEffectBlocked(GraphSpec.Node node,
                                                                  String nodeType,
                                                                  String message,
                                                                  RuntimeEvalExecutionContext evaluation) {
        Map<String, Object> metadata = nodeMetadata(node, nodeType);
        metadata.put("evalMode", evaluation.mode().name());
        putIfPresent(metadata, "experimentId", evaluation.experimentId());
        putIfPresent(metadata, "itemId", evaluation.itemId());
        return new RuntimeGraphSpecExecutionResult(
                false, "EVAL_SIDE_EFFECT_BLOCKED", message, node.getId(), nodeType,
                List.of(step("eval-side-effect-blocked", node.getId())), metadata);
    }

    private Map<String, Object> nodeMetadata(GraphSpec.Node node, String nodeType) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", node.getId());
        metadata.put("nodeType", nodeType);
        return metadata;
    }

    private Map<String, Object> step(String name, String detail) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("name", name);
        step.put("detail", detail);
        return step;
    }

    private void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) target.put(key, value);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private int intValue(Object value, int fallback) {
        if (value instanceof Number number) return number.intValue();
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                // Use fallback.
            }
        }
        return fallback;
    }

    private double doubleValue(Object value, double fallback) {
        if (value instanceof Number number) return number.doubleValue();
        if (value != null) {
            try {
                return Double.parseDouble(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                // Use fallback.
            }
        }
        return fallback;
    }

    private String text(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value);
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) return value.trim();
        }
        return null;
    }
}
