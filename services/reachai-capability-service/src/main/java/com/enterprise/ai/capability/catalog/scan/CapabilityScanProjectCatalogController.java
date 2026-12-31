package com.enterprise.ai.capability.catalog.scan;

import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectBlockers;
import com.enterprise.ai.agent.registry.RegistryEnrollmentService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.ZoneId;
import java.util.List;

@RestController
@RequestMapping("/api/scan-projects")
public class CapabilityScanProjectCatalogController {

    private final CapabilityScanProjectCatalogService scanProjectCatalogService;
    private final CapabilitySdkSyncTriggerService sdkSyncTriggerService;

    public CapabilityScanProjectCatalogController(CapabilityScanProjectCatalogService scanProjectCatalogService,
                                                  CapabilitySdkSyncTriggerService sdkSyncTriggerService) {
        this.scanProjectCatalogService = scanProjectCatalogService;
        this.sdkSyncTriggerService = sdkSyncTriggerService;
    }

    @PostMapping
    public ResponseEntity<ScanProjectDTO> create(@RequestBody ScanProjectUpsertRequest request) {
        try {
            return ResponseEntity.ok(toDto(scanProjectCatalogService.create(request.toServiceRequest())));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        }
    }

    @GetMapping
    public ResponseEntity<List<ScanProjectDTO>> list(@RequestParam(required = false) String keyword,
                                                     @RequestParam(required = false) String projectKind,
                                                     @RequestParam(required = false) String status,
                                                     @RequestParam(required = false) String sdkRegistrationStatus) {
        var projects = scanProjectCatalogService.list(keyword, projectKind, status, sdkRegistrationStatus);
        var counts = scanProjectCatalogService.apiCounts(projects);
        return ResponseEntity.ok(projects.stream()
                .map(project -> toDto(project, null, false, counts.getOrDefault(project.getId(), 0L)))
                .toList());
    }

