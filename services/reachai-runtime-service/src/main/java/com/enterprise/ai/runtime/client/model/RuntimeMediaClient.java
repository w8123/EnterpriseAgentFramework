package com.enterprise.ai.runtime.client.model;

import com.enterprise.ai.common.dto.ApiResult;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

@FeignClient(
        name = "reachai-runtime-media",
        url = "${services.model-service.url:http://localhost:18601}",
        configuration = ModelInternalAuthFeignConfig.class)
public interface RuntimeMediaClient {
    @PostMapping("/model/media")
    ApiResult<Map<String, Object>> media(@RequestBody Map<String, Object> request);
}
