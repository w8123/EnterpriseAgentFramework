package com.enterprise.ai.model.service;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.*;
import com.enterprise.ai.model.runtime.MediaAdapter;
import com.fasterxml.jackson.databind.JsonNode;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class MediaGateway {
    private final ModelInstanceService instances;
    private final MediaAdapter adapter;

    public record Request(
            String modelInstanceId,
            String operation,
            MediaAdapter.Input input,
            String projectCode,
            String modelAlias,
            String requestId,
            List<String> fallbackModelInstanceIds,
            String callSource) {}

    public JsonNode execute(Request request) {
        var billing = ModelMeter.Call.current();
        boolean independent = billing.independent() && billing.project().equals(request.projectCode());
        if (!independent && (request.projectCode() == null
                || !request.projectCode().matches("[a-z0-9][a-z0-9_-]{0,95}")))
            throw new BizException(403, "缺少受信任的项目范围");
        if (!Set.of("OCR", "ASR", "TTS").contains(Objects.toString(request.operation(), "")))
            throw new BizException(400, "模型操作无效");
        ModelInstanceRuntime primary = resolve(request.modelInstanceId(), request);
        if (independent) return adapter.run(primary, request.input());
        Set<String> ids = new LinkedHashSet<>();
        var candidates = new ArrayList<ModelInstanceRuntime>();
        candidates.add(primary);
        ids.add(primary.getId());
        if (request.fallbackModelInstanceIds() != null)
            for (String id : request.fallbackModelInstanceIds()) {
                if (ids.size() >= ModelRoutingService.MAX_FALLBACK_CANDIDATES) break;
                if (ids.add(id)) candidates.add(resolve(id, request));
            }
        for (String id : ModelRoutingService.configuredFallbackIds(primary)) {
            if (ids.size() >= ModelRoutingService.MAX_FALLBACK_CANDIDATES) break;
            if (!ids.add(id)) continue;
            try {
                candidates.add(resolve(id, request));
            } catch (BizException unavailable) {
                /* disabled, missing or outside the signed scope */
            }
        }
        for (int i = 0; i < candidates.size(); i++) {
            try {
                return adapter.run(candidates.get(i), request.input());
            } catch (BizException error) {
                if (i + 1 >= candidates.size()
                        || !ModelRoutingService.isRetryableFailoverError(error)) throw error;
            }
        }
        throw new BizException(502, "模型调用失败");
    }

    private ModelInstanceRuntime resolve(String id, Request request) {
        var entity = instances.getActiveEntity(id);
        if (entity.getProjectCode() != null
                && !entity.getProjectCode().equals(request.projectCode()))
            throw new BizException(403, "模型不在项目授权范围");
        if (!request.operation().equals(entity.getModelType()))
            throw new BizException(400, "模型类型与操作不匹配");
        return instances.toRuntime(entity);
    }
}
