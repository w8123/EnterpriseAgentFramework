package com.enterprise.ai.model.runtime;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.common.net.EgressIpPolicy;
import com.enterprise.ai.model.instance.BailianWorkspace;
import com.enterprise.ai.model.instance.ConnectionConfigSupport;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.enterprise.ai.model.instance.ModelProtectedOptions;
import com.enterprise.ai.model.instance.ModelType;
import com.enterprise.ai.model.instance.ProviderCapabilityCache;
import com.enterprise.ai.model.service.ModelMeter;
import com.enterprise.ai.model.service.ChatRequest;
import com.enterprise.ai.model.service.ChatResponse;
import com.enterprise.ai.model.service.EmbeddingResponse;
import com.enterprise.ai.model.service.ModelStreamEvent;
import com.enterprise.ai.model.service.RerankRequest;
import com.enterprise.ai.model.service.RerankResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Schedulers;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

@Slf4j
@Component
public class OpenAiCompatibleRuntimeClient {

    @FunctionalInterface
    interface DnsLookup {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(8);
    private static final Duration MODEL_LIST_TIMEOUT = Duration.ofSeconds(20);
    /** finish_reason 之后等待流末 usage 块 / [DONE] 的上限，超时即关闭连接按正常结束处理。 */
    private static final Duration USAGE_TAIL_GRACE = Duration.ofMillis(1500);
    private static final int MODEL_LIST_MAX_BYTES = 4 * 1024 * 1024;
    private static final int TONGYI_EMBEDDING_V4_BATCH_SIZE = 10;

    private final ModelMeter meter;
    private final ProviderCapabilityCache liveCatalog;
    private final ObjectMapper objectMapper;
    private final DnsLookup dnsLookup;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Autowired
    public OpenAiCompatibleRuntimeClient(ObjectMapper objectMapper, ModelMeter meter, ProviderCapabilityCache liveCatalog) {
        this(objectMapper, meter, liveCatalog, InetAddress::getAllByName);
    }

    OpenAiCompatibleRuntimeClient(ObjectMapper objectMapper, ModelMeter meter,
                                  ProviderCapabilityCache liveCatalog, DnsLookup dnsLookup) {
        this.objectMapper = objectMapper;
        this.meter = java.util.Objects.requireNonNull(meter);
        this.liveCatalog = java.util.Objects.requireNonNull(liveCatalog);
        this.dnsLookup = java.util.Objects.requireNonNull(dnsLookup);
    }

    public ChatResponse verifyCapability(ModelInstanceRuntime model, String feature) {
        var challenge = CapabilityChallenge.create(feature, objectMapper);
        if (!com.enterprise.ai.model.instance.ModelFeatures.accepts(model, java.util.Set.of(feature), false))
            throw new BizException(400, "当前模型已禁用这项能力或需要专用接口");
        return meter.measure(model, feature + "-check", 0, () -> {
            var response = feature.equals("stream") ? challenge.readStream(streamRaw(model, challenge.request()))
                    : chatRaw(model, challenge.request(), Duration.ofSeconds(45));
            return challenge.validate(response, objectMapper);
        });
    }

    public ChatResponse verifyImage(ModelInstanceRuntime model,ChatRequest request,String expected) {
        if (!com.enterprise.ai.model.instance.ModelFeatures.accepts(model,java.util.Set.of("vision"),false))
            throw new BizException(400,"图片理解已禁用");
        return meter.measure(model,"vision-check",0,()->{
            ChatResponse result=chatRaw(model,request,Duration.ofSeconds(45));
            if (result.getContent()==null || !expected.equals(result.getContent().trim()))
                throw new BizException(422,"未能正确读出样图中的数字，请检查图片理解能力");
            return result;
        });
    }

    public ChatResponse chat(ModelInstanceRuntime runtime, ChatRequest request) {
        return chat(runtime, request, REQUEST_TIMEOUT);
    }

    /** Complete non-streaming response budget, including body consumption on JDK 17. */
    public ChatResponse chat(ModelInstanceRuntime runtime, ChatRequest request, Duration timeout) {
        if (com.enterprise.ai.model.instance.ModelFeatures.decisionOnly(runtime))
            throw new BizException(400, "该决策模型要求 systemone 专用接口，请改选对话模型");
        if (!com.enterprise.ai.model.instance.ModelFeatures.accepts(runtime,
                com.enterprise.ai.model.instance.ModelFeatures.required(request,false),false)) throw new BizException(400,"该模型能力已禁用");
        return meter.measure(runtime,
                com.enterprise.ai.model.instance.ModelFeatures.required(request,false).contains("vision") ? "vision" : "chat",0,()->chatRaw(runtime,request,timeout));
    }

