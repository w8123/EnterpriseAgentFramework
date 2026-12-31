package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.compat.SdkAgentRegistrationAttempts;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.resources.GrantedProjectModelCatalog;
import com.enterprise.ai.control.resources.ProjectResourceGrants;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;

@RestController
@RequiredArgsConstructor
public class SdkAgentRegistrationStatusController {
    private final RuntimeManagementAccess access;
    private final SdkAgentRegistrationAttempts attempts;
    private final ProjectResourceGrants grants;
    private final GrantedProjectModelCatalog models;

    public record Item(String code, long revision, String diagnostic, String modelAlias, String currentModelStatus,
                       Instant attemptedAt) {}
    public record Result(long projectId, String projectCode, List<Item> items) {}

    @GetMapping("/api/agents/sdk-registration-attempts")
    public ResponseEntity<Result> pending(@RequestParam long projectId, @RequestParam String projectCode) {
        var session = access.requireProject(PlatformPermissions.AGENT_READ, projectId, projectCode);
        access.requireProject(session, PlatformPermissions.PLATFORM_READ, projectId, projectCode);
        var checked = new HashMap<String, String>();
        var items = attempts.pending(projectId, projectCode).stream().map(row -> {
            String state = row.diagnostic().startsWith("SDK_AGENT_MODEL_") && row.modelAlias() != null
                    ? checked.computeIfAbsent(row.modelAlias(), alias -> modelStatus(projectId, projectCode, alias)) : null;
            return new Item(row.code(), row.revision(), row.diagnostic(), row.modelAlias(), state,
                    row.attemptedAt().toInstant(ZoneOffset.UTC));
        }).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Result(projectId, projectCode, items));
    }

    private String modelStatus(long id, String code, String alias) {
        try {
            models.resolveGrantedProjectModel(code, grants.requireDefinitionModel(id, code, alias));
            return "AVAILABLE";
        } catch (ResponseStatusException denied) {
            if (denied.getStatusCode().value() == 403) return "NOT_GRANTED";
            throw denied;
        } catch (IllegalArgumentException unavailable) {
            return "UNAVAILABLE";
        } catch (FeignException unavailable) {
            return unavailable.status() == 404 || unavailable.status() == 410 ? "UNAVAILABLE" : "UNKNOWN";
        }
    }
}
