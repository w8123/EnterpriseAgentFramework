package com.enterprise.ai.model.service;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.ModelInstanceEntity;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.enterprise.ai.model.instance.ModelInstanceRuntimeCache;
import com.enterprise.ai.model.instance.ModelInstanceService;
import com.enterprise.ai.model.instance.ModelProtocol;
import com.enterprise.ai.model.instance.ModelFeatures;
import com.enterprise.ai.model.instance.ModelType;
import com.enterprise.ai.model.runtime.OpenAiCompatibleRuntimeClient;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class ModelRoutingService {

    private static final Logger log = LoggerFactory.getLogger(ModelRoutingService.class);
    public static final int MAX_FALLBACK_CANDIDATES = 4;

    private final ModelInstanceService modelInstanceService;
    private final ModelInstanceRuntimeCache runtimeCache;
    private final OpenAiCompatibleRuntimeClient openAiCompatibleRuntimeClient;

    public ChatResponse chat(ChatRequest request) {
        List<ModelInstanceRuntime> candidates = resolveCandidateChain(
                request.getModelInstanceId(), request.getFallbackModelInstanceIds(), ModelType.LLM,
                Boolean.TRUE.equals(request.getDisableFallback()));
        return executeWithFallback(eligible(candidates,request,false), "chat",
                runtime -> openAiCompatibleRuntimeClient.chat(runtime, request));
    }

    public Flux<ModelStreamEvent> chatStreamEvents(ChatRequest request) {
        List<ModelInstanceRuntime> candidates = resolveCandidateChain(
                request.getModelInstanceId(), request.getFallbackModelInstanceIds(), ModelType.LLM,
                Boolean.TRUE.equals(request.getDisableFallback()));
        return streamWithFallback(eligible(candidates, request, true),
                runtime -> openAiCompatibleRuntimeClient.chatStreamEvents(runtime, request));
    }

    public EmbeddingResponse embed(EmbeddingRequest request) {
        List<ModelInstanceRuntime> candidates = resolveCandidateChain(
                request.getModelInstanceId(), request.getFallbackModelInstanceIds(), ModelType.EMBEDDING, false);
        return executeWithFallback(candidates, "embed",
                runtime -> openAiCompatibleRuntimeClient.embed(runtime, request.getTexts()));
    }

    public RerankResponse rerank(RerankRequest request) {
        List<ModelInstanceRuntime> candidates = resolveCandidateChain(
                request.getModelInstanceId(), request.getFallbackModelInstanceIds(), ModelType.RERANKER, false);
        return executeWithFallback(candidates, "rerank",
                runtime -> openAiCompatibleRuntimeClient.rerank(runtime, request));
    }

    /** Both callers have already checked project ownership, type and model compatibility. */
    public static List<ModelInstanceRuntime> eligible(List<ModelInstanceRuntime> chain, ChatRequest request, boolean stream) {
        var required = ModelFeatures.required(request, stream);
        var primary = chain.get(0);
        var context = stream ? ModelMeter.Call.current() : null;
        return chain.stream()
                .filter(candidate -> candidate == primary || ModelFeatures.accepts(candidate, required, true))
                .map(candidate -> stream ? candidate.toBuilder().call(context).build() : candidate).toList();
    }

    public static boolean isRetryableFailoverError(Throwable error) {
        if (error instanceof ModelMeter.QuotaExceeded) return false;
        if (error instanceof BizException biz) {
            int code = biz.getCode();
            return code == 408 || code == 429 || (code >= 500 && code <= 599);
        }
        return error instanceof IOException || error instanceof TimeoutException;
    }

    public static List<String> configuredFallbackIds(ModelInstanceRuntime runtime) {
        if (runtime == null || runtime.getDefaultOptions() == null) {
            return List.of();
        }
        Object raw = runtime.getDefaultOptions().get("fallbackInstanceIds");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (item != null) {
                String trimmed = String.valueOf(item).trim();
                if (!trimmed.isEmpty()) {
                    out.add(trimmed);
                }
            }
        }
        return out;
    }

    public static <T> T executeWithFallback(List<ModelInstanceRuntime> candidates,
                                      String operation,
                                      Function<ModelInstanceRuntime, T> action) {
        RuntimeException lastError = null;
        for (int i = 0; i < candidates.size(); i++) {
            ModelInstanceRuntime candidate = candidates.get(i);
            try {
                return action.apply(candidate);
            } catch (RuntimeException ex) {
                lastError = ex;
                if (i + 1 >= candidates.size() || !isRetryableFailoverError(ex)) {
                    throw ex;
                }
                log.warn("model.fallback op={} primaryOrPrev={} next={} reason={}",
                        operation, candidate.getId(), candidates.get(i + 1).getId(), ex.getMessage());
            }
        }
        throw lastError != null ? lastError : new BizException(502, "模型调用失败，无可用候选模型实例");
    }

    public static Flux<ModelStreamEvent> streamWithFallback(List<ModelInstanceRuntime> candidates,
            Function<ModelInstanceRuntime, Flux<ModelStreamEvent>> action) {
        return Flux.defer(() -> streamWithFallback(candidates, 0, action));
    }

    private static Flux<ModelStreamEvent> streamWithFallback(List<ModelInstanceRuntime> candidates, int index,
            Function<ModelInstanceRuntime, Flux<ModelStreamEvent>> action) {
        ModelInstanceRuntime candidate = candidates.get(index);
        boolean hasNextCandidate = index + 1 < candidates.size();
        AtomicBoolean emitted = new AtomicBoolean(false);
        AtomicReference<ModelStreamEvent> suppressedPreEmitError = new AtomicReference<>();
        return Flux.defer(() -> action.apply(candidate))
                .concatMap(ev -> {
                    if (isSubstantiveStreamEvent(ev)) {
                        emitted.set(true);
                        ModelStreamEvent prevError = suppressedPreEmitError.getAndSet(null);
                        return prevError != null ? Flux.just(prevError, ev) : Flux.just(ev);
                    }
                    if (!emitted.get() && hasNextCandidate) {
                        suppressedPreEmitError.set(ev);
                        return Flux.empty();
                    }
                    return Flux.just(ev);
                })
                .concatWith(Flux.defer(() -> {
                    ModelStreamEvent heldError = suppressedPreEmitError.getAndSet(null);
                    if (heldError == null) {
                        return Flux.empty();
                    }
                    if (!emitted.get() && hasNextCandidate
                            && ModelStreamEvent.CODE_STREAM_INTERRUPTED.equals(heldError.getCode())) {
                        return Flux.error(new BizException(502, heldError.getMessage()));
                    }
                    return Flux.just(heldError);
                }))
                .onErrorResume(err -> {
                    if (!emitted.get() && hasNextCandidate && isRetryableFailoverError(err)) {
                        suppressedPreEmitError.set(null);
                        log.warn("model.stream.fallback prev={} next={} reason={}",
                                candidate.getId(), candidates.get(index + 1).getId(), err.getMessage());
                    return streamWithFallback(candidates, index + 1, action);
                    }
                    ModelStreamEvent heldError = suppressedPreEmitError.getAndSet(null);
                    if (heldError != null) {
                        return Flux.concat(Flux.just(heldError), Flux.error(err));
                    }
                    return Flux.error(err);
                });
    }

    private static boolean isSubstantiveStreamEvent(ModelStreamEvent event) {
        return event != null && !ModelStreamEvent.ERROR.equals(event.getType());
    }

    private List<ModelInstanceRuntime> resolveCandidateChain(String primaryId,
                                                             List<String> requestFallbacks,
                                                             ModelType expectedType, boolean disableFallback) {
        ModelInstanceRuntime primary = resolveRuntime(primaryId);
        assertModelType(primary, expectedType);
        // The signed application scope authorizes the selected model only. Instance-level
        // defaults cannot silently add another billable target.
        if (disableFallback || ModelMeter.Call.current().independent()) return List.of(primary);

        LinkedHashSet<String> seenIds = new LinkedHashSet<>();
        seenIds.add(primaryId.trim());
        List<String> extraIds = new ArrayList<>();
        if (requestFallbacks != null) {
            extraIds.addAll(requestFallbacks);
        }
        extraIds.addAll(configuredFallbackIds(primary));

        List<ModelInstanceRuntime> chain = new ArrayList<>(MAX_FALLBACK_CANDIDATES);
        chain.add(primary);
        for (String fbId : extraIds) {
            if (chain.size() >= MAX_FALLBACK_CANDIDATES) {
                break;
            }
            if (fbId == null || fbId.isBlank()) {
                continue;
            }
            String normalized = fbId.trim();
            if (!seenIds.add(normalized)) {
                continue;
            }
            try {
                ModelInstanceRuntime fbRuntime = resolveRuntime(normalized);
                if (expectedType.name().equals(fbRuntime.getModelType()) && ModelFeatures.compatible(primary,fbRuntime)) {
                    chain.add(fbRuntime);
                }
            } catch (RuntimeException unavailableFallback) {
                log.debug("Skipping unavailable fallback model instance {}: {}",
                        normalized, unavailableFallback.getMessage());
            }
        }
        return chain;
    }

    private ModelInstanceRuntime resolveRuntime(String modelInstanceId) {
        if (modelInstanceId == null || modelInstanceId.isBlank()) {
            throw new BizException(400, "还没有选择模型。请先到模型中心添加并测试一个模型，再在这里选择它");
        }
        long started = System.nanoTime();
        ModelInstanceRuntime cached = runtimeCache.getIfPresent(modelInstanceId);
        if (cached != null) {
            long cacheHitMs = (System.nanoTime() - started) / 1_000_000L;
            if (cacheHitMs >= 50L) {
                log.info("model.resolveRuntime cacheHitMs={} modelInstanceId={}", cacheHitMs, modelInstanceId);
            }
            return cached;
        }
        ModelInstanceEntity entity = modelInstanceService.getActiveEntity(modelInstanceId);
        ModelInstanceRuntime runtime = modelInstanceService.toRuntime(entity);
        long resolveMs = (System.nanoTime() - started) / 1_000_000L;
        if (resolveMs >= 100L) {
            log.info("model.resolveRuntime dbMs={} modelInstanceId={} status=ACTIVE",
                    resolveMs, modelInstanceId);
        }
        if (!ModelProtocol.OPENAI_COMPATIBLE.name().equals(runtime.getProtocol())) {
            throw new BizException(400, "Only OPENAI_COMPATIBLE model instances are supported");
        }
        runtimeCache.put(modelInstanceId, runtime);
        return runtime;
    }

    private void assertModelType(ModelInstanceRuntime runtime, ModelType expected) {
        if (runtime.getModelType() == null || !expected.name().equals(runtime.getModelType())) {
            throw new BizException(400, expected.name() + " operation requires a " + expected.name()
                    + " model instance, got: " + runtime.getModelType());
        }
    }
}
