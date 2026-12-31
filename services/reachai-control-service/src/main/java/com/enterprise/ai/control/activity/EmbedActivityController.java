package com.enterprise.ai.control.activity;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.platform.PlatformEmbedTokenClaims;
import com.enterprise.ai.control.platform.PlatformEmbedTokenException;
import com.enterprise.ai.control.platform.PlatformEmbedTokenService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 快捷操作 shown inside the business system's embedded chat, scoped by project, tenant, and caller roles. */
@RestController
@RequestMapping("/api/embed/activity")
public class EmbedActivityController {

    private static final long USED_DEDUP_WINDOW_MS = 10 * 60_000L;
    private static final int MAX_DEDUP_ENTRIES = 10_000;

    private final PlatformEmbedTokenService tokenService;
    private final ActivityInsightService insightService;
    private record UsageKey(String project, String tenant, String userId, Long id) { }
    private final Map<UsageKey, Long> recentUsed = new ConcurrentHashMap<>();

    public EmbedActivityController(PlatformEmbedTokenService tokenService, ActivityInsightService insightService) {
        this.tokenService = tokenService;
        this.insightService = insightService;
    }

    @GetMapping("/shortcuts")
    public ResponseEntity<ApiResult<ActivityInsightService.Shortcuts>> shortcuts(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam(required = false) String route) {
        Caller caller;
        try {
            caller = caller(authorization);
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResult.fail(401, ex.getMessage()));
        }
        String effectiveRoute = StringUtils.hasText(route) ? route : caller.route();
        return ResponseEntity.ok(ApiResult.ok(
                insightService.shortcuts(caller.project(), caller.tenantId(), effectiveRoute, caller.roles())));
    }

    @PostMapping("/shortcuts/{id}/used")
    public ResponseEntity<ApiResult<Map<String, Object>>> used(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable Long id) {
        Caller caller;
        try {
            caller = caller(authorization);
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResult.fail(401, ex.getMessage()));
        }
        if (!allowCount(caller, id)) {
            return ResponseEntity.ok(ApiResult.ok(Map.of("counted", false)));
        }
        return ResponseEntity.ok(ApiResult.ok(Map.of("counted", insightService.markUsed(
                caller.project(), caller.tenantId(), caller.route(), caller.roles(), id))));
    }

    private synchronized boolean allowCount(Caller caller, Long id) {
        if (id == null) return false;
        long now = System.currentTimeMillis();
        if (recentUsed.size() >= MAX_DEDUP_ENTRIES) {
            recentUsed.entrySet().removeIf(entry -> now - entry.getValue() > USED_DEDUP_WINDOW_MS);
            if (recentUsed.size() >= MAX_DEDUP_ENTRIES) {
                recentUsed.clear();
            }
        }
        UsageKey key = new UsageKey(caller.project(), caller.tenantId(), caller.userId(), id);
        Long previous = recentUsed.get(key);
        if (previous != null && now - previous < USED_DEDUP_WINDOW_MS) return false;
        recentUsed.put(key, now);
        return true;
    }

    Caller caller(String authorization) {
        if (!StringUtils.hasText(authorization) || !authorization.startsWith("Bearer ")) {
            throw new PlatformEmbedTokenException("Authorization Bearer embed token is required");
        }
        PlatformEmbedTokenClaims claims = tokenService.verify(authorization.substring("Bearer ".length()).trim());
        String project = claims.getProjectCode();
        if (!StringUtils.hasText(project) || !StringUtils.hasText(claims.getTenantId())
                || !StringUtils.hasText(claims.getExternalUserId())) {
            throw new PlatformEmbedTokenException("embed token requires project, tenant and user");
        }
        return new Caller(
                project.trim().toLowerCase(java.util.Locale.ROOT),
                claims.getTenantId().trim(),
                claims.getExternalUserId().trim(),
                claims.getRoute(),
                claims.getRoles() == null ? List.of() : claims.getRoles());
    }

    record Caller(String project, String tenantId, String userId, String route, List<String> roles) { }
}