    @GetMapping("/{id}")
    public ResponseEntity<ScanProjectDTO> get(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(toDto(scanProjectCatalogService.get(id)));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.notFound().build();
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<ScanProjectDTO> update(@PathVariable Long id,
                                                 @RequestBody ScanProjectUpsertRequest request) {
        try {
            return ResponseEntity.ok(toDto(scanProjectCatalogService.update(id, request.toServiceRequest())));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        }
    }

    @PatchMapping("/{id}/registry-credential")
    public ResponseEntity<ScanProjectDTO> updateRegistryCredential(
            @PathVariable Long id,
            @RequestBody ScanProjectRegistryCredentialSaveRequest request) {
        try {
            return ResponseEntity.ok(toDto(scanProjectCatalogService.updateRegistryCredential(id, request.toServiceRequest())));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        }
    }

    @PostMapping("/{id}/sdk-access-check")
    public ResponseEntity<CapabilityScanProjectReadinessService.SdkAccessCheckResponse> sdkAccessCheck(
            @PathVariable Long id) {
        try {
            return ResponseEntity.ok(scanProjectCatalogService.sdkAccessCheck(id));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.notFound().build();
        }
    }

    @PostMapping("/{id}/rescan")
    public ResponseEntity<?> rescan(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(ScanResultDTO.from(scanProjectCatalogService.rescan(id)));
        } catch (CapabilityScanProjectCatalogService.ScanResultStaleException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiErrorResponse(ex.getMessage()));
        } catch (CapabilityScanProjectCatalogService.SdkRegistrationPendingException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiErrorResponse(ex.getMessage()));
        } catch (CapabilityScanProjectCatalogService.ScanExecutionFailedException ex) {
            return ResponseEntity.badRequest().body(new ApiErrorResponse(ex.getMessage()));
        } catch (CapabilityScanProjectCatalogService.ScanProjectBlockedException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.blockers());
        } catch (IllegalArgumentException ex) {
            if (isMissing(ex)) {
                return ResponseEntity.notFound().build();
            }
            return ResponseEntity.badRequest().body(new ApiErrorResponse(ex.getMessage()));
        } catch (RuntimeException ex) {
            return ResponseEntity.badRequest().body(new ApiErrorResponse(ex.getMessage()));
        }
    }

    @PostMapping("/{id}/sdk-sync/scan")
    public ResponseEntity<?> triggerSdkScan(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(sdkSyncTriggerService.triggerScan(id));
        } catch (IllegalArgumentException ex) {
            if (isMissing(ex)) {
                return ResponseEntity.notFound().build();
            }
            return ResponseEntity.badRequest().body(new ApiErrorResponse(ex.getMessage()));
        } catch (CapabilitySdkSyncTriggerService.SdkSyncRequestException ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(new SdkSyncErrorResponse(ex.code(), ex.getMessage(), ex.targetUrl()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiErrorResponse(ex.getMessage()));
        }
    }

    @GetMapping("/{id}/operation-blockers")
    public ResponseEntity<ScanProjectBlockers> operationBlockers(@PathVariable Long id,
            @RequestParam ScanProjectBlockers.Operation operation) {
        try {
            return ResponseEntity.ok(scanProjectCatalogService.operationBlockers(id, operation));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.notFound().build();
        }
    }

    private ScanProjectDTO toDto(ScanProjectEntity entity) {
        return toDto(
                entity,
                scanProjectCatalogService.hasActiveRegistryCredential(entity.getProjectCode()),
                true, scanProjectCatalogService.apiCounts(List.of(entity)).getOrDefault(entity.getId(), 0L));
    }

    private ScanProjectDTO toDto(ScanProjectEntity entity,
                                 Boolean registryCredentialConfigured,
                                 boolean includeProjectBackground, long apiCount) {
        String lastScanned = entity.getLastScannedAt() == null
                ? null
                : entity.getLastScannedAt().atZone(ZoneId.systemDefault()).toInstant().toString();
        return new ScanProjectDTO(
                entity.getId(),
                entity.getName(),
                entity.getProjectCode(),
                entity.getProjectKind(),
                entity.getSdkRegistrationStatus(),
                entity.getSdkLanguage(),
                entity.getEnvironment(),
                entity.getOwner(),
                entity.getVisibility(),
                entity.getBaseUrl(),
                entity.getBusinessPageUrl(),
                entity.getContextPath(),
                entity.getSpecFile(),
                org.springframework.util.StringUtils.hasText(entity.getOpenapiDocumentSha256()),
                entity.getStatus(),
                entity.getErrorMessage(),
                resolveProjectDescription(entity),
                includeProjectBackground ? entity.getProjectBackground() : null,
                apiCount,
                resolveRegistryStatusSummary(entity),
                lastScanned,
                registryCredentialConfigured
        );
    }

    private String resolveProjectDescription(ScanProjectEntity entity) {
        if (entity.getEnvironment() == null || entity.getEnvironment().isBlank()) {
            return null;
        }
        return entity.getEnvironment().trim() + " environment";
    }

    private String resolveRegistryStatusSummary(ScanProjectEntity entity) {
        if (RegistryEnrollmentService.isPending(entity)) {
            return RegistryEnrollmentService.PENDING;
        }
        if (entity.getProjectKind() == null || "SCAN".equalsIgnoreCase(entity.getProjectKind())) {
            return null;
        }
        return entity.getProjectKind();
    }

    private boolean isMissing(IllegalArgumentException ex) {
        String message = ex.getMessage();
        return message != null && (message.contains("does not exist") || message.contains("not exist"));
    }

    record ScanProjectUpsertRequest(
            String name,
            String projectCode,
            String projectKind,
            String environment,
            String owner,
            String visibility,
            String baseUrl,
            String contextPath,
            String specFile,
            String specContent,
            String businessPageUrl,
            String projectBackground
    ) {
        CapabilityScanProjectCatalogService.ScanProjectUpsertRequest toServiceRequest() {
            return new CapabilityScanProjectCatalogService.ScanProjectUpsertRequest(
                    name,
                    projectCode,
                    projectKind,
                    environment,
                    owner,
                    visibility,
                    baseUrl,
                    contextPath,
                    specFile,
                    specContent,
                    businessPageUrl,
                    projectBackground
            );
        }
    }

    record ScanProjectRegistryCredentialSaveRequest(String appKey, String appSecret) {
        CapabilityScanProjectCatalogService.ScanProjectRegistryCredentialSaveRequest toServiceRequest() {
            return new CapabilityScanProjectCatalogService.ScanProjectRegistryCredentialSaveRequest(appKey, appSecret);
        }
    }

    record ScanResultDTO(Long projectId, String projectName, int apiCount, boolean inventoryComplete, int removedCount) {
        static ScanResultDTO from(CapabilityScanProjectCatalogService.ScanResult result) {
            return new ScanResultDTO(result.projectId(), result.projectName(), result.apiCount(), result.inventoryComplete(), result.removedCount());
        }
    }

    record ApiErrorResponse(String message) {
    }

    record SdkSyncErrorResponse(String code, String message, String targetUrl) {
    }

    record ScanProjectDTO(
            Long id,
            String name,
            String projectCode,
            String projectKind,
            String sdkRegistrationStatus,
            String sdkLanguage,
            String environment,
            String owner,
            String visibility,
            String baseUrl,
            String businessPageUrl,
            String contextPath,
            String specFile,
            boolean openapiDocumentUploaded,
            String status,
            String errorMessage,
            String description,
            String projectBackground,
            long apiCount,
            String registryStatusSummary,
            String lastScannedAt,
            Boolean registryCredentialConfigured
    ) {
    }
}
