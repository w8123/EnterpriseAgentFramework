package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
class WorkflowApprovalGateway {
    private final InternalServiceAuthSigner signer;
    private final ObjectMapper mapper;
    private final PersonalMemoryIdentityResolver identityResolver;
    private final PlatformAuthorizationService permissions;
    private final PersonalBusinessIdentity accounts;
    private final String runtimeUrl;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    WorkflowApprovalGateway(InternalServiceAuthSigner signer, ObjectMapper mapper,
                            PersonalMemoryIdentityResolver identityResolver, PlatformAuthorizationService permissions,
                            PersonalBusinessIdentity accounts,
                            @Value("${services.runtime-service.url:http://localhost:18604}") String runtimeUrl) {
        this.signer = signer;
        this.mapper = mapper;
        this.identityResolver = identityResolver;
        this.permissions = permissions;
        this.accounts = accounts;
        this.runtimeUrl = runtimeUrl.replaceAll("/+$", "");
    }

    ResponseEntity<Map<String,Object>> query(PlatformAuthenticatedSession session, String scope, int limit,
                                             String cursor, String interactionId) {
        Map<String,Object> command = new LinkedHashMap<>();
        command.put("scope", scope);
        command.put("limit", Math.max(1, Math.min(limit, 200)));
        if (StringUtils.hasText(cursor)) command.put("cursor", cursor);
        if (StringUtils.hasText(interactionId)) command.put("interactionId", interactionId);
        return post("/internal/runtime/workflow-approvals/query", command, session);
    }

    private Map<String, Object> approver(PlatformAuthenticatedSession session) {
        PlatformPrincipal user = session.user();
        Map<String, Object> approver = new LinkedHashMap<>();
        approver.put("username", user.getUsername());
        approver.put("displayName", StringUtils.hasText(user.getDisplayName()) ? user.getDisplayName() : user.getUsername());
        // Never take the cross-product of one project's role with a different project's permission.
        Map<String,List<String>> byRole = new LinkedHashMap<>();
        for (var grant : permissions.resolveRoleGrants(user.getId())) {
            String code = grant.role().getRoleCode();
            if (!session.roles().contains(code)) continue;
            if ("GLOBAL".equals(grant.scopeType()) && "*".equals(grant.scopeValue())
                    || "PROJECT".equals(grant.scopeType()) && !"*".equals(grant.scopeValue())) {
                byRole.computeIfAbsent(code, ignored -> new ArrayList<>()).add(grant.scopeValue());
            }
        }
        approver.put("roleProjects", byRole);
        approver.put("personalUser", "platform-user:" + user.getId());
        Map<String,Map<String,String>> verified = new LinkedHashMap<>();
        for (var account : accounts.activeTargets(user.getId())) {
            verified.put(account.account().appId(), Map.of("tenant", account.tenant(), "user", account.account().externalUserId()));
        }
        approver.put("accounts", verified);
        approver.put("admin", isAdmin(session));
        return approver;
    }

    boolean isAdmin(PlatformAuthenticatedSession session) {
        return session.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN);
    }

    String runtimeUserId(PlatformPrincipal user) {
        return identityResolver.resolveAttestedPlatformPrincipal(user, null, "default").runtimeUserId();
    }

    ResponseEntity<Map<String, Object>> post(String path, Map<String, Object> command,
                                                     PlatformAuthenticatedSession session) {
        try {
            command.put("approver", approver(session));
            byte[] bytes = mapper.writeValueAsBytes(command);
            Map<String, String> headers = signer.sign("POST", path,
                    InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default",
                    runtimeUserId(session.user()), bytes);
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(runtimeUrl + path))
                    .timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json")
                    .header("Accept", "application/json");
            headers.forEach(builder::header);
            HttpResponse<byte[]> response = client.send(
                    builder.POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            byte[] result = response.body();
            if (result != null && result.length > 4 * 1024 * 1024) throw new IOException("approval response too large");
            Map<String, Object> body = result == null || result.length == 0 ? Map.of()
                    : mapper.readValue(result, new TypeReference<Map<String, Object>>() { });
            return ResponseEntity.status(response.statusCode()).body(body);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "审批服务暂时不可用");
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "审批服务暂时不可用");
        }
    }
}
