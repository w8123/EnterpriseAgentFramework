package com.enterprise.ai.model.controller;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.model.service.ModelMeter;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequiredArgsConstructor
public class ModelGovernanceController {

    private final ModelMeter meter;

    @GetMapping("/model/catalog/governance")
    public ApiResult<Map<String, Object>> report(@RequestParam(defaultValue = "7") int days) {
        return ApiResult.ok(Map.of("rows", meter.summary(days), "limits", meter.limits()));
    }

    @PutMapping("/model/catalog/governance")
    public ApiResult<ModelMeter.Limit> save(@RequestBody ModelMeter.Limit limit) {
        meter.save(limit);
        return ApiResult.ok(limit);
    }
}
