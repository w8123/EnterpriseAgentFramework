package com.enterprise.ai.model.instance;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.runtime.OpenAiCompatibleRuntimeClient;
import com.enterprise.ai.model.service.ChatRequest;
import com.enterprise.ai.model.service.ChatResponse;
import com.enterprise.ai.model.service.EmbeddingResponse;
import com.enterprise.ai.model.service.RerankRequest;
import com.enterprise.ai.model.service.RerankResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class ModelInstanceTestService {

    private static final Duration LLM_TEST_TIMEOUT = Duration.ofSeconds(30);
    private static final int LLM_TEST_OUTPUT_TOKENS = 128;

    @org.springframework.beans.factory.annotation.Autowired
    private com.enterprise.ai.model.runtime.MediaAdapter media;
    private final ModelInstanceService modelInstanceService;
    private final OpenAiCompatibleRuntimeClient openAiCompatibleRuntimeClient;

    public ModelInstanceTestResponse testSaved(String id) {
        ModelInstanceEntity entity = modelInstanceService.getEntityForTest(id);
        ModelInstanceRuntime runtime = modelInstanceService.toRuntime(entity);
        if (ModelType.ASR.name().equals(runtime.getModelType())) {
            throw new BizException(400, "请到调试台上传录音测试语音识别");
        }
        return runTest(runtime, true);
    }

    public ModelInstanceTestResponse testDraft(ModelInstanceRequest request) {
        ModelInstanceRuntime runtime;
        try {
            runtime = modelInstanceService.buildRuntimeForDraft(request);
        } catch (IllegalArgumentException e) {
            return validationFailure(request, e.getMessage());
        } catch (BizException e) {
            if (e.getCode() == 404 || e.getCode() >= 500 || isArchivedError(e)) {
                throw e;
            }
            return validationFailure(request, e.getMessage());
        }
        return runTest(runtime, false);
    }

    public ModelInstanceTestResponse testConnectionModel(
            String id, ModelInstanceController.ConnectionModelTestRequest request) {
        if (request == null || request.modelType() == null || request.modelName() == null
                || request.modelName().isBlank() || request.modelName().length() > 256) {
            throw new IllegalArgumentException("请选择模型类型并填写模型名称");
        }
        ModelInstanceEntity entity = modelInstanceService.getEntityForTest(id);
        ModelInstanceRuntime runtime = modelInstanceService.toRuntime(entity);
        runtime.setId(null); // The probe must never overwrite the source instance's test status.
        if (!request.modelType().name().equals(runtime.getModelType())) {
            var connection = new java.util.LinkedHashMap<>(runtime.getConnectionConfig());
            connection.remove("mediaPath");
            runtime.setConnectionConfig(connection);
        }
        runtime.setModelType(request.modelType().name());
        runtime.setModelName(request.modelName().trim());
        runtime.setDefaultOptions(Map.of()); // Options are model-specific and are not reused across types.
        return runTest(runtime, false);
    }

    private ModelInstanceTestResponse runTest(ModelInstanceRuntime runtime, boolean persistResult) {
        long start = System.currentTimeMillis();
        try {
            Integer dimension = null;
            ModelType modelType = ModelType.valueOf(runtime.getModelType());
            switch (modelType) {
                case EMBEDDING -> {
                    EmbeddingResponse response = openAiCompatibleRuntimeClient.embed(runtime, List.of("hello"));
                    assertEmbeddingSuccess(response);
                    dimension = response.getDimension();
                }
                case RERANKER -> {
                    RerankResponse response = openAiCompatibleRuntimeClient.rerank(runtime, RerankRequest.builder()
                            .query("hello")
                            .documents(List.of("hello world", "goodbye"))
                            .topN(2)
                            .build());
                    assertRerankSuccess(response);
                }
                case ASR -> throw new BizException(400,"请到调试台上传一段清晰的录音进行语音识别测试");
                case TTS -> media.run(runtime,new com.enterprise.ai.model.runtime.MediaAdapter.Input(
                        "欢迎使用语音合成。",null,null,null,null,null,null));
                case OCR -> {
                    var result=media.run(runtime,new com.enterprise.ai.model.runtime.MediaAdapter.Input(
                            null,ModelProbeService.sample("3728"),"image/png",null,null,null,null));
                    if (!result.path("text").asText().contains("3728")) throw new BizException(422,"未识别出样图中的数字");
                }
                case LLM -> {
                    ChatResponse response = openAiCompatibleRuntimeClient.chat(runtime, ChatRequest.builder()
                            .messages(List.of(ChatRequest.ChatMessage.builder()
                                    .role("user")
                                    .content("Reply with exactly OK. Do not explain.")
                                    .build()))
                            .options(llmTestOptions(runtime))
                            .build(), LLM_TEST_TIMEOUT);
                    if (response.getContent() == null || response.getContent().isBlank()) {
                        throw new BizException(502, "empty model response");
                    }
                }
            }
            long latency = System.currentTimeMillis() - start;
            if (persistResult && runtime.getId() != null) {
                modelInstanceService.updateTestResult(runtime.getId(), true, latency, null);
            }
            return ModelInstanceTestResponse.builder()
                    .success(true)
                    .latencyMs(latency)
                    .message("ok")
                    .modelInstanceId(runtime.getId())
                    .provider(runtime.getProvider())
                    .modelName(runtime.getModelName())
                    .modelType(runtime.getModelType())
                    .lastTestStatus(persistResult ? ModelTestStatus.SUCCESS.name() : null)
                    .dimension(dimension)
                    .build();
        } catch (Exception e) {
            long latency = System.currentTimeMillis() - start;
            String message = ConnectionConfigSupport.sanitizeError(
                    e instanceof BizException be ? be.getMessage() : "模型连接测试失败，请检查模型配置后重试。");
            if (persistResult && runtime.getId() != null) {
                modelInstanceService.updateTestResult(runtime.getId(), false, latency, message);
            }
            return ModelInstanceTestResponse.builder()
                    .success(false)
                    .latencyMs(latency)
                    .message(message)
                    .modelInstanceId(runtime.getId())
                    .provider(runtime.getProvider())
                    .modelName(runtime.getModelName())
                    .modelType(runtime.getModelType())
                    .lastTestStatus(persistResult ? ModelTestStatus.FAILED.name() : null)
                    .build();
        }
    }

    private Map<String, Object> llmTestOptions(ModelInstanceRuntime runtime) {
        Map<String, Object> options = new LinkedHashMap<>();
        String tokenOption = runtime.getDefaultOptions() != null
                && runtime.getDefaultOptions().containsKey("max_completion_tokens")
                ? "max_completion_tokens" : "max_tokens";
        options.put(tokenOption, LLM_TEST_OUTPUT_TOKENS);
        if (usesOfficialDeepSeekThinkingToggle(runtime)) {
            // Official Chat Completions thinking mode contract; test-only, never persist these overrides.
            // https://api-docs.deepseek.com/guides/thinking_mode/
            options.put("thinking", Map.of("type", "disabled"));
        }
        return options;
    }

    private boolean usesOfficialDeepSeekThinkingToggle(ModelInstanceRuntime runtime) {
        if (!"deepseek".equalsIgnoreCase(runtime.getProvider())
                || runtime.getModelName() == null
                || !Set.of("deepseek-v4-flash", "deepseek-flash", "deepseek-v4-pro").contains(runtime.getModelName())
                || runtime.getConnectionConfig() == null) {
            return false;
        }
        Object baseUrl = runtime.getConnectionConfig().get("baseUrl");
        if (!(baseUrl instanceof String value)) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && "api.deepseek.com".equalsIgnoreCase(uri.getHost())
                    && (uri.getPort() == -1 || uri.getPort() == 443) && uri.getUserInfo() == null;
        } catch (IllegalArgumentException invalidUrl) {
            return false;
        }
    }

    private static void assertEmbeddingSuccess(EmbeddingResponse response) {
        if (response == null || response.getDimension() <= 0) {
            throw new BizException(502, "embedding dimension must be > 0");
        }
        if (response.getEmbeddings() == null || response.getEmbeddings().isEmpty()) {
            throw new BizException(502, "embedding vectors must not be empty");
        }
        boolean hasNonEmpty = response.getEmbeddings().stream()
                .anyMatch(vector -> vector != null && !vector.isEmpty());
        if (!hasNonEmpty) {
            throw new BizException(502, "embedding must contain at least one non-empty vector");
        }
    }

    private static void assertRerankSuccess(RerankResponse response) {
        if (response == null || response.getResults() == null || response.getResults().isEmpty()) {
            throw new BizException(502, "rerank results must not be empty");
        }
        boolean hasValidIndex = response.getResults().stream()
                .anyMatch(result -> result != null && result.getIndex() >= 0);
        if (!hasValidIndex) {
            throw new BizException(502, "rerank must contain at least one result with valid index");
        }
    }

    private ModelInstanceTestResponse validationFailure(ModelInstanceRequest request, String message) {
        return ModelInstanceTestResponse.builder()
                .success(false)
                .latencyMs(0L)
                .message(ConnectionConfigSupport.sanitizeError(message))
                .modelInstanceId(request != null && request.getId() != null ? request.getId().trim() : null)
                .provider(request != null ? request.getProvider() : null)
                .modelName(request != null ? request.getModelName() : null)
                .modelType(request != null && request.getModelType() != null ? request.getModelType().name() : null)
                .build();
    }

    private static boolean isArchivedError(BizException e) {
        String message = e.getMessage();
        return message != null && message.toLowerCase().contains("archived");
    }
}
