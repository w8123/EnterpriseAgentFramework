package com.enterprise.ai.control.client.capability;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@FeignClient(name = "reachai-capability-semantics",
        url = "${services.capability-service.url:http://localhost:18605}",
        configuration = CapabilityProjectOnboardingFeignConfig.class)
public interface CapabilitySemanticClient {
    @GetMapping("/internal/capability/projects/{projectCode}/semantics")
    Map<String, Object> get(@PathVariable("projectCode") String code,
                            @RequestParam("qualifiedNames") List<String> qualifiedNames,
                            @RequestParam("module") String module, @RequestParam("keyword") String keyword,
                            @RequestParam("page") int page, @RequestParam("pageSize") int pageSize,
                            @RequestParam(value = "projection", required = false) String projection);

    @PostMapping("/internal/capability/projects/{projectCode}/semantics/upsert")
    Map<String, Object> upsert(@PathVariable("projectCode") String code, @RequestBody Map<String, Object> body);

    @PostMapping("/internal/capability/projects/{projectCode}/semantics/disputes/{disputeId}/resolve")
    Map<String, Object> resolve(@PathVariable("projectCode") String code, @PathVariable("disputeId") String disputeId,
                                @RequestBody Map<String, Object> body);

    @GetMapping("/internal/capability/projects/{projectCode}/semantics/runtime-snapshot")
    Snapshot snapshot(@PathVariable("projectCode") String code, @RequestParam("knownProjectId") Long knownProjectId,
                      @RequestParam("knownRevision") Integer knownRevision);

    record Snapshot(long projectId, String projectCode, int revision, boolean unchanged,
                    List<Map<String, Object>> domains, List<Map<String, Object>> glossary,
                    List<Map<String, Object>> objects, List<Map<String, Object>> disputes,
                    Map<String, Map<String, Object>> cards) {
        public Snapshot {
            objects = objects == null ? List.of() : objects;
        }
    }
}
