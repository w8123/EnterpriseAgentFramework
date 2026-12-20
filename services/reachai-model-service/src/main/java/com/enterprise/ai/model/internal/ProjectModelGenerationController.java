package com.enterprise.ai.model.internal;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.ModelInstanceEntity;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.enterprise.ai.model.instance.ModelInstanceService;
import com.enterprise.ai.model.instance.ModelProtocol;
import com.enterprise.ai.model.instance.ModelType;
import com.enterprise.ai.model.runtime.OpenAiCompatibleRuntimeClient;
import com.enterprise.ai.model.service.ChatRequest;
import com.enterprise.ai.model.service.ChatResponse;
import com.enterprise.ai.model.service.EmbeddingResponse;
import com.enterprise.ai.model.service.ModelRoutingService;
import com.enterprise.ai.model.service.ModelStreamEvent;
import com.enterprise.ai.model.service.RerankRequest;
import com.enterprise.ai.model.service.RerankResponse;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/** Control signs the authorized project, configured instance and request bytes together. */
@RestController
@RequiredArgsConstructor
public class ProjectModelGenerationController {
    private static final Logger log = LoggerFactory.getLogger(ProjectModelGenerationController.class);
    private static final int DEFAULT_MAX_TOKENS = 2048;
    private static final int CHAT_MAX_TOKENS_CAP = 8192;
    private static final Set<String> ALLOWED_CHAT_ROLES = Set.of("system", "user", "assistant", "tool");
    private static final Set<String> ALLOWED_OPTION_KEYS = Set.of(
            "temperature", "top_p", "stop", "seed", "response_format", "presence_penalty", "frequency_penalty");

    private final ModelInstanceService instances;
    private final OpenAiCompatibleRuntimeClient provider;

    @PostMapping("/internal/model/project-generation")
    public ApiResult<ChatResponse> generate(@Valid @RequestBody Generation input) {
        ModelInstanceRuntime runtime = requireAuthorizedRuntime(input.projectCode(), input.modelInstanceId(), ModelType.LLM);
        var messages = new ArrayList<ChatRequest.ChatMessage>();
        Map<String, Object> options = new LinkedHashMap<>();
        applyTokenCeiling(runtime, options, null, DEFAULT_MAX_TOKENS);
        if ("json".equals(input.format())) {
            messages.add(ChatRequest.ChatMessage.builder().role("system").content("Return one JSON object.").build());
            options.put("response_format", Map.of("type", "json_object"));
        }
        messages.add(ChatRequest.ChatMessage.builder().role("user").content(input.prompt()).build());
        return ApiResult.ok(provider.chat(runtime, ChatRequest.builder().modelInstanceId(input.modelInstanceId())
                .messages(messages).options(options).build()));
    }

    @PostMapping("/internal/model/project-chat")
    public ApiResult<ChatResponse> chat(@Valid @RequestBody ProjectChat input) {
        List<ModelInstanceRuntime> candidates = resolveAuthorizedCandidates(
                input.projectCode(), input.modelInstanceId(), input.fallbackModelInstanceIds(), ModelType.LLM);
        return ApiResult.ok(executeWithFallback(ModelRoutingService.eligible(candidates,buildProjectChatRequest(candidates.get(0),input),false), "project-chat", runtime -> {
            ChatRequest chatRequest = buildProjectChatRequest(runtime, input);
            return provider.chat(runtime, chatRequest);
        }));
    }

