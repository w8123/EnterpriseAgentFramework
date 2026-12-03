package com.enterprise.ai.model.internal;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.ModelInstanceService;
import com.enterprise.ai.model.instance.ModelProtocol;
import com.enterprise.ai.model.instance.ModelType;
import com.enterprise.ai.model.runtime.OpenAiCompatibleRuntimeClient;
import com.enterprise.ai.model.service.ChatRequest;
import com.enterprise.ai.model.service.ChatResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Control signs the authorized project, configured instance and request bytes together. */
@RestController
@RequiredArgsConstructor
public class ProjectModelGenerationController {
    private final ModelInstanceService instances;
    private final OpenAiCompatibleRuntimeClient provider;

    @PostMapping("/internal/model/project-generation")
    public ApiResult<ChatResponse> generate(@Valid @RequestBody Generation input) {
        var entity = instances.getActiveEntity(input.modelInstanceId());
        if (entity.getProjectCode() != null && !input.projectCode().equals(entity.getProjectCode())) {
            throw new BizException(403, "model is outside project scope");
        }
        var runtime = instances.toRuntime(entity);
        if (!ModelType.LLM.name().equals(runtime.getModelType())
                || !ModelProtocol.OPENAI_COMPATIBLE.name().equals(runtime.getProtocol())) {
            throw new BizException(400, "project generation requires an OpenAI-compatible LLM instance");
        }
        var messages = new ArrayList<ChatRequest.ChatMessage>();
        Map<String, Object> options = new LinkedHashMap<>();
        String limit = runtime.getDefaultOptions() != null && runtime.getDefaultOptions().containsKey("max_completion_tokens")
                ? "max_completion_tokens" : "max_tokens";
        Object configured = runtime.getDefaultOptions() == null ? null : runtime.getDefaultOptions().get(limit);
        int maxTokens = configured instanceof Number value ? Math.max(1, Math.min(2048, value.intValue())) : 2048;
        options.put(limit, maxTokens);
        if ("json".equals(input.format())) {
            messages.add(ChatRequest.ChatMessage.builder().role("system").content("Return one JSON object.").build());
            options.put("response_format", Map.of("type", "json_object"));
        }
        messages.add(ChatRequest.ChatMessage.builder().role("user").content(input.prompt()).build());
        return ApiResult.ok(provider.chat(runtime, ChatRequest.builder().modelInstanceId(input.modelInstanceId())
                .messages(messages).options(options).build()));
    }

    public record Generation(@NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9_-]{0,95}") String projectCode,
                             @NotBlank String modelInstanceId, @NotBlank @Size(max = 16000) String prompt,
                             @NotBlank @Pattern(regexp = "text|json") String format) { }
}
