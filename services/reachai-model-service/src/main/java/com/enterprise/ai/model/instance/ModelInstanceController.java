package com.enterprise.ai.model.instance;

import com.enterprise.ai.common.dto.ApiResult;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/model/instances")
@RequiredArgsConstructor
public class ModelInstanceController {

    private final ModelInstanceService service;
    private final ModelInstanceTestService testService;
    private final ModelDiscoveryService discoveryService;

    @GetMapping
    public ApiResult<List<ModelInstanceResponse>> list(@RequestParam(required = false) String keyword,
                                                       @RequestParam(required = false) String provider,
                                                       @RequestParam(required = false) String modelType,
                                                       @RequestParam(required = false) String projectCode,
                                                       @RequestParam(required = false, defaultValue = "false") boolean includeArchived) {
        return ApiResult.ok(service.list(projectCode, modelType, provider, keyword, includeArchived));
    }

    @GetMapping("/{id}")
    public ApiResult<ModelInstanceResponse> get(@PathVariable("id") String id) {
        return ApiResult.ok(service.get(id));
    }

    @PostMapping
    public ApiResult<ModelInstanceResponse> create(@RequestBody ModelInstanceRequest request) {
        return ApiResult.ok(service.create(request));
    }

    @PostMapping("/from-template/{templateId}")
    public ApiResult<ModelInstanceResponse> createFromTemplate(@PathVariable("templateId") String templateId,
                                                               @RequestBody ModelInstanceRequest request) {
        return ApiResult.ok(service.createFromTemplate(templateId, request));
    }

    @PutMapping("/{id}")
    public ApiResult<ModelInstanceResponse> update(@PathVariable("id") String id,
                                                   @RequestBody ModelInstanceRequest request) {
        request.setId(id);
        return ApiResult.ok(service.update(id, request));
    }

    @PostMapping("/test-draft")
    public ApiResult<ModelInstanceTestResponse> testDraft(@RequestBody ModelInstanceRequest request) {
        return ApiResult.ok(testService.testDraft(request));
    }

    /** 用草稿或已保存实例的连接配置，实时列出供应商当前可用的模型。 */
    @PostMapping("/discover-models")
    public ApiResult<ModelDiscoveryResponse> discoverModels(@RequestBody ModelInstanceRequest request) {
        return ApiResult.ok(discoveryService.discover(request));
    }

    @PostMapping("/{id}/discover-capabilities")
    public ApiResult<ModelDiscoveryResponse> discoverCapabilities(@PathVariable("id") String id) {
        return ApiResult.ok(discoveryService.refresh(id));
    }

    @PostMapping("/{id}/test")
    public ApiResult<ModelInstanceTestResponse> test(@PathVariable("id") String id) {
        return ApiResult.ok(testService.testSaved(id));
    }

    /** Test another model against this instance's stored connection without returning its credential. */
    @PostMapping("/{id}/test-connection-model")
    public ApiResult<ModelInstanceTestResponse> testConnectionModel(@PathVariable("id") String id,
                                                                    @RequestBody ConnectionModelTestRequest request) {
        return ApiResult.ok(testService.testConnectionModel(id, request));
    }

    public record ConnectionModelTestRequest(ModelType modelType, String modelName) { }

    /** Copy a standalone connection into a new model in the same scope; secrets stay server-side. */
    @PostMapping("/{id}/connection-models")
    public ApiResult<ModelInstanceResponse> createConnectionModel(@PathVariable("id") String id,
                                                                  @RequestBody ConnectionModelCreateRequest request) {
        return ApiResult.ok(service.createConnectionModel(id, request));
    }

    public record ConnectionModelCreateRequest(String name, ModelType modelType, String modelName) { }

    @PostMapping("/{id}/archive")
    public ApiResult<ModelInstanceResponse> archive(@PathVariable("id") String id) {
        return ApiResult.ok(service.archive(id));
    }
}