    @PostMapping(value = "/internal/model/project-chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<Flux<ModelStreamEvent>> chatStream(@Valid @RequestBody ProjectChat input) {
        List<ModelInstanceRuntime> candidates = resolveAuthorizedCandidates(
                input.projectCode(), input.modelInstanceId(), input.fallbackModelInstanceIds(), ModelType.LLM);
        // Validate messages upfront against primary candidate so invalid requests fail-fast with 400.
        candidates=ModelRoutingService.eligible(candidates,buildProjectChatRequest(candidates.get(0), input),true);
        Flux<ModelStreamEvent> events = streamWithFallback(candidates, 0, input)
                .onErrorMap(e -> e instanceof BizException ? e
                        : new BizException(502, "模型流处理失败，请检查模型配置后重试。"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache().noTransform())
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(events);
    }

    @PostMapping("/internal/model/project-embedding")
    public ApiResult<EmbeddingResponse> embed(@Valid @RequestBody ProjectEmbedding input) {
        List<ModelInstanceRuntime> candidates = resolveAuthorizedCandidates(
                input.projectCode(), input.modelInstanceId(), input.fallbackModelInstanceIds(), ModelType.EMBEDDING);
        if (input.texts().size() > 64) {
            throw new BizException(400, "project embedding accepts at most 64 texts per call");
        }
        int totalChars = 0;
        List<String> sanitized = new ArrayList<>(input.texts().size());
        for (String item : input.texts()) {
            if (item == null || item.isBlank() || item.length() > 8_000) {
                throw new BizException(400, "each embedding text must be non-blank and at most 8000 characters");
            }
            totalChars += item.length();
            if (totalChars > 64_000) {
                throw new BizException(400, "total embedding input exceeds 64000 characters");
            }
            sanitized.add(item);
        }
        return ApiResult.ok(executeWithFallback(candidates, "project-embedding",
                runtime -> provider.embed(runtime, sanitized)));
    }

    @PostMapping("/internal/model/project-rerank")
    public ApiResult<RerankResponse> rerank(@Valid @RequestBody ProjectRerank input) {
        List<ModelInstanceRuntime> candidates = resolveAuthorizedCandidates(
                input.projectCode(), input.modelInstanceId(), input.fallbackModelInstanceIds(), ModelType.RERANKER);
        if (input.documents().size() > 100) {
            throw new BizException(400, "project rerank accepts at most 100 documents per call");
        }
        List<String> docs = new ArrayList<>(input.documents().size());
        for (String doc : input.documents()) {
            if (doc == null || doc.isBlank() || doc.length() > 8_000) {
                throw new BizException(400, "each rerank document must be non-blank and at most 8000 characters");
            }
            docs.add(doc);
        }
        Integer topN = input.topN();
        if (topN != null && (topN < 1 || topN > docs.size())) {
            topN = Math.max(1, Math.min(docs.size(), topN));
        }
        Integer effectiveTopN = topN;
        return ApiResult.ok(executeWithFallback(candidates, "project-rerank",
                runtime -> provider.rerank(runtime, RerankRequest.builder()
                        .modelInstanceId(runtime.getId())
                        .query(input.query())
                        .documents(docs)
                        .topN(effectiveTopN)
                        .build())));
    }

    private <T> T executeWithFallback(List<ModelInstanceRuntime> candidates,
                                      String operation,
                                      Function<ModelInstanceRuntime, T> action) {
        RuntimeException lastError = null;
        for (int i = 0; i < candidates.size(); i++) {
            ModelInstanceRuntime candidate = candidates.get(i);
            try {
                return action.apply(candidate);
            } catch (RuntimeException ex) {
                lastError = ex;
                if (i + 1 >= candidates.size() || !ModelRoutingService.isRetryableFailoverError(ex)) {
                    throw ex;
                }
                log.warn("project.model.fallback op={} prev={} next={} reason={}",
                        operation, candidate.getId(), candidates.get(i + 1).getId(), ex.getMessage());
            }
        }
        throw lastError != null ? lastError : new BizException(502, "模型调用失败，无可用候选模型实例");
    }

    private Flux<ModelStreamEvent> streamWithFallback(List<ModelInstanceRuntime> candidates,
                                                      int index,
                                                      ProjectChat input) {
        ModelInstanceRuntime candidate = candidates.get(index);
        ChatRequest req = buildProjectChatRequest(candidate, input);
        AtomicBoolean emitted = new AtomicBoolean(false);
        return Flux.defer(() -> provider.chatStreamEvents(candidate, req))
                .doOnNext(ev -> emitted.set(true))
                .onErrorResume(err -> {
                    if (!emitted.get() && index + 1 < candidates.size()
                            && ModelRoutingService.isRetryableFailoverError(err)) {
                        log.warn("project.model.stream.fallback prev={} next={} reason={}",
                                candidate.getId(), candidates.get(index + 1).getId(), err.getMessage());
                        return streamWithFallback(candidates, index + 1, input);
                    }
                    return Flux.error(err);
                });
    }

    private List<ModelInstanceRuntime> resolveAuthorizedCandidates(String projectCode,
                                                                   String primaryId,
                                                                   List<String> explicitFallbacks,
                                                                   ModelType expectedType) {
        ModelInstanceRuntime primary = requireAuthorizedRuntime(projectCode, primaryId, expectedType);
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        seen.add(primaryId.trim());

        List<ModelInstanceRuntime> chain = new ArrayList<>(ModelRoutingService.MAX_FALLBACK_CANDIDATES);
        chain.add(primary);

        if (explicitFallbacks != null) {
            for (String fbId : explicitFallbacks) {
                if (chain.size() >= ModelRoutingService.MAX_FALLBACK_CANDIDATES) break;
                if (fbId == null || fbId.isBlank() || !seen.add(fbId.trim())) continue;
                // Explicit request fallbacks must pass authorization checks strictly (403 on cross-project).
                chain.add(requireAuthorizedRuntime(projectCode, fbId.trim(), expectedType));
            }
        }

        for (String configuredFb : ModelRoutingService.configuredFallbackIds(primary)) {
            if (chain.size() >= ModelRoutingService.MAX_FALLBACK_CANDIDATES) break;
            if (configuredFb == null || configuredFb.isBlank() || !seen.add(configuredFb.trim())) continue;
            try {
                chain.add(requireAuthorizedRuntime(projectCode, configuredFb.trim(), expectedType));
            } catch (RuntimeException skipped) {
                log.debug("Skipping unavailable configured fallback {}: {}", configuredFb, skipped.getMessage());
            }
        }
        chain.removeIf(other -> other!=primary && !com.enterprise.ai.model.instance.ModelFeatures.compatible(
                primary, other.getProjectCode()!=null && projectCode.equals(other.getProjectCode()) ?
                    other.toBuilder().projectCode(primary.getProjectCode()).build() : other));
        return chain;
    }

    private ModelInstanceRuntime requireAuthorizedRuntime(String projectCode,
                                                          String modelInstanceId,
                                                          ModelType expectedType) {
        ModelInstanceEntity entity = instances.getActiveEntity(modelInstanceId);
        if (entity.getProjectCode() != null && !projectCode.equals(entity.getProjectCode())) {
            throw new BizException(403, "model is outside project scope");
        }
        ModelInstanceRuntime runtime = instances.toRuntime(entity);
        if (!expectedType.name().equals(runtime.getModelType())
                || !ModelProtocol.OPENAI_COMPATIBLE.name().equals(runtime.getProtocol())) {
            throw new BizException(400, "project resource requires an OpenAI-compatible " + expectedType.name() + " instance");
        }
        return runtime;
    }

    private ChatRequest buildProjectChatRequest(ModelInstanceRuntime runtime, ProjectChat input) {
        if (input.messages() == null || input.messages().isEmpty() || input.messages().size() > 64) {
            throw new BizException(400, "project chat requires 1 to 64 messages");
        }
        int totalChars = 0;
        List<ChatRequest.ChatMessage> sanitizedMessages = new ArrayList<>(input.messages().size());
        for (ChatRequest.ChatMessage raw : input.messages()) {
            if (raw == null || raw.getRole() == null || !ALLOWED_CHAT_ROLES.contains(raw.getRole().trim())) {
                throw new BizException(400, "invalid chat message role");
            }
            String role = raw.getRole().trim();
            String content = raw.getContent();
            if (content != null) {
                if (content.length() > 32_000) {
                    throw new BizException(400, "chat message content exceeds 32000 characters");
                }
                totalChars += content.length();
            }
            if (totalChars > 96_000) {
                throw new BizException(400, "total chat prompt exceeds 96000 characters");
            }
            List<String> images = raw.getImageUrls();
            if (images != null && images.size() > 8) {
                throw new BizException(400, "at most 8 imageUrls are allowed per message");
            }
            sanitizedMessages.add(ChatRequest.ChatMessage.builder()
                    .role(role)
                    .content(content)
                    .reasoningContent(raw.getReasoningContent())
                    .toolCalls(raw.getToolCalls())
                    .toolCallId(raw.getToolCallId())
                    .name(raw.getName())
                    .imageUrls(images)
                    .build());
        }
        Map<String, Object> options = new LinkedHashMap<>();
        if (input.options() != null) {
            for (Map.Entry<String, Object> entry : input.options().entrySet()) {
                if (entry.getKey() != null && ALLOWED_OPTION_KEYS.contains(entry.getKey()) && entry.getValue() != null) {
                    options.put(entry.getKey(), entry.getValue());
                }
            }
        }
        applyTokenCeiling(runtime, options, input.maxTokens(), CHAT_MAX_TOKENS_CAP);
        return ChatRequest.builder()
                .modelInstanceId(runtime.getId() != null ? runtime.getId() : input.modelInstanceId())
                .messages(sanitizedMessages)
                .tools(input.tools())
                .toolChoice(input.toolChoice())
                .options(options)
                .build();
    }

    private static void applyTokenCeiling(ModelInstanceRuntime runtime,
                                          Map<String, Object> options,
                                          Integer requestedMaxTokens,
                                          int hardCap) {
        String limitKey = runtime.getDefaultOptions() != null && runtime.getDefaultOptions().containsKey("max_completion_tokens")
                ? "max_completion_tokens" : "max_tokens";
        Object configured = runtime.getDefaultOptions() == null ? null : runtime.getDefaultOptions().get(limitKey);
        int instanceCap = configured instanceof Number value
                ? Math.max(1, Math.min(hardCap, value.intValue()))
                : Math.min(DEFAULT_MAX_TOKENS, hardCap);
        int effective = requestedMaxTokens != null && requestedMaxTokens > 0
                ? Math.min(requestedMaxTokens, configured instanceof Number v ? Math.max(1, Math.min(hardCap, v.intValue())) : hardCap)
                : instanceCap;
        options.put(limitKey, effective);
    }

    public record Generation(@NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9_-]{0,95}") String projectCode,
                             @NotBlank String modelInstanceId, @NotBlank @Size(max = 16000) String prompt,
                             @NotBlank @Pattern(regexp = "text|json") String format) { }

