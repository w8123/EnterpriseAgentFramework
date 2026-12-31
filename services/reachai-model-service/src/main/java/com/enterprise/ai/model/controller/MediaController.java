package com.enterprise.ai.model.controller;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.model.service.*;
import com.fasterxml.jackson.databind.JsonNode;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class MediaController {
    private final MediaGateway gateway;
    private final com.enterprise.ai.model.instance.ModelProbeService probes;

    @PostMapping("/model/chat/probe")
    public ApiResult<Object> probe(
            @RequestBody com.enterprise.ai.model.instance.ModelProbeService.Probe request) {
        return ApiResult.ok(probes.run(request));
    }

    @PostMapping({"/internal/model/project-media", "/model/media"})
    public ApiResult<JsonNode> invoke(@RequestBody MediaGateway.Request request) {
        return ApiResult.ok(gateway.execute(request));
    }
}
