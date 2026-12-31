package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway.Action;

@RestController
@RequiredArgsConstructor
public class SandboxAdminController {
    private final PlatformRequestAuthorization authorization;
    private final RuntimeSandboxAdminGateway gateway;

    /** Published choices only. Do not forward task history, operators, physical Worker details or checks. */
    @GetMapping("/api/sandbox/options")
    public ResponseEntity<ApiResult<Options>> options(HttpServletRequest request) {
        var session = authorization.requireAuthenticated(request);
        boolean admin = session.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN);
        boolean reviewer = session.hasGlobalPermission("skill:script:approve");
        try {
            var overview = gateway.execute(Action.OVERVIEW, session.user().getId().toString(), Map.of());
            Map<String, JsonNode> workers = new HashMap<>();
            overview.path("workers").forEach(w -> workers.put(w.path("id").asText(), w));
            List<EnvironmentChoice> choices = new ArrayList<>();
            for (var env : overview.path("environments")) {
                var worker = workers.get(env.path("worker").asText());
                List<String> installed = new ArrayList<>();
                var languages = strings(env.path("lang"));
                boolean ready = worker != null && "UP".equals(worker.path("status").asText());
                if (ready) {
                    JsonNode components = worker.path("components");
                    if ("opensandbox".equals(overview.path("backend").asText())) {
                        String image = env.path("image").asText("");
                        if (image.isBlank()) image = worker.path("image").asText();
                        components = null;
                        for (var probe : overview.path("imageInspections")) {
                            if (env.path("worker").asText().equals(probe.path("worker").asText())
                                    && image.equals(probe.path("image").asText())) {
                                components = probe.path("components");
                                break;
                            }
                        }
                        if (components == null) {
                            if (!image.isBlank()
                                    && image.equals(env.path("verifiedImage").asText(""))
                                    && env.path("verifiedComponents").isArray()
                                    && !env.path("verifiedComponents").isEmpty()) {
                                installed.addAll(strings(env.path("verifiedComponents")));
                                languages.retainAll(installed);
                            } else {
                                languages.clear();
                            }
                        }
                    }
                    if (components != null) for (var c : components) {
                        if (c.path("available").asBoolean()) installed.add(c.path("id").asText());
                        else languages.remove(c.path("id").asText());
                    }
                    if (worker.path("allowedRuntimes").isArray()) languages.retainAll(strings(worker.path("allowedRuntimes")));
                    ready = !languages.isEmpty() && installed.containsAll(strings(env.path("required")));
                }
                choices.add(new EnvironmentChoice(env.path("id").asText(), env.path("name").asText(),
                        env.path("version").asInt(), languages, installed, strings(env.path("skills")), ready,
                        ready && worker.path("dynamicCode").asBoolean()));
            }
            var options = new Options(choices, admin || reviewer, reviewer, admin);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(options));
        } catch (ResponseStatusException unavailable) {
            return ResponseEntity.status(unavailable.getStatusCode()).cacheControl(CacheControl.noStore())
                    .body(ApiResult.fail(unavailable.getStatusCode().value(), unavailable.getReason()));
        }
    }

    private static List<String> strings(JsonNode array) {
        List<String> result = new ArrayList<>();
        if (array.isArray()) array.forEach(value -> { if (value.isTextual()) result.add(value.asText()); });
        return result;
    }

    public record Options(List<EnvironmentChoice> environments, boolean canSelect, boolean canApprove, boolean canGenerate) {}
    public record EnvironmentChoice(String id, String name, int version, List<String> lang,
                                    List<String> components, List<String> skills, boolean ready, boolean dynamicCode) {}

    @GetMapping("/api/sandbox/overview")
    public ResponseEntity<ApiResult<JsonNode>> overview(HttpServletRequest request) {
        return execute(request, Action.OVERVIEW, Map.of());
    }

    @PostMapping("/api/sandbox/check")
    public ResponseEntity<ApiResult<JsonNode>> check(HttpServletRequest request) {
        return execute(request, Action.CHECK, Map.of());
    }

    @PostMapping("/api/sandbox/probe-image")
    public ResponseEntity<ApiResult<JsonNode>> probeImage(HttpServletRequest request, @RequestBody ImageProbe probe) {
        return execute(request, Action.PROBE_IMAGE, probe);
    }

    public record ImageProbe(String worker, String image) {}

    @PutMapping("/api/sandbox/policy")
    public ResponseEntity<ApiResult<JsonNode>> policy(HttpServletRequest request, @RequestBody PolicyChange change) {
        return execute(request, Action.POLICY, change);
    }

    @PostMapping("/api/sandbox/environments")
    public ResponseEntity<ApiResult<JsonNode>> environment(HttpServletRequest request, @RequestBody EnvironmentChange change) {
        return execute(request, Action.ENVIRONMENT, change);
    }

    @DeleteMapping("/api/sandbox/environments/{environmentId}")
    public ResponseEntity<ApiResult<JsonNode>> deleteEnvironment(
            HttpServletRequest request,
            @PathVariable("environmentId") String environmentId,
            @RequestParam("revision") Long revision) {
        return execute(request, Action.DELETE_ENVIRONMENT, new EnvironmentDelete(revision, environmentId));
    }

    public record PolicyChange(Long revision, JsonNode policy) {}
    public record EnvironmentChange(Long revision, JsonNode environment) {}
    public record EnvironmentDelete(Long revision, String id) {}

    private ResponseEntity<ApiResult<JsonNode>> execute(HttpServletRequest request, Action action, Object payload) {
        var session = authorization.requireGlobalPermission(request, PlatformPermissions.PLATFORM_ADMIN);
        try {
            String actorId = session.user().getId().toString();
            String actorName = session.user().getUsername();
            var result = gateway.execute(action, actorId, actorName, payload);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(result));
        } catch (ResponseStatusException failure) {
            var status = failure.getStatusCode();
            return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                    .body(ApiResult.fail(status.value(), failure.getReason()));
        }
    }
}