    public record ProjectChat(@NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9_-]{0,95}") String projectCode,
                              @NotBlank String modelInstanceId,
                              @NotEmpty List<ChatRequest.ChatMessage> messages,
                              JsonNode tools,
                              JsonNode toolChoice,
                              Integer maxTokens,
                              Map<String, Object> options,
                              List<String> fallbackModelInstanceIds) {
        public ProjectChat(String projectCode,
                           String modelInstanceId,
                           List<ChatRequest.ChatMessage> messages,
                           JsonNode tools,
                           JsonNode toolChoice,
                           Integer maxTokens,
                           Map<String, Object> options) {
            this(projectCode, modelInstanceId, messages, tools, toolChoice, maxTokens, options, null);
        }
    }

    public record ProjectEmbedding(@NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9_-]{0,95}") String projectCode,
                                   @NotBlank String modelInstanceId,
                                   @NotEmpty List<String> texts,
                                   List<String> fallbackModelInstanceIds) {
        public ProjectEmbedding(String projectCode, String modelInstanceId, List<String> texts) {
            this(projectCode, modelInstanceId, texts, null);
        }
    }

    public record ProjectRerank(@NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9_-]{0,95}") String projectCode,
                                @NotBlank String modelInstanceId,
                                @NotBlank @Size(max = 4000) String query,
                                @NotEmpty List<String> documents,
                                Integer topN,
                                List<String> fallbackModelInstanceIds) {
        public ProjectRerank(String projectCode, String modelInstanceId, String query, List<String> documents, Integer topN) {
            this(projectCode, modelInstanceId, query, documents, topN, null);
        }
    }
}
