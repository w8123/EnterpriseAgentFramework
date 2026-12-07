package com.enterprise.ai.runtime.api;

import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialRequest;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialService;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialView;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class RuntimeWorkflowCredentialPublicController {

    private final RuntimeWorkflowCredentialService credentialService;

    @GetMapping("/api/workflows/credentials")
    public List<RuntimeWorkflowCredentialView> list(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String projectCode) {
        return credentialService.list(projectId, projectCode);
    }

    @PostMapping("/api/workflows/credentials")
    public RuntimeWorkflowCredentialView create(@RequestBody RuntimeWorkflowCredentialRequest request) {
        return credentialService.create(request);
    }

    @PutMapping("/api/workflows/credentials/{id}")
    public RuntimeWorkflowCredentialView update(
            @PathVariable Long id,
            @RequestBody RuntimeWorkflowCredentialRequest request) {
        return credentialService.update(id, request);
    }

    @GetMapping("/internal/runtime/workflows/credentials/{id}")
    public ResponseEntity<RuntimeWorkflowCredentialView> getInternal(@PathVariable Long id) {
        return credentialService.findView(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/api/workflows/credentials/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        credentialService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