    private ChatResponse chatRaw(ModelInstanceRuntime runtime, ChatRequest request, Duration timeout) {
        if (timeout == null || timeout.isZero() || timeout.isNegative() || timeout.compareTo(REQUEST_TIMEOUT) > 0) {
            throw new IllegalArgumentException("Chat timeout must be positive and at most eight minutes");
        }
        ObjectNode body = buildChatBody(runtime, request, false);
        HttpRequest httpRequest = requestBuilder(runtime, resolvePath(runtime, "chatPath", ModelApiUrl.DEFAULT_CHAT_PATH))
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(toJson(body), StandardCharsets.UTF_8))
                .build();
        CompletableFuture<HttpResponse<String>> responseFuture = null;
        try {
            assertSafeOutboundTarget(httpRequest.uri());
            long deadlineNanos = System.nanoTime() + timeout.toNanos();
            responseFuture = httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            HttpResponse<String> response;
            try {
                // Keep the original cancellable exchange: orTimeout would complete it before cancel can act.
                response = responseFuture.get(Math.max(1L, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (ExecutionException e) {
                if (!isStaleConnectionFailure(e.getCause())) {
                    throw e;
                }
                log.warn("Model instance {} chat call hit a reset pooled connection; retrying once", runtime.getId());
                responseFuture = httpClient.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                response = responseFuture.get(Math.max(1L, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
            }
            ensureSuccess(response.statusCode(), response.body(), runtime);
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode choice = firstChoice(root);
            JsonNode message = choice.path("message");
            return ChatResponse.builder()
                    .content(message.path("content").asText(""))
                    .provider(runtime.getProvider())
                    .model(runtime.getModelName())
                    .usage(OpenAiCompatibleStreamParser.parseUsage(root))
                    .reasoningContent(message.hasNonNull("reasoning_content") ? message.get("reasoning_content").asText() : null)
                    .toolCalls(message.get("tool_calls"))
                    .finishReason(choice.hasNonNull("finish_reason") ? choice.get("finish_reason").asText() : null)
                    .build();
        } catch (TimeoutException e) {
            responseFuture.cancel(true);
            throw chatTimeout(runtime, timeout);
        } catch (InterruptedException e) {
            responseFuture.cancel(true);
            Thread.currentThread().interrupt();
            throw new BizException(502, "模型调用被中断，请重试。");
        } catch (ExecutionException e) {
            responseFuture.cancel(true);
            Throwable cause = e.getCause();
            for (int depth = 0; depth < 8 && (cause instanceof CompletionException || cause instanceof ExecutionException)
                    && cause.getCause() != null; depth++) {
                cause = cause.getCause();
            }
            if (cause instanceof HttpTimeoutException) {
                throw chatTimeout(runtime, timeout);
            }
            if (cause instanceof BizException failure) {
                throw failure;
            }
            throw new BizException(502, ModelProviderErrors.transportFailure("调用模型", baseUrl(runtime), cause));
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            if (responseFuture != null) {
                responseFuture.cancel(true);
            }
            throw new BizException(502, ModelProviderErrors.transportFailure("调用模型", baseUrl(runtime), e));
        }
    }

    /**
     * Idle keep-alive connections are often closed by the provider or a proxy; the first request after a
     * long idle period then fails with "Connection reset" before any response arrives. Such a failure carries
     * no provider answer, so one retry on a fresh connection is safe. Timeouts are never retried.
     */
    private HttpResponse<java.io.InputStream> sendStreamRequest(ModelInstanceRuntime runtime, HttpRequest httpRequest)
            throws java.io.IOException, InterruptedException {
        try {
            return httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        } catch (java.io.IOException e) {
            if (!isStaleConnectionFailure(e)) {
                throw e;
            }
            log.warn("Model instance {} stream call hit a reset pooled connection; retrying once", runtime.getId());
            return httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        }
    }

    static boolean isStaleConnectionFailure(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; depth < 8 && cause != null; depth++) {
            if (cause instanceof HttpTimeoutException) {
                return false;
            }
            if (cause instanceof java.io.IOException io) {
                String message = io.getMessage();
                if (cause instanceof java.net.SocketException
                        || cause instanceof java.io.EOFException
                        || (message != null && (message.contains("Connection reset")
                        || message.contains("closed") || message.contains("EOF reached")))) {
                    return true;
                }
            }
            cause = cause.getCause();
        }
        return false;
    }

    private BizException chatTimeout(ModelInstanceRuntime runtime, Duration timeout) {
        return new BizException(504, ModelProviderErrors.timeout("调用模型", baseUrl(runtime), timeout));
    }

    /**
     * 结构化流式事件：content/reasoning/tool_call deltas、usage、completed、error。
     * 唯一正式模型流路径；不把 reasoning 合并进 content。
     */
    public Flux<ModelStreamEvent> chatStreamEvents(ModelInstanceRuntime runtime, ChatRequest request) {
        if (com.enterprise.ai.model.instance.ModelFeatures.decisionOnly(runtime))
            throw new BizException(400, "该决策模型要求 systemone 专用接口，请改选对话模型");
        if (!com.enterprise.ai.model.instance.ModelFeatures.accepts(runtime,
                com.enterprise.ai.model.instance.ModelFeatures.required(request,true),false)) throw new BizException(400,"该模型能力已禁用");
        var events = streamRaw(runtime, request);
        return meter.stream(runtime, runtime.getCall()==null ?
                com.enterprise.ai.model.service.ModelMeter.Call.current() : runtime.getCall(),events);
    }

    private Flux<ModelStreamEvent> streamRaw(ModelInstanceRuntime runtime, ChatRequest request) {
        String json = toJson(buildChatBody(runtime, request, true));
        return Flux.<ModelStreamEvent>create(sink -> {
            AtomicBoolean cancelled = new AtomicBoolean(false);
            AtomicReference<java.io.InputStream> activeBody = new AtomicReference<>();
            AtomicReference<Thread> workerThread = new AtomicReference<>();
            Runnable cancelAction = () -> {
                if (cancelled.compareAndSet(false, true)) {
                    closeQuietly(activeBody.getAndSet(null));
                    Thread thread = workerThread.get();
                    if (thread != null) {
                        thread.interrupt();
                    }
                }
            };
            sink.onCancel(cancelAction::run);
            sink.onDispose(cancelAction::run);

            Schedulers.boundedElastic().schedule(() -> {
                if (cancelled.get() || sink.isCancelled()) {
                    return;
                }
                workerThread.set(Thread.currentThread());
                try {
                    HttpRequest httpRequest = requestBuilder(runtime, resolvePath(runtime, "chatPath", ModelApiUrl.DEFAULT_CHAT_PATH))
                            .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                            .build();
                    assertSafeOutboundTarget(httpRequest.uri());
                    if (cancelled.get() || sink.isCancelled()) {
                        return;
                    }
                    HttpResponse<java.io.InputStream> response = sendStreamRequest(runtime, httpRequest);
                    java.io.InputStream body = response.body();
                    activeBody.set(body);
                    if (cancelled.get() || sink.isCancelled()) {
                        closeQuietly(body);
                        return;
                    }
                    if (response.statusCode() < 200 || response.statusCode() >= 300) {
                        String errorBody;
                        try (java.io.InputStream errIn = body) {
                            errorBody = errIn == null ? "" : new String(errIn.readAllBytes(), StandardCharsets.UTF_8);
                        }
                        log.warn("Model instance {} stream call failed: HTTP {}",
                                runtime.getId(), response.statusCode());
                        if (!cancelled.get() && !sink.isCancelled()) {
                            String msg = providerErrorMessage(response.statusCode(), errorBody);
                            sink.next(ModelStreamEvent.error(msg));
                            sink.error(new BizException(response.statusCode(), msg));
                        }
                        return;
                    }
                    try (java.io.InputStream ownedBody = body;
                         BufferedReader reader = new BufferedReader(new InputStreamReader(ownedBody, StandardCharsets.UTF_8))) {
                        SseTerminal terminal = drainOpenAiSse(reader, objectMapper, sink::next,
                                () -> Schedulers.parallel().schedule(() -> closeQuietly(ownedBody),
                                        USAGE_TAIL_GRACE.toMillis(), TimeUnit.MILLISECONDS),
                                () -> cancelled.get() || sink.isCancelled());
                        if (!cancelled.get() && !sink.isCancelled()) {
                            emitSseTerminal(sink, terminal);
                        }
                    }
                } catch (Exception e) {
                    if (cancelled.get() || sink.isCancelled()) {
                        Thread.interrupted();
                        return;
                    }
                    String safeMessage = e instanceof BizException ? e.getMessage()
                            : ModelProviderErrors.transportFailure("调用模型", baseUrl(runtime), e);
                    sink.next(ModelStreamEvent.error(safeMessage));
                    sink.error(e instanceof BizException ? e : new BizException(502, safeMessage));
                } finally {
                    workerThread.set(null);
                    closeQuietly(activeBody.getAndSet(null));
                    if (cancelled.get()) {
                        Thread.interrupted();
                    }
                }
            });
        }, FluxSink.OverflowStrategy.BUFFER);
    }

    /**
     * stream_options.include_usage 时供应商在 finish_reason 块之后再发一个 choices 为空的 usage 块，
     * 然后才是 [DONE]。所以 finish_reason 之后继续读到 usage 或 [DONE]；同时调用 onAwaitingUsage
     * 让调用方限时关闭连接，避免不发 [DONE] 又不断开的供应商把调用方挂住。等待期间的读失败按正常结束处理。
     */
    static SseTerminal drainOpenAiSse(BufferedReader reader,
                                      ObjectMapper objectMapper,
                                      java.util.function.Consumer<ModelStreamEvent> onEvent,
                                      Runnable onAwaitingUsage,
                                      BooleanSupplier isCancelled) throws Exception {
        OpenAiCompatibleStreamParser parser = new OpenAiCompatibleStreamParser();
        boolean receivedDone = false;
        boolean awaitingUsage = false;
        String line;
        try {
            while (!isCancelled.getAsBoolean() && (line = reader.readLine()) != null) {
                if (isCancelled.getAsBoolean()) {
                    break;
                }
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(line.indexOf(':') + 1).trim();
                if ("[DONE]".equals(data)) {
                    receivedDone = true;
                    break;
                }
                JsonNode root = objectMapper.readTree(data);
                parser.acceptChunk(root, onEvent);
                if (isCancelled.getAsBoolean()) {
                    break;
                }
                if (parser.finishReason() != null && !parser.finishReason().isBlank()) {
                    if (parser.usageSeen()) {
                        break;
                    }
                    if (!awaitingUsage) {
                        awaitingUsage = true;
                        onAwaitingUsage.run();
                    }
                }
            }
        } catch (java.io.IOException e) {
            if (isCancelled.getAsBoolean()) {
                return SseTerminal.of(receivedDone, parser.finishReason());
            }
            if (!awaitingUsage) {
                throw e;
            }
            log.debug("Model stream tail closed after finish_reason without usage: {}", e.getClass().getSimpleName());
        }
        return SseTerminal.of(receivedDone, parser.finishReason());
    }

    private static void closeQuietly(java.io.InputStream body) {
        if (body == null) {
            return;
        }
        try {
            body.close();
        } catch (java.io.IOException ignored) {
            // already closed
        }
    }

    static void emitSseTerminal(FluxSink<ModelStreamEvent> sink, SseTerminal terminal) {
        if (terminal.normalComplete()) {
            sink.next(ModelStreamEvent.completed(terminal.finishReason()));
            sink.complete();
            return;
        }
        // 提前 EOF：只发 interrupted error，不发 completed
        sink.next(ModelStreamEvent.streamInterrupted());
        sink.complete();
    }

    /** SSE 终态判定结果：正常 completed 或中断。 */
    static final class SseTerminal {
        private final boolean receivedDone;
        private final String finishReason;

        private SseTerminal(boolean receivedDone, String finishReason) {
            this.receivedDone = receivedDone;
            this.finishReason = finishReason;
        }

        static SseTerminal of(boolean receivedDone, String finishReason) {
            String normalized = finishReason == null || finishReason.isBlank() ? null : finishReason.trim();
            return new SseTerminal(receivedDone, normalized);
        }

        boolean receivedDone() {
            return receivedDone;
        }

        String finishReason() {
            return finishReason;
        }

        boolean hasFinishReason() {
            return finishReason != null && !finishReason.isBlank();
        }

        /** [DONE] 或非空 finish_reason 视为兼容正常终态。 */
        boolean normalComplete() {
            return receivedDone || hasFinishReason();
        }
    }

    public EmbeddingResponse embed(ModelInstanceRuntime runtime, List<String> texts) {
        if (!"tongyi".equalsIgnoreCase(runtime.getProvider())
                || !"text-embedding-v4".equalsIgnoreCase(runtime.getModelName())
                || texts == null || texts.size() <= TONGYI_EMBEDDING_V4_BATCH_SIZE) {
            return embedBatch(runtime, texts);
        }

        // 百炼限制每次最多 10 条。逐批校验后按原文顺序合并，避免后续段落和向量错位。
        List<List<Float>> vectors = new ArrayList<>(texts.size());
        int dimension = 0;
        for (int start = 0; start < texts.size(); start += TONGYI_EMBEDDING_V4_BATCH_SIZE) {
            int end = Math.min(start + TONGYI_EMBEDDING_V4_BATCH_SIZE, texts.size());
            EmbeddingResponse batch = embedBatch(runtime, texts.subList(start, end));
            if (batch.getEmbeddings().size() != end - start) {
                throw new BizException(502, "向量模型返回的向量数量与输入段落数不一致");
            }
            if (start == 0) {
                dimension = batch.getDimension();
            }
            for (List<Float> vector : batch.getEmbeddings()) {
                if (dimension == 0 || vector.size() != dimension) {
                    throw new BizException(502, "向量模型返回的向量为空或维度不一致");
                }
                vectors.add(vector);
            }
        }
        return EmbeddingResponse.builder().provider(runtime.getProvider()).model(runtime.getModelName())
                .dimension(dimension).embeddings(vectors).build();
    }

    private EmbeddingResponse embedBatch(ModelInstanceRuntime runtime, List<String> texts) {
        return meter.measure(runtime,
                "embed",1,()->embedBatchRaw(runtime,texts));
    }

    private EmbeddingResponse embedBatchRaw(ModelInstanceRuntime runtime, List<String> texts) {
        ObjectNode body = buildEmbeddingBody(runtime, texts);
        HttpRequest httpRequest = requestBuilder(runtime, resolvePath(runtime, "embeddingPath", ModelApiUrl.DEFAULT_EMBEDDING_PATH))
                .POST(HttpRequest.BodyPublishers.ofString(toJson(body), StandardCharsets.UTF_8))
                .build();
        try {
            assertSafeOutboundTarget(httpRequest.uri());
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            ensureSuccess(response.statusCode(), response.body(), runtime);
            JsonNode root = objectMapper.readTree(response.body());
            List<List<Float>> embeddings = new ArrayList<>();
            for (JsonNode item : root.path("data")) {
                List<Float> vector = new ArrayList<>();
                for (JsonNode value : item.path("embedding")) {
                    vector.add(value.floatValue());
                }
                embeddings.add(vector);
            }
            int dimension = embeddings.isEmpty() ? 0 : embeddings.get(0).size();
            return EmbeddingResponse.builder()
                    .provider(runtime.getProvider())
                    .model(runtime.getModelName())
                    .dimension(dimension)
                    .embeddings(embeddings)
                    .build();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(502, ModelProviderErrors.transportFailure("调用向量模型", baseUrl(runtime), e));
        }
    }

    public RerankResponse rerank(ModelInstanceRuntime runtime, RerankRequest request) {
        return meter.measure(runtime,
                "rerank",request.getDocuments()==null ? 0 : request.getDocuments().size(),()->rerankRaw(runtime,request));
    }

    private RerankResponse rerankRaw(ModelInstanceRuntime runtime, RerankRequest request) {
        ObjectNode body = buildRerankBody(runtime, request);
        boolean bailian = BailianWorkspace.adapter(runtime) == BailianWorkspace.QWEN_RERANK;
        String path = bailian ? "/services/rerank/text-rerank/text-rerank"
                : resolvePath(runtime, "rerankPath", ModelApiUrl.DEFAULT_RERANK_PATH);
        HttpRequest httpRequest = requestBuilder(bailian ? BailianWorkspace.nativeApi(runtime) : runtime, path)
                .POST(HttpRequest.BodyPublishers.ofString(toJson(body), StandardCharsets.UTF_8))
                .build();
        try {
            assertSafeOutboundTarget(httpRequest.uri());
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            ensureSuccess(response.statusCode(), response.body(), runtime);
            JsonNode root = objectMapper.readTree(response.body());
            List<RerankResponse.RerankResult> results = new ArrayList<>();
            JsonNode resultNodes = bailian ? root.at("/output/results")
                    : root.has("results") ? root.path("results") : root.path("data");
            if (bailian && (!resultNodes.isArray() || resultNodes.isEmpty())) {
                throw new BizException(502, "百炼未返回有效的重排结果");
            }
            if (resultNodes.isArray()) {
                for (JsonNode item : resultNodes) {
                    int index = item.has("index") ? item.path("index").asInt()
                            : item.path("document").path("index").asInt(results.size());
                    float score = item.has("relevance_score") ? (float) item.path("relevance_score").asDouble()
                            : (float) item.path("score").asDouble(0);
                    String document = index >= 0 && request.getDocuments() != null && index < request.getDocuments().size()
                            ? request.getDocuments().get(index)
                            : item.path("document").asText(null);
                    results.add(RerankResponse.RerankResult.builder()
                            .index(index)
                            .score(score)
                            .document(document)
                            .build());
                }
            }
            return RerankResponse.builder()
                    .provider(runtime.getProvider())
                    .model(runtime.getModelName())
                    .results(results)
                    .build();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(502, ModelProviderErrors.transportFailure("调用重排模型", baseUrl(runtime), e));
        }
    }

    /**
     * package-visible for unit tests：先写 model/stream/messages，再合并并校验 options，最后写 tools。
     */
    ObjectNode buildChatBody(ModelInstanceRuntime runtime, ChatRequest request, boolean stream) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", runtime.getModelName());
        root.put("stream", stream);
        ArrayNode messages = root.putArray("messages");
        if (request.getMessages() != null) {
            for (ChatRequest.ChatMessage msg : request.getMessages()) {
                ObjectNode m = messages.addObject();
                m.put("role", normalizeRole(msg.getRole()));
                List<String> validImages = validateImageUrls(msg.getImageUrls());
                if (!validImages.isEmpty()) {
                    ArrayNode parts = m.putArray("content");
                    if (msg.getContent() != null && !msg.getContent().isEmpty()) {
                        ObjectNode textPart = parts.addObject();
                        textPart.put("type", "text");
                        textPart.put("text", msg.getContent());
                    }
                    for (String imageUrl : validImages) {
                        ObjectNode imgPart = parts.addObject();
                        imgPart.put("type", "image_url");
                        imgPart.putObject("image_url").put("url", imageUrl);
                    }
                } else {
                    m.put("content", msg.getContent() == null ? "" : msg.getContent());
                }
                if (msg.getName() != null) m.put("name", msg.getName());
                if (msg.getToolCallId() != null) m.put("tool_call_id", msg.getToolCallId());
                if (msg.getReasoningContent() != null) m.put("reasoning_content", msg.getReasoningContent());
                if (msg.getToolCalls() != null) m.set("tool_calls", msg.getToolCalls());
            }
        }
        Map<String, Object> opts = resolveChatOptions(runtime, request);
        opts.forEach((key, value) -> root.set(key, objectMapper.valueToTree(value)));
        if (stream && !root.has("stream_options")) {
            // 请求流末 usage，便于空正文诊断（供应商不支持时会忽略）
            ObjectNode streamOptions = root.putObject("stream_options");
            streamOptions.put("include_usage", true);
        }
        JsonNode tools = request.getTools();
        boolean hasTools = tools != null && !tools.isNull() && (!tools.isArray() || !tools.isEmpty());
        if (hasTools) root.set("tools", tools);
        JsonNode choice = request.getToolChoice();
        // A final-answer round has no tools. Some OpenAI-compatible providers reject even
        // tool_choice="none" when the tools field is absent; omitting it is equivalent here.
        if (choice != null && !choice.isNull()
                && (hasTools || !choice.isTextual() || !"none".equals(choice.asText()))) {
            root.set("tool_choice", choice);
        }
        return root;
    }

    private static final int MAX_VISION_IMAGES_PER_MESSAGE = 8;
    private static final int MAX_VISION_IMAGE_URI_LENGTH = 4 * ((MediaAdapter.MAX_BYTES + 2) / 3) + 32;

    private static List<String> validateImageUrls(List<String> rawUrls) {
        if (rawUrls == null || rawUrls.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String raw : rawUrls) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            if (result.size() >= MAX_VISION_IMAGES_PER_MESSAGE) {
                throw new BizException(400, "单条消息最多支持 " + MAX_VISION_IMAGES_PER_MESSAGE + " 张图片输入。");
            }
            String trimmed = raw.trim();
            if (trimmed.length() > MAX_VISION_IMAGE_URI_LENGTH) {
                throw new BizException(400, "单张图片内容超过大小限制。");
            }
            String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
            boolean allowed = lower.startsWith("https://")
                    || lower.startsWith("http://")
                    || (lower.startsWith("data:image/") && lower.contains(";base64,"));
            if (!allowed) {
                throw new BizException(400, "图片输入仅支持 http(s) URL 或 data:image/*;base64 数据 URI。");
            }
            result.add(trimmed);
        }
        return result;
    }

    /** package-visible：合并 default + request options 并 assertAllowed。 */
    Map<String, Object> resolveChatOptions(ModelInstanceRuntime runtime, ChatRequest request) {
        Map<String, Object> opts = ModelProtectedOptions.mergeOptions(
                runtime == null ? null : runtime.getDefaultOptions(),
                request == null ? null : request.getOptions());
        ModelProtectedOptions.assertAllowed(ModelType.LLM, opts);
        return opts;
    }

    /** package-visible for unit tests. */
    ObjectNode buildEmbeddingBody(ModelInstanceRuntime runtime, List<String> texts) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", runtime.getModelName());
        ArrayNode input = body.putArray("input");
        if (texts != null) {
            for (String text : texts) {
                input.add(text == null ? "" : text);
            }
        }
        Map<String, Object> opts = ModelProtectedOptions.mergeOptions(runtime.getDefaultOptions(), null);
        ModelProtectedOptions.assertAllowed(ModelType.EMBEDDING, opts);
        opts.forEach((key, value) -> body.set(key, objectMapper.valueToTree(value)));
        return body;
    }

