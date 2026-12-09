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

import java.util.Map;

/** Runtime internal endpoints backing the standalone Flow Evolution workspace (/evolution). */
@RestController
@RequiredArgsConstructor
public class RuntimeFlowEvolutionController {

    private final RuntimeFlowEvolutionService service;

    @GetMapping("/api/flow-evolution/overview")
    public ResponseEntity<EvolutionOverview> overview(@RequestParam(required = false) String projectCode,
                                                      @RequestParam(required = false) Integer days,
                                                      @RequestParam(required = false, defaultValue = "false") Boolean refresh) {
        return ResponseEntity.ok(service.overview(projectCode, days, Boolean.TRUE.equals(refresh)));
    }

    @PostMapping("/api/flow-evolution/crystallize")
    public ResponseEntity<CrystallizeResult> crystallize(@RequestBody CrystallizeRequest request) {
        return ResponseEntity.ok(service.crystallize(request));
    }

    @PutMapping("/api/flow-evolution/projects/{projectCode}/auto-enable")
    public ResponseEntity<Map<String, Object>> updateAutoEnable(@PathVariable String projectCode,
                                                                @RequestBody Map<String, Object> body) {
        boolean enabled = body != null && Boolean.TRUE.equals(body.get("autoEnableReadonlyFlows"));
        String actor = body != null && body.get("updatedBy") != null ? String.valueOf(body.get("updatedBy")) : null;
        return ResponseEntity.ok(service.updateAutoEnable(projectCode, enabled, actor));
    }

    @ExceptionHandler(AiCodingAttachmentException.class)
    public ResponseEntity<Map<String, Object>> attachmentFailed(AiCodingAttachmentException failure) {
        return ResponseEntity.status(failure.status()).body(failure.toErrorBody());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> invalid(IllegalArgumentException invalid) {
        return ResponseEntity.badRequest().body(Map.of(
                "code", "FLOW_EVOLUTION_INVALID",
                "message", invalid.getMessage() == null ? "流程进化请求无效" : invalid.getMessage()));
    }
}
