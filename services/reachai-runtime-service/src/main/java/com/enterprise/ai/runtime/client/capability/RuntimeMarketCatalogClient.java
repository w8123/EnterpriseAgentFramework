package com.enterprise.ai.runtime.client.capability;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** The directory owner, never a browser draft, attests the current operation and its origin. */
@FeignClient(name = "reachai-capability-service", contextId = "runtimeMarketCatalogClient",
        url = "${services.capability-service.url:http://localhost:18605}",
        configuration = RuntimeCapabilityInternalAuthFeignConfig.class)
public interface RuntimeMarketCatalogClient {
    record Operation(long operationId, long versionId, long entryId, String title,
                     String origin, String sourceRevision, JsonNode acceptedContract) {}

    @GetMapping("/internal/capability/api-market/operations/{operationId}/execution-context")
    Operation resolve(@PathVariable("operationId") long operationId);
}
