package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.CrystallizeRequest;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.CrystallizeResult;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.EvolutionOverview;
import com.enterprise.ai.runtime.workflow.aicoding.AiCodingAttachmentException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Runtime internal endpoints backing the standalone Flow Evolution workspace (/evolution). */
@RestController
@RequiredArgsConstructor
public class RuntimeFlowEvolutionController {

    private final RuntimeFlowEvolutionService service;

    @GetMapping("/api/flow-evolution/overview")
    public ResponseEntity<EvolutionOverview> overview(@RequestParam(value = "projectCode", required = false) List<String> projectCodes,
                                                      @RequestParam(required = false) Integer days,
                                                      @RequestParam(required = false, defaultValue = "false") Boolean refresh) {
        return ResponseEntity.ok(service.overviewForProjects(projectCodes, days, Boolean.TRUE.equals(refresh)));
    }

    @PostMapping("/api/flow-evolution/crystallize")
    public ResponseEntity<CrystallizeResult> crystallize(@RequestBody CrystallizeRequest request) {
        return ResponseEntity.ok(service.crystallize(request));
    }

    @PostMapping("/api/flow-evolution/projects/{projectCode}/sop-samples")
    public List<RuntimeFlowEvolutionService.SopSample> sopSamples(
            @PathVariable String projectCode, @RequestBody RuntimeFlowEvolutionService.SopSelection selection) {
        return service.sopSamples(projectCode, selection);
    }

    @PutMapping("/api/flow-evolution/projects/{projectCode}/auto-draft")
    public ResponseEntity<Map<String, Object>> updateAutoDraft(@PathVariable String projectCode,
                                                               @RequestBody Map<String, Object> body) {
        if (body == null || !(body.get("autoDraftReadonlyFlows") instanceof Boolean enabled)
                || !(body.get("updatedBy") instanceof String actor) || body.size() != 2) {
            throw new IllegalArgumentException("请明确选择是否自动生成只读草稿并提供操作人");
        }
        return ResponseEntity.ok(service.updateAutoDraft(projectCode, enabled, actor));
    }

    @ExceptionHandler(AiCodingAttachmentException.class)
    public ResponseEntity<Map<String, Object>> attachmentFailed(AiCodingAttachmentException failure) {
        return ResponseEntity.status(failure.status()).body(failure.toErrorBody());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> invalid(IllegalArgumentException invalid) {
        return ResponseEntity.badRequest().body(Map.of(
                "code", "FLOW_EVOLUTION_INVALID",
                "message", invalid.getMessage() == null ? "流程改进请求无效" : invalid.getMessage()));
    }
}