    /** package-visible for unit tests. */
    ObjectNode buildRerankBody(ModelInstanceRuntime runtime, RerankRequest request) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", runtime.getModelName());
        body.put("query", request.getQuery() == null ? "" : request.getQuery());
        ArrayNode documents = body.putArray("documents");
        if (request.getDocuments() != null) {
            for (String document : request.getDocuments()) {
                documents.add(document == null ? "" : document);
            }
        }
        if (request.getTopN() != null) {
            body.put("top_n", request.getTopN());
        }
        Map<String, Object> options = ModelProtectedOptions.mergeOptions(
                runtime.getDefaultOptions(),
                request.getOptions());
        ModelProtectedOptions.assertAllowed(ModelType.RERANKER, options);
        options.forEach((key, value) -> body.set(key, objectMapper.valueToTree(value)));
        if (BailianWorkspace.adapter(runtime) == BailianWorkspace.QWEN_RERANK) {
            ObjectNode nativeBody = objectMapper.createObjectNode();
            nativeBody.set("model", body.remove("model"));
            var input = nativeBody.putObject("input");
            input.set("query", body.remove("query"));
            input.set("documents", body.remove("documents"));
            nativeBody.set("parameters", body);
            return nativeBody;
        }
        return body;
    }

    /**
     * 用实例连接配置调用供应商 {@code GET {baseUrl}/models}，列出当前凭证可用的模型。
     */
    public List<UpstreamModel> listModels(ModelInstanceRuntime runtime) {
        try {
            // Only the configured endpoint decides which model IDs this account can access.
            var models = UpstreamModelListParser.parse(fetchModels(runtime, ModelApiUrl.DEFAULT_MODELS_PATH));
            if (!models.isEmpty() && com.enterprise.ai.model.instance.ModelCapabilityCatalog.workspace(
                    runtime.getProvider(), baseUrl(runtime))) {
                models = enrichWorkspace(runtime, models);
            }
            liveCatalog.remember(runtime.getProvider(), runtime.getConnectionConfig(), models);
            return models;
        } catch (BizException e) {
            throw e;
        } catch (HttpTimeoutException e) {
            throw new BizException(504, ModelProviderErrors.timeout("读取模型列表", baseUrl(runtime), MODEL_LIST_TIMEOUT));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(502, "读取模型列表被中断，请重试。");
        } catch (IllegalArgumentException e) {
            throw new BizException(502, "供应商未返回可识别的模型列表，请检查接口地址和协议。");
        } catch (Exception e) {
            throw new BizException(502, ModelProviderErrors.transportFailure("读取模型列表", baseUrl(runtime), e));
        }
    }

    private JsonNode fetchModels(ModelInstanceRuntime runtime, String path) throws Exception {
        return fetchModels(runtime, path, MODEL_LIST_TIMEOUT);
    }

    private JsonNode fetchModels(ModelInstanceRuntime runtime, String path, Duration timeout) throws Exception {
        HttpRequest httpRequest = requestBuilder(runtime, path).timeout(timeout).GET().build();
        assertSafeOutboundTarget(httpRequest.uri());
        var response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofByteArray());
        byte[] bytes = response.body() == null ? new byte[0] : response.body();
        if (bytes.length > MODEL_LIST_MAX_BYTES)
            throw new BizException(502, "供应商返回的模型列表太大（超过 4MB），请检查服务地址。");
        String body = new String(bytes, StandardCharsets.UTF_8);
        ensureSuccess(response.statusCode(), body, runtime);
        return objectMapper.readTree(body);
    }

    private List<UpstreamModel> enrichWorkspace(ModelInstanceRuntime runtime, List<UpstreamModel> models) {
        // Same HTTPS origin only. Never send a Token Plan credential to the workspace API.
        var workspace = BailianWorkspace.nativeApi(runtime);
        var metadata = new LinkedHashMap<String,Map<String,Object>>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        try {
            for (int page = 1, read = 0; page <= 20 && System.nanoTime() < deadline; page++) {
                var root = fetchModels(workspace, "/models?page_size=100&page_no=" + page,
                        Duration.ofNanos(Math.max(1, deadline - System.nanoTime())));
                var rows = root.path("output").path("models");
                if (!rows.isArray() || rows.isEmpty()) break;
                for (var row : rows) {
                    if (row.path("model").isTextual())
                        metadata.put(row.path("model").asText(), UpstreamModelListParser.metadata(row));
                }
                read += rows.size();
                if (read >= root.path("output").path("total").asInt(read)) break;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // A credential may allow chat but not metadata. Do not fail account discovery.
            log.debug("Workspace model metadata unavailable");
        }
        return models.stream().map(model -> {
            var flags = new LinkedHashMap<>(metadata.getOrDefault(model.id(), Map.of()));
            flags.putAll(model.metadata());
            return new UpstreamModel(model.id(), model.ownedBy(), model.created(), model.inferredType(), Map.copyOf(flags));
        }).toList();
    }

    HttpRequest.Builder requestBuilder(ModelInstanceRuntime runtime, String path) {
        try {
            return validatedRequestBuilder(runtime, path);
        } catch (IllegalArgumentException invalidConfiguration) {
            // JDK header/URI validation can include the full saved API key in its message.
            // Do not retain the cause: it must not reach API responses, traces or logs.
            throw new BizException(400, "模型连接配置无效，请检查服务地址与鉴权字段。");
        }
    }

    private HttpRequest.Builder validatedRequestBuilder(ModelInstanceRuntime runtime, String path) {
        ConnectionConfigSupport.validateAuthentication(runtime.getConnectionConfig());
        String baseUrl = stringConnection(runtime, "baseUrl");
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new BizException(400, ModelProviderErrors.missingBaseUrl());
        }
        URI joinedUri = URI.create(ModelApiUrl.join(baseUrl, path));
        URI baseUri = URI.create(baseUrl.trim());
        if (joinedUri.getRawUserInfo() != null
                || joinedUri.getHost() == null
                || !joinedUri.getHost().equalsIgnoreCase(baseUri.getHost())
                || EgressIpPolicy.effectivePort(joinedUri) != EgressIpPolicy.effectivePort(baseUri)) {
            throw new IllegalArgumentException("Model request path must not alter configured baseUrl authority");
        }
        String apiKey = stringConnection(runtime, "apiKey");
        String authHeader = stringConnection(runtime, "authHeader");
        String authPrefix = stringConnection(runtime, "authPrefix");
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(joinedUri)
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json");
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header(authHeader == null || authHeader.isBlank() ? "Authorization" : authHeader,
                    authPrefix == null ? "Bearer " + apiKey : authPrefix + apiKey);
        }
        return builder;
    }

    void assertSafeOutboundTarget(URI targetUri) throws UnknownHostException {
        if (targetUri == null || targetUri.getHost() == null || targetUri.getHost().isBlank()) {
            throw new BizException(400, "模型连接配置无效，请检查服务地址与鉴权字段。");
        }
        int port = EgressIpPolicy.effectivePort(targetUri);
        if (ConnectionConfigSupport.isDeniedPlatformPort(port)) {
            throw new BizException(400, "模型服务地址被安全策略拒绝：禁止访问平台内部服务端口。");
        }
        String rawHost = targetUri.getHost().trim();
        if (EgressIpPolicy.isMetadataHost(rawHost) || EgressIpPolicy.isAlwaysDeniedHostLiteral(rawHost)) {
            throw new BizException(400, "模型服务地址被安全策略拒绝。");
        }
        String lookupHost = rawHost.startsWith("[") && rawHost.endsWith("]") && rawHost.length() > 2
                ? rawHost.substring(1, rawHost.length() - 1)
                : rawHost;
        InetAddress[] addresses = dnsLookup.resolve(lookupHost);
        if (addresses == null || addresses.length == 0) {
            throw new UnknownHostException(lookupHost);
        }
        for (InetAddress address : addresses) {
            if (EgressIpPolicy.isAlwaysDeniedAddress(address)) {
                throw new BizException(400, "模型服务地址被安全策略拒绝。");
            }
            if (ConnectionConfigSupport.isDeniedPlatformPort(port)) {
                throw new BizException(400, "模型服务地址被安全策略拒绝：禁止访问平台内部服务端口。");
            }
        }
    }

    private String baseUrl(ModelInstanceRuntime runtime) {
        return stringConnection(runtime, "baseUrl");
    }

    private String resolvePath(ModelInstanceRuntime runtime, String key, String defaultPath) {
        String path = stringConnection(runtime, key);
        if (path == null || path.isBlank()) {
            return defaultPath;
        }
        return path.trim();
    }

    private String stringConnection(ModelInstanceRuntime runtime, String key) {
        if (runtime.getConnectionConfig() == null) {
            return null;
        }
        Object value = runtime.getConnectionConfig().get(key);
        return value == null ? null : String.valueOf(value);
    }

    private String normalizeRole(String role) {
        if (role == null) return "user";
        return switch (role.toLowerCase()) {
            case "system", "assistant", "tool" -> role.toLowerCase();
            default -> "user";
        };
    }

    private JsonNode firstChoice(JsonNode root) {
        JsonNode choices = root.path("choices");
        return choices.isArray() && !choices.isEmpty() ? choices.get(0) : objectMapper.createObjectNode();
    }

    private void ensureSuccess(int status, String body, ModelInstanceRuntime runtime) {
        if (status < 200 || status >= 300) {
            log.warn("Model instance {} call failed: HTTP {}", runtime.getId(), status);
            throw new BizException(status, providerErrorMessage(status, body));
        }
    }

    private String providerErrorMessage(int status, String body) {
        return ModelProviderErrors.providerHttpError(status, body);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new BizException(400, "模型请求无法序列化，请检查模型配置。");
        }
    }

}
