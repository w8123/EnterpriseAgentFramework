package com.enterprise.ai.control.platform;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway;
import com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService;
import com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues.PageActionResultStatus;
import com.enterprise.ai.control.runtime.EmbedPageObservation;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.runtime.A2uiNegotiation;
import com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.util.StopWatch;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Slf4j
@RestController
@RequestMapping("/api/embed")
@RequiredArgsConstructor
public class PlatformEmbedPublicController {

    static final String RUNTIME_FAILURE_MESSAGE = "助手未能完成请求，请先核对业务记录，再决定是否重试。";

    private final PlatformEmbedTokenService tokenService;
    private final PlatformEmbedSessionService sessionService;
    private final PlatformEmbedChatEventService chatEventService;
    private final CapabilityProxyClient capabilityProxyClient;
    private final RuntimeProxyClient runtimeProxyClient;
    private final RuntimeTrustedAgentExecutionGateway trustedExecutionGateway;
    private final PlatformEmbedStreamRelay embedStreamRelay;
    private final PlatformPageActionEventMapper pageActionEventMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private BusinessUserSyncService businessUserSyncService;
    private CapabilityProjectRequestVerificationGateway projectRequestVerifier;
    private PlatformEmbedBusinessSessionRevocation businessSessionRevocation;
    private PageCatalogApplicationService pageCatalog;
    private PageActionEffectReviewService pageActionEffectReviews;
    private PlatformEmbedTurnLeaseService turnLeaseService;
    private PlatformEmbedContextClearService contextClearService;

    @Autowired
    void setTurnLeaseService(PlatformEmbedTurnLeaseService turnLeaseService) {
        this.turnLeaseService = turnLeaseService;
    }

    @Autowired
    void setContextClearService(PlatformEmbedContextClearService contextClearService) {
        this.contextClearService = contextClearService;
    }

    @Autowired
    void setPageCatalog(PageCatalogApplicationService pageCatalog) {
        this.pageCatalog = pageCatalog;
    }

    @Autowired(required = false)
    void setPageActionEffectReviews(PageActionEffectReviewService service) { this.pageActionEffectReviews = service; }

    @Autowired
    void setProjectRequestVerifier(CapabilityProjectRequestVerificationGateway verifier) {
        this.projectRequestVerifier = verifier;
    }

    @Autowired
    void setBusinessSessionRevocation(PlatformEmbedBusinessSessionRevocation revocation) {
        this.businessSessionRevocation = revocation;
    }

    /** The identity directory must be available before a production exchange can issue a token. */
    @Autowired
    void setBusinessUserSyncService(BusinessUserSyncService businessUserSyncService) {
        this.businessUserSyncService = businessUserSyncService;
    }

    @PostMapping("/token/exchange")
    public ResponseEntity<ApiResult<EmbedTokenExchangeResponse>> exchangeToken(
            @RequestHeader(value = "X-ReachAI-App-Key", required = false) String reachAiAppKey,
            @RequestHeader(value = "X-EAF-App-Key", required = false) String eafAppKey,
            @RequestHeader(value = "X-ReachAI-Timestamp", required = false) String reachAiTimestamp,
            @RequestHeader(value = "X-EAF-Timestamp", required = false) String eafTimestamp,
            @RequestHeader(value = "X-ReachAI-Nonce", required = false) String reachAiNonce,
            @RequestHeader(value = "X-EAF-Nonce", required = false) String eafNonce,
            @RequestHeader(value = "X-ReachAI-Signature", required = false) String reachAiSignature,
            @RequestHeader(value = "X-EAF-Signature", required = false) String eafSignature,
            @RequestHeader(value = "X-ReachAI-Body-SHA256", required = false) String bodySha256,
            @RequestHeader(value = "X-ReachAI-Body-Signature", required = false) String bodySignature,
            @RequestBody byte[] body) {
        StopWatch timing = new StopWatch();
        timing.start("validate");
        try {
            String digest = InternalServiceHmac.bodySha256Hex(body);
            if (!InternalServiceHmac.digestEqualsConstantTime(digest, bodySha256)) {
                throw new PlatformEmbedTokenException("embed request body signature is required");
            }
            EmbedTokenExchangeRequest request = objectMapper.readValue(body, EmbedTokenExchangeRequest.class);
            requireText(request == null ? null : request.projectCode(), "projectCode");
            requireText(request.agentId(), "agentId");
            requireText(request.pageInstanceId(), "pageInstanceId");
            requireText(request.origin(), "origin");
            BusinessPrincipal principal = request.principal();
            if (principal == null || !StringUtils.hasText(principal.externalUserId())) {
                throw new PlatformEmbedTokenException("principal.externalUserId is required");
            }
            if (projectRequestVerifier == null) {
                throw new PlatformEmbedTokenException("project request verification is unavailable");
            }
            timing.stop();
            timing.start("signature");
            projectRequestVerifier.verify(new CapabilityProjectRequestVerificationGateway.ProjectRequest(
                    request.projectCode(), firstText(reachAiAppKey, eafAppKey), "POST",
                    "/api/embed/token/exchange", firstText(reachAiTimestamp, eafTimestamp),
                    firstText(reachAiNonce, eafNonce), digest, bodySignature));
            timing.stop();
            timing.start("policy");
            Map<String, Object> verified = verifyWithCapability(
                    firstText(reachAiAppKey, eafAppKey),
                    firstText(reachAiTimestamp, eafTimestamp),
                    firstText(reachAiNonce, eafNonce),
                    firstText(reachAiSignature, eafSignature),
                    request);
            timing.stop();
            timing.start("agent");
            String tenantId = attestedTenantId(principal);
            HostedAgentEntry.Permit permit = null;
            if (!projectAgentAvailable(request.projectCode(), request.agentId())) {
                if (hosted == null || request.businessSessionExpiresAt() == null || request.businessSessionId() == null) {
                    throw new PlatformEmbedTokenException("agent not found: " + request.agentId());
                }
                permit = hosted.permit(request.projectCode(), "EMBED", request.origin(), tenantId,
                        principal.externalUserId(), request.businessSessionId(), request.agentId());
            }
            timing.stop();
            timing.start("issue");
            if (permit == null) syncBusinessUser(tenantId, request.projectCode(), principal);
            PlatformEmbedTokenIssueResult token = tokenService.issue(PlatformEmbedTokenIssueCommand.builder()
                    .tenantId(tenantId)
                    .appId(permit == null ? request.projectCode() : permit.grant().appId())
                    .hostUserId(permit == null ? null : permit.user())
                    .hostChannel(permit == null ? null : "EMBED")
                    .projectCode(request.projectCode())
                    // Only the verified broker request can attest the SDK source. Never use browser session fields.
                    .sdkInstanceBinding(permit == null ? PlatformEmbedE2eEvidenceService.sdkInstanceBinding(
                            request.projectCode(), request.sdkLanguage(), request.sdkInstanceId()) : null)
                    .agentId(request.agentId())
                    .pageKey(request.pageKey())
                    .pageInstanceId(request.pageInstanceId())
                    .route(request.route())
                    .origin(request.origin())
                    .businessSessionId(request.businessSessionId())
                    .businessSessionExpiresAt(request.businessSessionExpiresAt())
                    .ttlSeconds(asInteger(verified.get("tokenTtlSeconds")))
                    .principal(new PlatformEmbedTokenIssueCommand.BusinessPrincipal(
                            principal.externalUserId(),
                            permit == null ? firstText(principal.globalUserId(), principal.externalUserId()) : principal.externalUserId(),
                            principal.userName(),
                            permit != null || principal.roles() == null ? List.of() : principal.roles(),
                            permit != null || principal.attributes() == null ? Map.of() : principal.attributes()))
                    .build());
            timing.stop();
            timing.start("session_hint");
            Map<String, String> sessionHint = new LinkedHashMap<>();
            sessionHint.put("appId", request.projectCode());
            sessionHint.put("agentId", request.agentId());
            sessionHint.put("pageKey", StringUtils.hasText(request.pageKey()) ? request.pageKey() : "");
            sessionHint.put("pageInstanceId", request.pageInstanceId());
            return ResponseEntity.ok(ApiResult.ok(new EmbedTokenExchangeResponse(
                    token.token(),
                    token.expiresIn(),
                    sessionHint,
                    request.businessSessionId() != null,
                    request.businessSessionExpiresAt() != null)));
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode().value() == 401 || ex.getStatusCode().value() == 403) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResult.fail(403, "embed access denied"));
            }
            if (ex.getStatusCode().is5xxServerError()) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body(ApiResult.fail(503, "embed token service is temporarily unavailable"));
            }
            throw ex;
        } catch (PlatformEmbedTokenException | IllegalArgumentException | java.io.IOException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResult.fail(403, ex.getMessage()));
        } finally {
            if (timing.isRunning()) timing.stop();
            if (timing.getTotalTimeMillis() >= 5_000) {
                var stages = new java.util.StringJoiner(",");
                for (StopWatch.TaskInfo stage : timing.getTaskInfo()) {
                    stages.add(stage.getTaskName() + "=" + stage.getTimeMillis());
                }
                log.warn("Embed token exchange slow: totalMs={} stagesMs={}", timing.getTotalTimeMillis(), stages);
            }
        }
    }

    /** Called by the authenticated host backend when its login session ends. */
    @PostMapping("/token/business-session/revoke")
    public ResponseEntity<ApiResult<Void>> revokeBusinessSession(
            @RequestHeader(value = "X-ReachAI-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-ReachAI-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-ReachAI-Nonce", required = false) String nonce,
            @RequestHeader(value = "X-ReachAI-Body-SHA256", required = false) String bodySha256,
            @RequestHeader(value = "X-ReachAI-Body-Signature", required = false) String bodySignature,
            @RequestBody byte[] body) {
        try {
            String digest = InternalServiceHmac.bodySha256Hex(body);
            if (!InternalServiceHmac.digestEqualsConstantTime(digest, bodySha256)) {
                throw new PlatformEmbedTokenException("embed request body signature is required");
            }
            BusinessSessionRevokeRequest request = objectMapper.readValue(body, BusinessSessionRevokeRequest.class);
            requireText(request == null ? null : request.projectCode(), "projectCode");
            if (projectRequestVerifier == null || businessSessionRevocation == null) {
                throw new PlatformEmbedTokenException("embed business session revocation is unavailable");
            }
            projectRequestVerifier.verify(new CapabilityProjectRequestVerificationGateway.ProjectRequest(
                    request.projectCode(), appKey, "POST", "/api/embed/token/business-session/revoke",
                    timestamp, nonce, digest, bodySignature));
            businessSessionRevocation.revoke(request.projectCode(), request.businessSessionId());
            return ResponseEntity.ok(ApiResult.ok(null));
        } catch (PlatformEmbedTokenException | IllegalArgumentException | java.io.IOException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResult.fail(403, ex.getMessage()));
        }
    }

    private String attestedTenantId(BusinessPrincipal principal) {
        Object tenant = principal.attributes() == null ? null : principal.attributes().get("tenantId");
        if (tenant == null) {
            return "default";
        }
        if (!"default".equals(tenant)) {
            throw new IllegalArgumentException("business identity must be unique within the project");
        }
        return "default";
    }

    private void syncBusinessUser(String tenantId, String projectCode, BusinessPrincipal principal) {
        try {
            businessUserSyncService.sync(new BusinessUserSyncService.AttestedBusinessUser(
                    tenantId, projectCode, principal.externalUserId(),
                    principal.userName(), principal.roles()));
        } catch (RuntimeException syncFailure) {
            if (syncFailure instanceof BusinessUserSyncService.BusinessUserDisabledException) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "personnel identity is disabled");
            }
            log.warn("business identity sync failed for project {} ({})", projectCode, syncFailure.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "business identity unavailable");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChatModelChoice(String id, String name) {}

    /** Never proxy a raw internal model catalog to a business page. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChatOptions(boolean personalMemoryEnabled, String modelSelectionMode,
                              String defaultModelInstanceId, List<ChatModelChoice> models) {}

    @GetMapping("/chat/options")
    public ResponseEntity<ApiResult<ChatOptions>> chatOptions(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        try {
            var claims = verifyChatBearer(authorization);
            ResponseEntity<Map<String,Object>> result;
            if (claims.getHostUserId() != null) {
                var grant = hosted.requireClaims(claims);
                if (grant.systems().isEmpty()) {
                    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                            .body(ApiResult.ok(new ChatOptions(false, "FIXED", null, List.of())));
                }
                result = trustedExecutionGateway.chatOptions(Map.of("agentId", grant.agentId(),
                        "agentConfigVersionId", grant.versionId(), "entryType", "HOSTED_APP"),
                        "HOSTED_APP", "default", "platform-user:" + claims.getHostUserId(), null);
            } else {
                String user = claims.getExternalUserId();
                String tenant = claims.getTenantId();
                if (!StringUtils.hasText(user) || !StringUtils.hasText(claims.getProjectCode())
                        || !StringUtils.hasText(claims.getAgentId())) throw new PlatformEmbedTokenException("助手身份无效");
                var owner = com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal
                        .business(tenant, user, claims.getProjectCode());
                result = trustedExecutionGateway.chatOptions(Map.of("agentId", claims.getAgentId(),
                        "projectCode", claims.getProjectCode(), "entryType", "EMBED",
                        "roles", claims.getRoles() == null ? List.of() : claims.getRoles()),
                        "EMBED_SESSION", tenant, user.trim(), owner);
            }
            if (!result.getStatusCode().is2xxSuccessful() || result.getBody() == null) {
                int status = result.getStatusCode().isError() ? result.getStatusCode().value() : 503;
                return ResponseEntity.status(status).body(ApiResult.fail(status, "无法获取助手选项"));
            }
            var options = objectMapper.convertValue(result.getBody(), ChatOptions.class);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(options));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(401).body(ApiResult.fail(401, "助手身份已失效"));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.status(503).body(ApiResult.fail(503, "无法获取助手选项"));
        }
    }

    @PostMapping("/chat/sessions")
    public ResponseEntity<ApiResult<EmbedChatSessionResponse>> createSession(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody EmbedChatSessionCreateRequest request) {
        try {
            PlatformEmbedTokenClaims claims = verifyChatBearer(authorization);
            PlatformEmbedSessionEntity session = sessionService.create(
                    claims,
                    request == null ? null : request.pageKey(),
                    request == null ? null : request.pageInstanceId(),
                    request == null ? null : request.route(),
                    request == null || claims.getHostUserId() != null ? List.of() : request.bridgeActions(),
                    request == null ? null : request.sdkVersion());
            if (claims.getHostUserId() == null) {
                requireTurnLeaseService().startTracking(session, claims.getSdkInstanceBinding());
            }
            Map<String, Object> principal = Map.of(
                    "tenantId", claims.getTenantId(),
                    "appId", claims.getAppId(),
                    "externalUserId", claims.getExternalUserId(),
                    "globalUserId", claims.getGlobalUserId());
            return ResponseEntity.ok(ApiResult.ok(new EmbedChatSessionResponse(
                    session.getSessionId(),
                    session.getAgentId(),
                    principal)));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.fail(401, ex.getMessage()));
        }
    }

    @PostMapping("/chat/sessions/{sessionId}/messages")
    public ResponseEntity<ApiResult<EmbedChatMessageResponse>> sendMessage(
            @PathVariable String sessionId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody EmbedChatMessageRequest request) {
        try {
            return ResponseEntity.ok(ApiResult.ok(executeEmbedMessage(sessionId, authorization, request)));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.fail(401, ex.getMessage()));
        } catch (EmbedRuntimeFailure ex) {
            return runtimeFailure(sessionId, ex.code);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(ApiResult.fail(400, ex.getMessage()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResult.fail(403, ex.getMessage()));
        }
    }

    /** Clears Runtime context only; the authenticated Embed session and audit events remain. */
    @PostMapping("/chat/sessions/{sessionId}/context/clear")
    public ResponseEntity<Void> clearSessionContext(
            @PathVariable String sessionId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        try {
            PlatformEmbedTokenClaims claims = verifyChatBearer(authorization);
            PlatformEmbedSessionEntity session = sessionService.requireActiveSession(sessionId, claims);
            if (claims.getHostUserId() != null) return ResponseEntity.noContent().build();
            String user = session.getExternalUserId();
            if (!StringUtils.hasText(user) || trustedExecutionGateway == null) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            }
            var owner = com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal.business(
                    session.getTenantId(), user, session.getProjectCode());
            if (contextClearService == null) throw new IllegalStateException("context clear protection is unavailable");
            long marker = contextClearService.begin(sessionId, claims);
            ResponseEntity<Void> response = trustedExecutionGateway.clearTrusted(session.getSessionId(), "EMBED_SESSION",
                    session.getTenantId(), user.trim(), owner);
            if (response.getStatusCode().is2xxSuccessful()) {
                chatEventService.completeClear(session, marker);
                requireTurnLeaseService().startTracking(session);
            }
            return response;
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        } catch (PlatformEmbedContextClearService.PageActionBusyException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    @GetMapping("/chat/sessions/{sessionId}/history")
    public ResponseEntity<ApiResult<PlatformEmbedChatEventService.HistoryPage>> history(
            @PathVariable String sessionId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(required = false) Long beforeId,
            @RequestParam(required = false) Long expectedEpoch,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String a2uiVersion) {
        try {
            PlatformEmbedTokenClaims claims = verifyChatBearer(authorization);
            PlatformEmbedSessionEntity session = sessionService.requireActiveSession(sessionId, claims);
            if (claims.getHostUserId() != null) return ResponseEntity.ok(ApiResult.ok(
                    new PlatformEmbedChatEventService.HistoryPage(List.of(), null, "1")));
            var page = chatEventService.history(session, beforeId, limit, expectedEpoch);
            if (beforeId == null && A2uiNegotiation.VERSION.equals(a2uiVersion)) {
                page = withPendingInput(page, session, claims);
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(page));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
    }

    private PlatformEmbedChatEventService.HistoryPage withPendingInput(
            PlatformEmbedChatEventService.HistoryPage page, PlatformEmbedSessionEntity session,
            PlatformEmbedTokenClaims claims) {
        long epoch = Long.parseLong(page.epoch());
        var leases = requireTurnLeaseService();
        var pending = leases.pendingAgentInput(session, epoch);
        if (pending == null) return page;
        var result = PlatformEmbedAgentInputLookup.lookup(trustedExecutionGateway, session, claims, pending);
        if (result.expired()) {
            leases.completeExpiredInput(session, epoch, pending);
            return page;
        }
        // The signed lookup is outside the local transaction. Recheck page ownership, epoch and attempt.
        if (!pending.equals(leases.pendingAgentInput(session, epoch))) return page;
        Map<String, Object> request = mapValue(result.payload().get("uiRequest"));
        if (!pending.interactionId().equals(request.get("interactionId"))
                || !"AGENT_INPUT".equals(request.get("type")) || !"a2ui".equals(request.get("component"))
                || !Boolean.TRUE.equals(mapValue(request.get("behavior")).get("blocking"))) return page;
        Object messages = mapValue(mapValue(request.get("extension")).get("a2ui")).get("messages");
        if (!(messages instanceof List<?> list) || list.isEmpty()) return page;
        Map<String, Object> visible = new LinkedHashMap<>();
        for (String key : List.of("schemaVersion", "interactionId", "type", "component", "title", "message", "expiresAt")) {
            if (request.get(key) instanceof String value) visible.put(key, value);
        }
        if (request.get("ttlSeconds") instanceof Number ttl) visible.put("ttlSeconds", ttl);
        visible.put("behavior", Map.of("blocking", true));
        var extension = new LinkedHashMap<String,Object>();
        extension.put("a2ui", Map.of("messages", list));
        // Restore the public hints of this exact pending form. Never copy the private binding,
        // continuation or any other extension into history.
        var hints = mapValue(mapValue(request.get("extension")).get("typedInput"));
        if ("1.0".equals(hints.get("version")) && hints.get("fields") instanceof List<?> fields
                && !fields.isEmpty() && fields.size() <= 6)
            extension.put("typedInput", Map.of("version","1.0","fields",fields));
        visible.put("extension", extension);
        return new PlatformEmbedChatEventService.HistoryPage(page.messages(), page.nextBeforeId(), page.epoch(), visible);
    }

    @PostMapping(value = "/chat/sessions/{sessionId}/messages/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> streamMessage(
            @PathVariable String sessionId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody EmbedChatMessageRequest request) {
        try {
            long controlStarted = System.nanoTime();
            PlatformEmbedTokenClaims claims = verifyChatBearer(authorization);
            long sessionLookupStart = System.nanoTime();
            PlatformEmbedSessionEntity session = sessionService.requireActiveSession(sessionId, claims);
            long sessionLookupMs = Math.max(0L, (System.nanoTime() - sessionLookupStart) / 1_000_000L);
            String message = request == null ? null : request.message();
            requireText(message, "message");
            String model = request.selectedModel();
            if (claims.getHostUserId() != null) {
                requireHostedText(request);
                return streamResponse(output -> {
                    try {
                        var response = hostedResponse(session, claims, message, model);
                        com.enterprise.ai.control.runtime.SseStreamRelay.writeFrame(output, "message.completed",
                                objectMapper.writeValueAsString(response));
                    } catch (EmbedRuntimeFailure ex) {
                        com.enterprise.ai.control.runtime.SseStreamRelay.writeFrame(output, "error", objectMapper.writeValueAsString(
                                Map.of("code", ex.code, "message", safeRuntimeFailureMessage(ex.code))));
                    } catch (RuntimeException denied) {
                        com.enterprise.ai.control.runtime.SseStreamRelay.writeFrame(output, "error",
                                objectMapper.writeValueAsString(Map.of("code", "HOSTED_APP_DENIED",
                                        "message", "查询未完成，请核对宿主登录与助手授权")));
                    }
                });
            }
            validateOfficeSelection(request);
            long userAuditStart = System.nanoTime();
            PlatformEmbedTurnLeaseService.TurnAdmission admission = requireTurnLeaseService().admitMessage(session, message);
            long userMessageAuditMs = Math.max(0L, (System.nanoTime() - userAuditStart) / 1_000_000L);
            Map<String, Object> runtimeBody = runtimeContext(session, claims);
            attachTurnOptions(request, runtimeBody, admission, model);
            attachPageObservation(request, session, runtimeBody);
            runtimeBody.put("message", message);
            runtimeBody.put("intentHint", "EMBED_CHAT");
            runtimeBody.put("entryType", "EMBED");
            Map<String, Object> controlTiming = new LinkedHashMap<>();
            controlTiming.put("control.sessionLookupMs", sessionLookupMs);
            controlTiming.put("control.userMessageAuditMs", userMessageAuditMs);
            controlTiming.put("control.preRuntimeMs", Math.max(0L, (System.nanoTime() - controlStarted) / 1_000_000L));
            runtimeBody.put("controlTiming", controlTiming);
            StreamingResponseBody stream = outputStream ->
                    embedStreamRelay.streamMessage(session, runtimeBody, outputStream, admission, turnLeaseService);
            return streamResponse(stream);
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
    }

    @PostMapping(value = "/chat/sessions/{sessionId}/interactions/{interactionId}/submit/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> streamSubmitInteraction(
            @PathVariable String sessionId,
            @PathVariable String interactionId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody EmbedInteractionSubmitRequest request) {
        try {
            PlatformEmbedTokenClaims claims = verifyBearer(authorization);
            PlatformEmbedSessionEntity session = sessionService.requireActiveSession(sessionId, claims);
            Map<String, Object> runtimeBody = interactionBody(session, claims, interactionId, request);
            PlatformEmbedTurnLeaseService.TurnAdmission admission = requireTurnLeaseService().resumeInteraction(session, interactionId);
            if (admission.receiptOnly()) {
                var response = agentReceipt(session, runtimeBody, admission);
                return streamResponse(output -> {
                    if (response.uiRequest() != null) com.enterprise.ai.control.runtime.SseStreamRelay.writeFrame(
                            output, "ui.requested", objectMapper.writeValueAsString(response.uiRequest()));
                    com.enterprise.ai.control.runtime.SseStreamRelay.writeFrame(output, "message.completed", objectMapper.writeValueAsString(response));
                });
            }
            StreamingResponseBody stream = outputStream ->
                    embedStreamRelay.streamMessage(session, runtimeBody, outputStream, admission, turnLeaseService);
            return streamResponse(stream);
        } catch (AgentInputRejected ex) {
            return streamResponse(output -> com.enterprise.ai.control.runtime.SseStreamRelay.writeFrame(
                    output, "error", objectMapper.writeValueAsString(Map.of("code", ex.code, "message", safeRuntimeFailureMessage(ex.code)))));
        } catch (EmbedInteractionConflict ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        } catch (EmbedRuntimeFailure ex) {
            return ResponseEntity.status(runtimeFailureStatus(ex.code)).build();
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
    }

    @PostMapping("/chat/sessions/{sessionId}/interactions/{interactionId}/submit")
    public ResponseEntity<ApiResult<EmbedChatMessageResponse>> submitInteraction(
            @PathVariable String sessionId,
            @PathVariable String interactionId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody EmbedInteractionSubmitRequest request) {
        try {
            PlatformEmbedTokenClaims claims = verifyBearer(authorization);
            PlatformEmbedSessionEntity session = sessionService.requireActiveSession(sessionId, claims);
            Map<String, Object> runtimeBody = interactionBody(session, claims, interactionId, request);
            PlatformEmbedTurnLeaseService.TurnAdmission admission = requireTurnLeaseService().resumeInteraction(session, interactionId);
            return ResponseEntity.ok(ApiResult.ok(admission.receiptOnly()
                    ? agentReceipt(session, runtimeBody, admission) : executeWithLease(session, runtimeBody, admission)));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.fail(401, ex.getMessage()));
        } catch (EmbedInteractionConflict ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResult.fail(409, "确认请求无效或已结束，请刷新对话查看结果"));
        } catch (AgentInputRejected ex) {
            int status = "AGENT_INPUT_EXPIRED".equals(ex.code) ? 410 : terminalReadFailure(ex.code) ? 422 : 400;
            ApiResult<EmbedChatMessageResponse> response = ApiResult.fail(status, safeRuntimeFailureMessage(ex.code));
            response.setData(new EmbedChatMessageResponse(sessionId, null, null, List.of(), Map.of("code", ex.code), null));
            return ResponseEntity.status(status).body(response);
        } catch (EmbedRuntimeFailure ex) {
            return runtimeFailure(sessionId, ex.code);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(ApiResult.fail(400, ex.getMessage()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResult.fail(403, ex.getMessage()));
        }
    }

    private static boolean terminalReadFailure(String code) {
        return "AGENT_INPUT_QUERY_FAILED".equals(code) || "AGENT_INPUT_RESUME_FAILED".equals(code);
    }

    private EmbedChatMessageResponse agentReceipt(PlatformEmbedSessionEntity session, Map<String, Object> body,
                                                  PlatformEmbedTurnLeaseService.TurnAdmission admission) {
        if (trustedExecutionGateway == null || body.get("a2uiVersion") != A2uiNegotiation.V1) throw new EmbedInteractionConflict();
        String user = session.getExternalUserId();
        var found = trustedExecutionGateway.activeEmbedInput(body, session.getTenantId(), user,
                com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal.business(
                        session.getTenantId(), user, session.getProjectCode()));
        var result = found == null ? Map.<String,Object>of() : mapValue(found.payload().get("receipt"));
        if (result.isEmpty() || !requireTurnLeaseService().verifyReceipt(session, text(body.get("interactionId")), admission))
            throw new EmbedInteractionConflict();
        var meta = mapValue(result.get("metadata"));
        if (!Boolean.TRUE.equals(result.get("success"))) {
            String code = text(meta.get("code"));
            if (terminalReadFailure(code)) throw new AgentInputRejected(code);
            throw new EmbedRuntimeFailure(code);
        }
        return new EmbedChatMessageResponse(session.getSessionId(), text(result.get("answer")), text(result.get("intentType")),
                stringList(result.get("toolCalls")), meta, result.get("uiRequest"));
    }

    private Map<String, Object> interactionBody(PlatformEmbedSessionEntity session, PlatformEmbedTokenClaims claims,
                                                 String interactionId, EmbedInteractionSubmitRequest request) {
        Map<String, Object> body = runtimeContext(session, claims);
        String id = requiredRequestText(interactionId, "interactionId");
        // A missing decision must leave the interaction waiting, before either endpoint claims the turn.
        String action = requiredRequestText(request == null ? null : request.action(), "action");
        Object version = request.a2uiVersion();
        if (A2uiNegotiation.isInputId(id) && (!A2uiNegotiation.VERSION.equals(version)
                || !("submit".equals(action) || "cancel".equals(action)))) {
            throw new IllegalArgumentException("invalid A2UI submission");
        }
        if (trustedExecutionGateway != null) A2uiNegotiation.declare(body, version);
        body.put("interactionId", id);
        body.put("uiSubmit", Map.of("action", action,
                "values", request.values() == null ? Map.of() : request.values()));
        if (StringUtils.hasText(request.idempotencyKey())) {
            body.put("idempotencyKey", request.idempotencyKey().trim());
        }
        body.put("intentHint", "EMBED_INTERACTION_RESUME");
        body.put("entryType", "EMBED");
        return body;
    }

    /** Waiting card of a Workflow 人工确认 with named approvers: who decides, and whether they have. */
    @GetMapping("/chat/sessions/{sessionId}/interactions/{interactionId}/approval-status")
    public ResponseEntity<ApiResult<Map<String, Object>>> approvalStatus(
            @PathVariable String sessionId,
            @PathVariable String interactionId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        try {
            PlatformEmbedTokenClaims claims = verifyBearer(authorization);
            PlatformEmbedSessionEntity session = sessionService.requireActiveSession(sessionId, claims);
            ResponseEntity<Map<String, Object>> status = runtimeProxyClient.workflowApprovalRunnerStatus(
                    requiredRequestText(interactionId, "interactionId"), session.getSessionId(), null,
                    session.getAppId());
            return ResponseEntity.ok(ApiResult.ok(status.getBody()));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResult.fail(401, ex.getMessage()));
        } catch (feign.FeignException.NotFound ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResult.fail(404, "审批不存在"));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(ApiResult.fail(400, ex.getMessage()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResult.fail(403, ex.getMessage()));
        }
    }

    @GetMapping("/chat/sessions/{sessionId}/page-actions/pending")
    public ResponseEntity<ApiResult<List<PageActionDispatchRequest>>> listPendingPageActions(
            @PathVariable String sessionId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(defaultValue = "10") int limit) {
        try {
            PlatformEmbedTokenClaims claims = verifyBearer(authorization);
            PlatformEmbedSessionEntity session = sessionService.requireActiveSession(sessionId, claims);
            if (!StringUtils.hasText(session.getPageInstanceId())) return ResponseEntity.ok(ApiResult.ok(List.of()));
            List<PageActionDispatchRequest> requests = pageActionEventMapper.selectList(
                            new LambdaQueryWrapper<PlatformPageActionEventEntity>()
                                    .eq(PlatformPageActionEventEntity::getSessionId, sessionId)
                                    .eq(PlatformPageActionEventEntity::getStatus, "REQUESTED")
                                    .eq(PlatformPageActionEventEntity::getTenantId, session.getTenantId())
                                    .eq(PlatformPageActionEventEntity::getAppId, session.getAppId())
                                    .eq(PlatformPageActionEventEntity::getAgentId, session.getAgentId())
                                    .eq(PlatformPageActionEventEntity::getTargetPageInstanceId, session.getPageInstanceId())
                                    .and(target -> target.eq(PlatformPageActionEventEntity::getTargetPageKey, session.getPageKey())
                                            .or(nav -> nav.eq(PlatformPageActionEventEntity::getCommandType, "NAVIGATE")
                                                    .eq(PlatformPageActionEventEntity::getActionKey,
                                                    PlatformPageBridgeCommandService.NAVIGATE_ACTION)))
                                    .orderByAsc(PlatformPageActionEventEntity::getId)
                                    .last("limit " + safeLimit(limit, 10)))
                    .stream()
                    .filter(event -> isOwnedPageAction(session, event) && targetsCurrentPage(session, event))
                    .map(event -> toPageActionDispatch(session, event))
                    .toList();
            return ResponseEntity.ok(ApiResult.ok(requests));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.fail(401, ex.getMessage()));
        }
    }

    @PostMapping("/chat/sessions/{sessionId}/page-actions/{requestId}/result")
    public ResponseEntity<ApiResult<PageActionResultResponse>> submitPageActionResult(
            @PathVariable String sessionId,
            @PathVariable String requestId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody PageActionResultRequest request) {
        try {
            PlatformEmbedTokenClaims claims = verifyBearer(authorization);
            PlatformEmbedSessionEntity session = sessionService.requireActiveSession(sessionId, claims);
            String normalizedRequestId = requiredRequestText(requestId, "requestId");
            if (request != null
                    && StringUtils.hasText(request.requestId())
                    && !normalizedRequestId.equals(request.requestId().trim())) {
                throw new IllegalArgumentException("page action result requestId does not match path");
            }
            PlatformPageActionEventEntity event = findPageActionEvent(session, normalizedRequestId);
            if (event == null) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiResult.fail(404, "page action request not found: " + normalizedRequestId));
            }
            if (request != null
                    && StringUtils.hasText(request.actionKey())
                    && StringUtils.hasText(event.getActionKey())
                    && !event.getActionKey().equals(request.actionKey().trim())) {
                throw new IllegalArgumentException("page action result actionKey does not match request");
            }
            if (request == null || !PageActionResultStatus.isKnown(request.status())) {
                throw new IllegalArgumentException("unsupported page action status");
            }
            String status = request.status();
            String currentStatus = normalizeEventStatus(event.getStatus());
            if (status.equals(currentStatus)) {
                return ResponseEntity.ok(ApiResult.ok(new PageActionResultResponse(
                        event.getRequestId(), event.getActionKey(), currentStatus, event.getErrorMessage())));
            }
            boolean canComplete = "EXECUTING".equals(currentStatus)
                    || ("REQUESTED".equals(currentStatus) && canCompleteWithoutExecution(status));
            if (!canComplete) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResult.fail(409,
                                "page action request is no longer active: " + normalizedRequestId
                                        + " (status=" + currentStatus + ")"));
            }
            String resultJson = toJson(request);
            String errorMessage = text(request.error());
            int updated = pageActionEventMapper.update(
                    null,
                    new UpdateWrapper<PlatformPageActionEventEntity>()
                            .eq("id", event.getId())
                            .eq("status", currentStatus)
                            .set("status", status)
                            .set("result_json", resultJson)
                            .set("error_message", errorMessage)
                            .set("completed_at", LocalDateTime.now()));
            if (updated != 1) {
                PlatformPageActionEventEntity latest = findPageActionEvent(session, normalizedRequestId);
                if (latest != null && status.equals(normalizeEventStatus(latest.getStatus()))) {
                    return ResponseEntity.ok(ApiResult.ok(new PageActionResultResponse(
                            latest.getRequestId(), latest.getActionKey(), status, latest.getErrorMessage())));
                }
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResult.fail(409,
                                "page action request changed before result submission: " + normalizedRequestId));
            }
            return ResponseEntity.ok(ApiResult.ok(new PageActionResultResponse(
                    event.getRequestId(),
                    event.getActionKey(),
                    status,
                    errorMessage)));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.fail(401, ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(ApiResult.fail(400, ex.getMessage()));
        }
    }

    /** Resolve only the interaction previously bound by the trusted Runtime to this completed navigation. */
    @GetMapping("/chat/sessions/{sessionId}/page-bridge/navigations/{requestId}/interaction")
    @Transactional
    public ResponseEntity<ApiResult<NavigationInteractionResponse>> navigationInteraction(
            @PathVariable String sessionId, @PathVariable String requestId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        try {
            PlatformEmbedTokenClaims claims = verifyBearer(authorization);
            String normalizedSessionId = requiredRequestText(sessionId, "sessionId");
            String normalizedRequestId = requiredRequestText(requestId, "requestId");
            // Same lock order as rebind: session, then event. A target-page token
            // must match the current binding, not just the business principal.
            PlatformEmbedSessionEntity session = sessionService.requireActiveSessionForNavigationRebind(normalizedSessionId, claims);
            if (!Objects.equals(session.getGlobalUserId(), claims.getGlobalUserId())) {
                throw new PlatformEmbedTokenException("embed business identity changed");
            }
            if (!sameText(session.getPageInstanceId(), claims.getPageInstanceId())
                    || !sameText(session.getPageKey(), claims.getPageKey())
                    || !sameText(session.getRoute(), claims.getRoute())) {
                throw new PlatformEmbedTokenException("target Page Bridge does not match embed token");
            }
            PlatformPageActionEventEntity event = findPageActionEventForUpdate(session, normalizedRequestId);
            if (event == null || !"NAVIGATE".equals(event.getCommandType())
                    || !PlatformPageBridgeCommandService.NAVIGATE_ACTION.equals(event.getActionKey())
                    || !"SUCCESS".equals(event.getStatus()) || expiredDocumentNavigation(event)) {
                throw new IllegalArgumentException("document navigation is unavailable");
            }
            Map<String, Object> args = parseJsonObject(event.getArgsJson());
            Map<String, Object> data = mapValue(parseJsonObject(event.getResultJson()).get("data"));
            String interactionId = text(args.get("interactionId"));
            if (!Boolean.TRUE.equals(args.get("documentNavigation"))
                    || !Boolean.TRUE.equals(data.get("ready"))
                    || !sameText(event.getTargetPageKey(), session.getPageKey())
                    || !routeMatches(event.getTargetRoute(), session.getRoute())
                    || !sameText(text(data.get("pageKey")), session.getPageKey())
                    || !sameText(text(data.get("pageInstanceId")), session.getPageInstanceId())
                    || !sameText(text(data.get("route")), session.getRoute())
                    || interactionId == null || !interactionId.matches("wfi_[0-9a-f]{32}")) {
                throw new IllegalArgumentException("document navigation is unavailable");
            }
            // The Runtime may not yet have persisted the interaction's trusted
            // history epoch. A client may retry this read, but must not replay a submit.
            if (!chatEventService.interactionReady(session, interactionId)) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .cacheControl(CacheControl.noStore())
                        .body(ApiResult.fail(409, "navigation interaction is not ready"));
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(new NavigationInteractionResponse(normalizedRequestId, interactionId)));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        }
    }

    /** Read the trusted waiting interaction only for a cancellation from its still-bound source page. */
    @GetMapping("/chat/sessions/{sessionId}/page-bridge/navigations/{requestId}/cancelled-interaction")
    @Transactional
    public ResponseEntity<ApiResult<NavigationInteractionResponse>> cancelledNavigationInteraction(
            @PathVariable String sessionId, @PathVariable String requestId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        try {
            PlatformEmbedTokenClaims claims = verifyBearer(authorization);
            String normalizedSessionId = requiredRequestText(sessionId, "sessionId");
            String normalizedRequestId = requiredRequestText(requestId, "requestId");
            PlatformEmbedSessionEntity session = sessionService.requireActiveSessionForNavigationRebind(normalizedSessionId, claims);
            if (!Objects.equals(session.getGlobalUserId(), claims.getGlobalUserId())
                    || !sameText(session.getPageInstanceId(), claims.getPageInstanceId())
                    || !sameText(session.getPageKey(), claims.getPageKey())
                    || !sameText(session.getRoute(), claims.getRoute())) {
                throw new PlatformEmbedTokenException("source Page Bridge does not match embed token");
            }
            PlatformPageActionEventEntity event = findPageActionEventForUpdate(session, normalizedRequestId);
            if (event == null || !"NAVIGATE".equals(event.getCommandType())
                    || !PlatformPageBridgeCommandService.NAVIGATE_ACTION.equals(event.getActionKey())
                    || !"USER_CANCELLED".equals(event.getStatus())
                    || !sameText(event.getTargetPageInstanceId(), session.getPageInstanceId())
                    || expiredDocumentNavigation(event)) {
                throw new IllegalArgumentException("cancelled navigation is unavailable");
            }
            Map<String, Object> args = parseJsonObject(event.getArgsJson());
            Map<String, Object> data = mapValue(parseJsonObject(event.getResultJson()).get("data"));
            String interactionId = text(args.get("interactionId"));
            if (!Boolean.TRUE.equals(args.get("documentNavigation")) || Boolean.TRUE.equals(data.get("ready"))
                    || interactionId == null || !interactionId.matches("wfi_[0-9a-f]{32}")) {
                throw new IllegalArgumentException("cancelled navigation is unavailable");
            }
            if (!chatEventService.interactionReady(session, interactionId)) {
                return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore())
                        .body(ApiResult.fail(409, "navigation interaction is not ready"));
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(new NavigationInteractionResponse(normalizedRequestId, interactionId)));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        }
    }

    @PostMapping("/chat/sessions/{sessionId}/page-actions/{requestId}/claim")
    @Transactional
    public ResponseEntity<ApiResult<PageActionClaimResponse>> claimPageAction(
            @PathVariable String sessionId,
            @PathVariable String requestId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) PageActionClaimRequest request) {
        try {
            PlatformEmbedTokenClaims claims = verifyBearer(authorization);
            PlatformEmbedSessionEntity session = sessionService.requireActiveSessionForNavigationRebind(sessionId, claims);
            if (!sameText(session.getPageInstanceId(), claims.getPageInstanceId())) {
                throw new PlatformEmbedTokenException("embed chat session does not match embed token");
            }
            String normalizedRequestId = requiredRequestText(requestId, "requestId");
            if (request != null && StringUtils.hasText(request.requestId())
                    && !normalizedRequestId.equals(request.requestId().trim())) {
                throw new IllegalArgumentException("page action claim requestId does not match path");
            }
            PlatformPageActionEventEntity event = findPageActionEvent(session, normalizedRequestId);
            if (event == null) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiResult.fail(404, "page action request not found: " + normalizedRequestId));
            }
            if (request != null && StringUtils.hasText(request.actionKey())
                    && StringUtils.hasText(event.getActionKey())
                    && !event.getActionKey().equals(request.actionKey().trim())) {
                throw new IllegalArgumentException("page action claim actionKey does not match request");
            }
            // Navigation is a platform-owned command, not a business catalog action.
            // Re-evaluate the catalog before an already queued action can be claimed:
            // an administrator may have restricted it after it was dispatched.
            boolean navigation = isNavigation(event);
            if (navigation) {
                // Check freshness after acquiring the event lock. Otherwise a claim may
                // wait behind another transaction until after the navigation expires.
                event = findPageActionEventForUpdate(session, normalizedRequestId);
                if (event == null || !"NAVIGATE".equals(event.getCommandType())
                        || !PlatformPageBridgeCommandService.NAVIGATE_ACTION.equals(event.getActionKey())) {
                    return ResponseEntity.status(HttpStatus.CONFLICT)
                            .body(ApiResult.fail(409, "page navigation changed before claim"));
                }
            }
            if (navigation && expiredDocumentNavigation(event)) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResult.fail(409, "document navigation expired"));
            }
            if (!targetsCurrentPage(session, event)) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResult.fail(409, "page action no longer belongs to the active page instance"));
            }
            {
                String catalogActionKey = navigation ? navigationActionKey(event) : event.getActionKey();
                if (pageCatalog == null || !StringUtils.hasText(session.getProjectCode())
                        || !StringUtils.hasText(event.getTargetPageKey())
                        || !StringUtils.hasText(catalogActionKey)
                        || !StringUtils.hasText(event.getActionContractHash())) {
                    return ResponseEntity.status(HttpStatus.CONFLICT)
                            .body(ApiResult.fail(409, "page action catalog is unavailable"));
                }
                var locked = pageCatalog.findActiveActionAndPageForUpdate(session.getProjectCode(),
                        event.getTargetPageKey(), catalogActionKey).orElse(null);
                ActionView action = locked == null ? null : locked.action();
                var page = locked == null ? null : locked.page();
                Boolean riskRequiresConfirmation = action == null ? null
                        : PageActionRiskFloor.requiresConfirmation(action);
                if (action == null
                        || riskRequiresConfirmation == null
                        || !Objects.equals(event.getActionContractHash(),
                                PageActionContractFingerprint.of(action, page, objectMapper))
                        || (action.allowedAgentIds() != null && !action.allowedAgentIds().isEmpty()
                                && !action.allowedAgentIds().contains(session.getAgentId()))
                        || ((action.confirmRequired() || riskRequiresConfirmation)
                                && !Boolean.TRUE.equals(event.getConfirmRequired()))) {
                    return ResponseEntity.status(HttpStatus.CONFLICT)
                            .body(ApiResult.fail(409, "page action policy changed or is unavailable"));
                }
                if (event.getEffectApprovalId() != null || event.getEffectApprovalRevision() != null) {
                    if (pageActionEffectReviews == null || event.getEffectApprovalId() == null
                            || event.getEffectApprovalRevision() == null || !Boolean.TRUE.equals(event.getConfirmRequired())) {
                        return ResponseEntity.status(HttpStatus.CONFLICT)
                                .body(ApiResult.fail(409, "page action effect approval is unavailable"));
                    }
                    var approval = pageActionEffectReviews.resolveApprovedForUpdate(session.getProjectCode(),
                            event.getTargetPageKey(), catalogActionKey).orElse(null);
                    if (approval == null || !approval.active()
                            || !("PAGE_LOCAL_DRAFT".equals(approval.effect()) || "PAGE_READ".equals(approval.effect()))
                            || !Objects.equals(approval.approvalId(), event.getEffectApprovalId())
                            || approval.revision() != event.getEffectApprovalRevision()
                            || !Objects.equals(approval.catalogHash(), event.getActionContractHash())) {
                        return ResponseEntity.status(HttpStatus.CONFLICT)
                                .body(ApiResult.fail(409, "page action effect approval changed or was revoked"));
                    }
                }
            }
            int updated = pageActionEventMapper.update(
                    null,
                    new UpdateWrapper<PlatformPageActionEventEntity>()
                            .eq("id", event.getId())
                            .eq("status", "REQUESTED")
                            .set("status", "EXECUTING"));
            if (updated != 1) {
                PlatformPageActionEventEntity latest = findPageActionEvent(session, normalizedRequestId);
                String status = latest == null ? "UNKNOWN" : normalizeEventStatus(latest.getStatus());
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResult.fail(409,
                                "page action request cannot be claimed: " + normalizedRequestId
                                        + " (status=" + status + ")"));
            }
            return ResponseEntity.ok(ApiResult.ok(new PageActionClaimResponse(
                    event.getRequestId(), event.getActionKey(), "EXECUTING", true,
                    trustedPageActionTrace(event.getParentRequestId()))));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.fail(401, ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(ApiResult.fail(400, ex.getMessage()));
        }
    }

    private String navigationActionKey(PlatformPageActionEventEntity event) {
        try {
            Map<String, Object> args = objectMapper.readValue(event.getArgsJson(), new TypeReference<>() { });
            Object value = args.get("resumeActionKey");
            return value instanceof String text && StringUtils.hasText(text) ? text : null;
        } catch (Exception invalid) {
            return null;
        }
    }

    /**
     * The target SPA page calls this after a platform-issued NAVIGATE action
     * completed locally and its new Page Bridge is ready. This is the only
     * public path allowed to move an existing Embed session to a different
     * page instance; ordinary session calls remain strictly page-bound.
     */
    @org.springframework.transaction.annotation.Transactional
    @PostMapping("/chat/sessions/{sessionId}/page-bridge/rebind-v2")
    public ResponseEntity<ApiResult<PageBridgeRebindResponse>> rebindPageBridge(
            @PathVariable String sessionId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody PageBridgeRebindRequest request) {
        try {
            PlatformEmbedTokenClaims claims = verifyBearer(authorization);
            String normalizedSessionId = requiredRequestText(sessionId, "sessionId");
            String navigationRequestId = requiredRequestText(
                    request == null ? null : request.navigationRequestId(), "navigationRequestId");
            PlatformEmbedSessionEntity session = sessionService.requireActiveSessionForNavigationRebind(
                    normalizedSessionId, claims);
            if (!Objects.equals(session.getGlobalUserId(), claims.getGlobalUserId())) {
                throw new PlatformEmbedTokenException("embed business identity changed");
            }
            requireTargetBindingMatchesToken(request, claims);
            PlatformPageActionEventEntity navigation = pageActionEventMapper.selectOne(
                    new LambdaQueryWrapper<PlatformPageActionEventEntity>()
                            .eq(PlatformPageActionEventEntity::getSessionId, normalizedSessionId)
                            .eq(PlatformPageActionEventEntity::getRequestId, navigationRequestId)
                            .eq(PlatformPageActionEventEntity::getCommandType, "NAVIGATE")
                            .eq(PlatformPageActionEventEntity::getActionKey,
                                    PlatformPageBridgeCommandService.NAVIGATE_ACTION)
                            .last("limit 1 for update"));
            if (!isOwnedPageAction(session, navigation) || !navigationRequestId.equals(navigation.getRequestId())
                    || !"NAVIGATE".equals(navigation.getCommandType())
                    || !PlatformPageBridgeCommandService.NAVIGATE_ACTION.equals(navigation.getActionKey())) {
                throw new IllegalArgumentException("platform navigation was not found: " + navigationRequestId);
            }
            // The source page claims the navigation only after any required
            // confirmation. A merely requested navigation cannot rebind a session.
            if (!"EXECUTING".equals(navigation.getStatus()) && !"SUCCESS".equals(navigation.getStatus())) {
                throw new IllegalArgumentException("platform navigation is no longer active: " + navigationRequestId);
            }
            if (!sameText(navigation.getTargetPageKey(), request.pageKey())
                    || !routeMatches(navigation.getTargetRoute(), request.route())) {
                throw new IllegalArgumentException("target page does not match pending platform navigation");
            }
            Map<String, Object> previousData = mapValue(parseJsonObject(navigation.getResultJson()).get("data"));
            if (Boolean.TRUE.equals(previousData.get("ready"))) {
                if (!sameText(text(previousData.get("pageInstanceId")), request.pageInstanceId())
                        || !sameText(session.getPageInstanceId(), request.pageInstanceId())
                        || !sameText(session.getPageKey(), request.pageKey())
                        || !sameText(session.getRoute(), request.route())) {
                    throw new IllegalArgumentException("completed navigation does not match the current page");
                }
                return ResponseEntity.ok(ApiResult.ok(new PageBridgeRebindResponse(
                        session.getSessionId(), session.getPageKey(), session.getPageInstanceId(), session.getRoute())));
            }
            if (expiredDocumentNavigation(navigation)) {
                throw new IllegalArgumentException("document navigation expired");
            }
            if (!StringUtils.hasText(navigation.getTargetPageInstanceId())
                    || !navigation.getTargetPageInstanceId().equals(session.getPageInstanceId())) {
                throw new IllegalArgumentException("navigation source page is no longer active");
            }
            // Serialize before either database write: a validation/serialization response must
            // not commit a partially rebound session when this controller returns HTTP 400.
            String navigationResult = toJson(Map.of(
                    "protocolVersion", "1.0", "type", "page.action.result",
                    "requestId", navigation.getRequestId(), "actionKey", navigation.getActionKey(),
                    "status", "SUCCESS", "data", Map.of(
                            "pageKey", request.pageKey().trim(),
                            "pageInstanceId", request.pageInstanceId().trim(),
                            "route", request.route().trim(), "ready", true)));
            sessionService.rebindBridgeAfterNavigation(
                    session,
                    claims,
                    request.pageKey(),
                    request.pageInstanceId(),
                    request.route(),
                    request.bridgeActions(),
                    request.sdkVersion());
            navigation.setStatus("SUCCESS");
            navigation.setResultJson(navigationResult);
            navigation.setErrorMessage(null);
            navigation.setCompletedAt(LocalDateTime.now());
            if (pageActionEventMapper.updateById(navigation) != 1) {
                throw new IllegalStateException("navigation event changed during page bridge rebind");
            }
            return ResponseEntity.ok(ApiResult.ok(new PageBridgeRebindResponse(
                    session.getSessionId(),
                    session.getPageKey(),
                    session.getPageInstanceId(),
                    session.getRoute())));
        } catch (PlatformEmbedTokenException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResult.fail(401, ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(ApiResult.fail(400, ex.getMessage()));
        }
    }

    private EmbedChatMessageResponse executeEmbedMessage(String sessionId,
                                                         String authorization,
                                                         EmbedChatMessageRequest request) {
        PlatformEmbedTokenClaims claims = verifyChatBearer(authorization);
        PlatformEmbedSessionEntity session = sessionService.requireActiveSession(sessionId, claims);
        String message = request == null ? null : request.message();
        requireText(message, "message");
        String model = request.selectedModel();
        if (claims.getHostUserId() != null) {
            requireHostedText(request);
            return hostedResponse(session, claims, message, model);
        }
        validateOfficeSelection(request);
        PlatformEmbedTurnLeaseService.TurnAdmission admission = requireTurnLeaseService().admitMessage(session, message);
        Map<String, Object> runtimeBody = runtimeContext(session, claims);
        attachTurnOptions(request, runtimeBody, admission, model);
        attachPageObservation(request, session, runtimeBody);
        runtimeBody.put("message", message);
        runtimeBody.put("intentHint", "EMBED_CHAT");
        runtimeBody.put("entryType", "EMBED");
        return executeWithLease(session, runtimeBody, admission);
    }

    private EmbedChatMessageResponse executeWithLease(PlatformEmbedSessionEntity session, Map<String, Object> body,
                                                       PlatformEmbedTurnLeaseService.TurnAdmission admission) {
        try {
            return executeRuntimeMessage(session, body, admission);
        } catch (RuntimeException ex) {
            requireTurnLeaseService().unknown(session, admission);
            throw ex;
        }
    }

    private Map<String, Object> runtimeContext(PlatformEmbedSessionEntity session,
                                               PlatformEmbedTokenClaims claims) {
        // Ownership is derived only from verified token/session claims — never from request body.
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("agentId", session.getAgentId());
        runtimeBody.put("sessionId", session.getSessionId());
        runtimeBody.put("userId", claims.getExternalUserId());
        runtimeBody.put("projectCode", session.getProjectCode());
        putIfText(runtimeBody, "appId", session.getAppId());
        putIfText(runtimeBody, "tenantId", session.getTenantId());
        putIfText(runtimeBody, "externalUserId", session.getExternalUserId());
        putIfText(runtimeBody, "globalUserId", session.getGlobalUserId());
        putIfText(runtimeBody, "userName", claims.getUserName());
        Map<String, Object> attributes = claims.getAttributes() == null ? Map.of() : claims.getAttributes();
        runtimeBody.put("attributes", attributes);
        putIfText(runtimeBody, "deptId", text(attributes.get("deptId")));
        putIfText(runtimeBody, "deptName", text(attributes.get("deptName")));
        runtimeBody.put("pageKey", session.getPageKey());
        runtimeBody.put("route", session.getRoute());
        runtimeBody.put("roles", claims.getRoles() == null ? List.of() : claims.getRoles());
        Map<String, Object> metadata = new LinkedHashMap<>();
        putIfText(metadata, "tenantId", session.getTenantId());
        putIfText(metadata, "appId", session.getAppId());
        putIfText(metadata, "projectCode", session.getProjectCode());
        putIfText(metadata, "externalUserId", session.getExternalUserId());
        putIfText(metadata, "globalUserId", session.getGlobalUserId());
        putIfText(metadata, "userName", claims.getUserName());
        putIfText(metadata, "deptId", text(attributes.get("deptId")));
        putIfText(metadata, "deptName", text(attributes.get("deptName")));
        putIfText(metadata, "pageInstanceId", session.getPageInstanceId());
        putIfText(metadata, "origin", session.getOrigin());
        metadata.put("entryType", "EMBED");
        putIfText(metadata, "route", session.getRoute());
        runtimeBody.put("metadata", metadata);
        return runtimeBody;
    }

    private EmbedChatMessageResponse executeRuntimeMessage(PlatformEmbedSessionEntity session,
                                                            Map<String, Object> runtimeBody,
                                                            PlatformEmbedTurnLeaseService.TurnAdmission admission) {
        // Identity comes only from verified Embed token/session claims — never from chat body.
        String trustedUserId = session.getExternalUserId();
        if (!StringUtils.hasText(trustedUserId) || !StringUtils.hasText(session.getTenantId())
                || !StringUtils.hasText(session.getProjectCode())) {
            throw new PlatformEmbedTokenException("embed session identity is incomplete");
        }
        ResponseEntity<Map<String, Object>> runtimeResponse = trustedExecutionGateway.executeTrusted(
                runtimeBody, "EMBED_SESSION", session.getTenantId(), trustedUserId.trim(),
                com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal.business(
                        session.getTenantId(), trustedUserId, session.getProjectCode()));
        if (A2uiNegotiation.isInputId(runtimeBody.get("interactionId"))
                && runtimeResponse.getBody() != null) {
            var result = runtimeResponse.getBody();
            String code = firstText(text(result.get("code")), text(mapValue(result.get("metadata")).get("code")));
            if ("AGENT_INPUT_INVALID".equals(code) || "AGENT_INPUT_EXPIRED".equals(code) || terminalReadFailure(code)) {
                requireTurnLeaseService().agentInputRejected(session, admission, code);
                throw new AgentInputRejected(code);
            }
        }
        if (runtimeResponse.getBody() != null && "AGENT_MODEL_UNAVAILABLE".equals(runtimeResponse.getBody().get("code"))) {
            throw new EmbedRuntimeFailure("AGENT_MODEL_UNAVAILABLE");
        }
        if (runtimeResponse.getStatusCode().value() == 403) {
            throw new IllegalStateException("interaction does not belong to the current session/user");
        }
        if (runtimeResponse.getStatusCode().value() == 409) {
            throw new IllegalArgumentException("interaction submit conflict");
        }
        if (runtimeResponse.getStatusCode().value() == 410) {
            throw new IllegalArgumentException("interaction session expired");
        }
        if (!runtimeResponse.getStatusCode().is2xxSuccessful() || runtimeResponse.getBody() == null) {
            Map<String, Object> err = runtimeResponse.getBody() == null ? Map.of() : runtimeResponse.getBody();
            String code = text(err.get("code"));
            if (!StringUtils.hasText(code) && err.get("metadata") instanceof Map<?, ?> meta) {
                code = text(meta.get("code"));
            }
            throw new IllegalStateException(StringUtils.hasText(code)
                    ? ("runtime agent execution failed: " + code)
                    : "runtime agent execution failed");
        }
        Map<String, Object> body = runtimeResponse.getBody();
        // Runtime communicates execution failures in a successful HTTP response as success=false.
        // Do not present its diagnostic answer as an assistant reply or record it as a successful turn.
        if (Boolean.FALSE.equals(body.get("success")) && !isWaitingInteraction(body)) {
            if (StringUtils.hasText(text(runtimeBody.get("interactionId")))
                    && "SUPERVISOR_APPROVAL_INVALID".equals(text(mapValue(body.get("metadata")).get("code")))) {
                throw new EmbedInteractionConflict();
            }
            throw new EmbedRuntimeFailure(text(mapValue(body.get("metadata")).get("code")));
        }
        Map<String, Object> metadata = mapValue(body.get("metadata"));
        String answer = text(body.get("answer"));
        String interactionId = text(mapValue(body.get("uiRequest")).get("interactionId"));
        if (isWaitingInteraction(body)) {
            if (interactionId == null || !turnLeaseService.waiting(session, admission, interactionId)
                    || !turnLeaseService.recordWaitingAnswer(session, admission, answer, body, text(metadata.get("traceId")))) {
                throw new IllegalStateException("waiting interaction could not be tracked");
            }
        } else if (!turnLeaseService.completeAndRecord(session, admission, answer, body, text(metadata.get("traceId")))) {
            throw new IllegalStateException("completed turn is no longer current");
        }
        return new EmbedChatMessageResponse(
                firstText(text(body.get("sessionId")), session.getSessionId()),
                answer,
                text(body.get("intentType")),
                stringList(body.get("toolCalls")),
                metadata,
                body.get("uiRequest"));
    }

    private PlatformEmbedTurnLeaseService requireTurnLeaseService() {
        if (turnLeaseService == null) throw new IllegalStateException("turn tracking is unavailable");
        return turnLeaseService;
    }

    // A logical failure can arrive after a tool has run. Do not replay the turn or echo
    // diagnostic text, planner details or arbitrary downstream codes to the embed client.
    private static ResponseEntity<ApiResult<EmbedChatMessageResponse>> runtimeFailure(String sessionId, String code) {
        int status = runtimeFailureStatus(code);
        ApiResult<EmbedChatMessageResponse> response = ApiResult.fail(status, safeRuntimeFailureMessage(code));
        if (status != 503 || "INTERACTIVE_PLANNER_TRANSPORT".equals(code)) {
            response.setData(new EmbedChatMessageResponse(sessionId, null, null, List.of(), Map.of("code", code), null));
        }
        return ResponseEntity.status(status).body(response);
    }

    private static int runtimeFailureStatus(String code) {
        return switch (code == null ? "" : code) {
            case "INTERACTIVE_PLANNER_BUDGET", "AGENT_MODEL_UNAVAILABLE" -> 422;
            case "INTERACTIVE_PLANNER_TIMEOUT" -> 504;
            case "INTERACTIVE_PLANNER_RESPONSE", "SUPERVISOR_PUBLIC_FINAL_TOOL_CALL",
                    "AGENT_INPUT_RESULT_UNAVAILABLE", "INTERACTIVE_PRESENTATION_INCOMPLETE" -> 502;
            default -> 503;
        };
    }

    static String safeRuntimeFailureMessage(String code) {
        if ("AGENT_MODEL_UNAVAILABLE".equals(code)) return "所选模型不可用，请重新选择或联系管理员。";
        if ("INTERACTIVE_PLANNER_BUDGET".equals(code)) return "本轮规划达到用量上限，请先核对已执行的操作，再缩小请求范围。";
        if ("INTERACTIVE_PLANNER_TIMEOUT".equals(code)) return "规划等待超时，请先核对业务记录，避免重复提交。";
        if ("INTERACTIVE_PLANNER_TRANSPORT".equals(code)) return "暂时无法连接规划服务，请先核对业务记录，避免重复提交。";
        if ("INTERACTIVE_PLANNER_RESPONSE".equals(code)) return "未取得有效的规划结果，请先核对业务记录，避免重复提交。";
        if ("SUPERVISOR_PUBLIC_FINAL_TOOL_CALL".equals(code)) return "生成答复时已阻止额外调用，请先核对已执行的操作。";
        if ("AGENT_INPUT_RESULT_UNAVAILABLE".equals(code) || "INTERACTIVE_PRESENTATION_INCOMPLETE".equals(code)) return "未能呈现查询结果，请先核对业务记录。";
        if (terminalReadFailure(code)) return "已收到填写内容，但查询未完成，请重新发起查询。";
        if ("AGENT_INPUT_INVALID".equals(code)) return "请检查所填内容后重新提交。";
        if ("AGENT_INPUT_EXPIRED".equals(code)) return "本次填写已过期，请重新发起请求。";
        if ("SUPERVISOR_PAGE_ACTION_NOT_EXECUTED".equals(code)) {
            return "本轮没有执行页面操作，请确认所需信息后重试。";
        }
        if ("PAGE_BRIDGE_PRECONDITION_FAILED".equals(code)) {
            return "页面操作条件不满足，本次未完成，请检查输入后重试。";
        }
        if ("HTTP_API_WORKFLOW_RESULT_UNCONFIRMED".equals(code) || "PAGE_BRIDGE_RESULT_UNCONFIRMED".equals(code)) {
            return "操作结果尚未确认，请先核对业务记录，避免重复提交。";
        }
        if ("SUPERVISOR_PLAN_INCOMPLETE".equals(code)) {
            return "请求未能全部完成，请先核对已执行的操作，再调整条件重试。";
        }
        if ("SUPERVISOR_PLAN_REQUIRED".equals(code)) {
            return "未能完成请求规划，请检查输入条件后重试。";
        }
        return RUNTIME_FAILURE_MESSAGE;
    }

    private static final class EmbedRuntimeFailure extends RuntimeException {
        private final String code;
        private EmbedRuntimeFailure(String code) { this.code = code; }
    }

    private static final class EmbedInteractionConflict extends RuntimeException {
    }

    private static final class AgentInputRejected extends RuntimeException {
        private final String code;
        private AgentInputRejected(String code) { this.code = code; }
    }

    private boolean isWaitingInteraction(Map<String, Object> body) {
        Map<String, Object> metadata = mapValue(body.get("metadata"));
        String code = text(metadata.get("code"));
        Map<String, Object> request = mapValue(body.get("uiRequest"));
        return PlatformEmbedTurnLeaseService.isWaiting(code, request)
                && StringUtils.hasText(text(request.get("interactionId")));
    }

    private PageActionDispatchRequest toPageActionDispatch(PlatformEmbedSessionEntity session,
                                                           PlatformPageActionEventEntity event) {
        Map<String, Object> target = new LinkedHashMap<>();
        putIfText(target, "pageInstanceId", event.getTargetPageInstanceId());
        Map<String, Object> metadata = new LinkedHashMap<>();
        putIfText(metadata, "tenantId", session.getTenantId());
        putIfText(metadata, "appId", session.getAppId());
        putIfText(metadata, "projectCode", session.getProjectCode());
        putIfText(metadata, "agentId", session.getAgentId());
        putIfText(metadata, "commandType", event.getCommandType());
        putIfText(metadata, "parentRequestId", event.getParentRequestId());
        putIfText(metadata, "traceId", trustedPageActionTrace(event.getParentRequestId()));
        putIfText(metadata, "pageKey", firstText(event.getTargetPageKey(), session.getPageKey()));
        putIfText(metadata, "route", firstText(event.getTargetRoute(), session.getRoute()));
        return new PageActionDispatchRequest(
                "page.action.requested",
                "1.0",
                event.getRequestId(),
                event.getActionKey(),
                event.getTitle(),
                event.getNodeId(),
                target,
                Boolean.TRUE.equals(event.getConfirmRequired()),
                parseJsonObject(event.getArgsJson()),
                metadata);
    }

    private static String trustedPageActionTrace(String parentRequestId) {
        return parentRequestId != null && parentRequestId.matches("bridge-t1-[0-9a-f]{32}-[0-9a-f]{32}")
                ? parentRequestId.substring("bridge-t1-".length(), "bridge-t1-".length() + 32) : null;
    }

    private PlatformEmbedTokenClaims verifyChatBearer(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")
                || !authorization.substring(7).trim().startsWith("hosted.")) return verifyBearer(authorization);
        var claims = tokenService.verifyHosted(authorization.substring(7).trim());
        hosted.requireClaims(claims);
        return claims;
    }

    private static void requireHostedText(EmbedChatMessageRequest request) {
        if (request.officeFileIds() != null && !request.officeFileIds().isEmpty()
                || request.managedExecutorRequested() != null && request.managedExecutorRequested().asBoolean()
                || request.workspace() != null && !request.workspace().isNull()) {
            throw new IllegalArgumentException("此助手仅接受只读文本查询");
        }
    }

    private EmbedChatMessageResponse hostedResponse(PlatformEmbedSessionEntity session, PlatformEmbedTokenClaims claims,
                                                     String message, String model) {
        try {
            String answer = hosted.run(session, claims, message, model);
            return new EmbedChatMessageResponse(session.getSessionId(), answer, "HOSTED_APP", List.of(), Map.of(), null);
        } catch (HostedAgentEntry.ModelUnavailable ex) {
            throw new EmbedRuntimeFailure("AGENT_MODEL_UNAVAILABLE");
        }
    }

    private PlatformEmbedTokenClaims verifyBearer(String authorization) {
        if (!StringUtils.hasText(authorization) || !authorization.startsWith("Bearer ")) {
            throw new PlatformEmbedTokenException("Authorization Bearer embed token is required");
        }
        PlatformEmbedTokenClaims claims = tokenService.verify(authorization.substring("Bearer ".length()).trim());
        if (!"default".equals(claims.getTenantId()) || !StringUtils.hasText(claims.getProjectCode())
                || !StringUtils.hasText(claims.getExternalUserId())
                || businessUserSyncService.activeBusinessUserId(claims.getTenantId(), claims.getProjectCode(),
                        claims.getExternalUserId()).isEmpty()) {
            throw new PlatformEmbedTokenException("business identity unavailable");
        }
        return claims;
    }

    private Map<String, Object> verifyWithCapability(String appKey,
                                                     String timestamp,
                                                     String nonce,
                                                     String signature,
                                                     EmbedTokenExchangeRequest request) {
        ResponseEntity<Map<String, Object>> response;
        try {
            response = capabilityProxyClient.verifyEmbedTokenExchange(
                    appKey,
                    timestamp,
                    nonce,
                    signature,
                    Map.of(
                            "projectCode", request.projectCode(),
                            "agentId", request.agentId(),
                            "origin", request.origin()));
        } catch (FeignException ex) {
            if (ex.status() == 403) {
                throw new PlatformEmbedTokenException("embed token exchange is not allowed");
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "embed policy service is unavailable");
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "embed policy service is unavailable");
        }
        if (response != null && response.getStatusCode().value() == 403) {
            throw new PlatformEmbedTokenException("embed token exchange is not allowed");
        }
        if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "embed policy service is unavailable");
        }
        return response.getBody();
    }

    @org.springframework.beans.factory.annotation.Autowired
    private HostedAgentEntry hosted;

    private boolean projectAgentAvailable(String projectCode, String agentId) {
        ResponseEntity<Object> response;
        try {
            response = runtimeProxyClient.listEmbedAgentIdentities(projectCode, "embed-identity");
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "agent service is unavailable");
        }
        if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "agent service is unavailable");
        }
        return PlatformEmbedAgentLookup.find(response.getBody(), projectCode, agentId).isPresent();
    }

    private int safeLimit(int requested, int fallback) {
        int value = requested <= 0 ? fallback : requested;
        return Math.min(Math.max(value, 1), 1000);
    }

    private Integer asInteger(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private Map<String, Object> mapValue(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, val) -> result.put(String.valueOf(key), val));
        return result;
    }

    private Map<String, Object> parseJsonObject(String value) {
        if (!StringUtils.hasText(value)) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(value, new TypeReference<>() {
            });
            return parsed == null ? Map.of() : parsed;
        } catch (JsonProcessingException ex) {
            return Map.of();
        }
    }

    private boolean expiredDocumentNavigation(PlatformPageActionEventEntity event) {
        if (!"NAVIGATE".equals(event.getCommandType())
                || !Boolean.TRUE.equals(parseJsonObject(event.getArgsJson()).get("documentNavigation"))) {
            return false;
        }
        return PlatformPageBridgeCommandService.documentNavigationExpired(event.getRequestedAt());
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("page action result json is invalid", ex);
        }
    }

    private List<String> stringList(Object value) {
        if (!(value instanceof Collection<?> collection)) {
            return List.of();
        }
        return collection.stream()
                .map(String::valueOf)
                .filter(StringUtils::hasText)
                .toList();
    }

    private void requireText(String value, String name) {
        if (!StringUtils.hasText(value)) {
            throw new PlatformEmbedTokenException(name + " is required");
        }
    }

    private String requiredRequestText(String value, String name) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    private PlatformPageActionEventEntity findPageActionEvent(PlatformEmbedSessionEntity session, String requestId) {
        PlatformPageActionEventEntity event = pageActionEventMapper.selectOne(
                new LambdaQueryWrapper<PlatformPageActionEventEntity>()
                        .eq(PlatformPageActionEventEntity::getSessionId, session.getSessionId())
                        .eq(PlatformPageActionEventEntity::getRequestId, requestId)
                        .last("limit 1"));
        return isOwnedPageAction(session, event) && requestId.equals(event.getRequestId()) ? event : null;
    }

    private PlatformPageActionEventEntity findPageActionEventForUpdate(PlatformEmbedSessionEntity session, String requestId) {
        PlatformPageActionEventEntity event = pageActionEventMapper.selectOne(
                new LambdaQueryWrapper<PlatformPageActionEventEntity>()
                        .eq(PlatformPageActionEventEntity::getSessionId, session.getSessionId())
                        .eq(PlatformPageActionEventEntity::getRequestId, requestId)
                        .last("limit 1 for update"));
        return isOwnedPageAction(session, event) && requestId.equals(event.getRequestId()) ? event : null;
    }

    private boolean isNavigation(PlatformPageActionEventEntity event) {
        return "NAVIGATE".equals(event.getCommandType())
                && PlatformPageBridgeCommandService.NAVIGATE_ACTION.equals(event.getActionKey());
    }

    private boolean targetsCurrentPage(PlatformEmbedSessionEntity session, PlatformPageActionEventEntity event) {
        return sameText(event.getTargetPageInstanceId(), session.getPageInstanceId())
                && (isNavigation(event) || sameText(event.getTargetPageKey(), session.getPageKey()));
    }

    private boolean isOwnedPageAction(PlatformEmbedSessionEntity session, PlatformPageActionEventEntity event) {
        return session != null && event != null
                && Objects.equals(session.getSessionId(), event.getSessionId())
                && Objects.equals(session.getTenantId(), event.getTenantId())
                && Objects.equals(session.getAppId(), event.getAppId())
                && Objects.equals(session.getAgentId(), event.getAgentId())
                && StringUtils.hasText(event.getSessionId()) && StringUtils.hasText(event.getTenantId())
                && StringUtils.hasText(event.getAppId()) && StringUtils.hasText(event.getAgentId());
    }

    private String normalizeEventStatus(String status) {
        return StringUtils.hasText(status) ? status.trim().toUpperCase(Locale.ROOT) : "UNKNOWN";
    }

    private boolean canCompleteWithoutExecution(String status) {
        return "USER_CANCELLED".equals(status) || "ACTION_NOT_FOUND".equals(status);
    }

    private void requireTargetBindingMatchesToken(PageBridgeRebindRequest request,
                                                  PlatformEmbedTokenClaims claims) {
        if (request == null) {
            throw new IllegalArgumentException("page bridge rebind request is required");
        }
        String pageKey = requiredRequestText(request.pageKey(), "pageKey");
        String pageInstanceId = requiredRequestText(request.pageInstanceId(), "pageInstanceId");
        String route = requiredRequestText(request.route(), "route");
        if (!sameText(pageKey, claims.getPageKey())
                || !sameText(pageInstanceId, claims.getPageInstanceId())
                || !sameText(route, claims.getRoute())) {
            throw new PlatformEmbedTokenException("target Page Bridge does not match embed token");
        }
    }

    private boolean sameText(String left, String right) {
        return StringUtils.hasText(left)
                && StringUtils.hasText(right)
                && left.trim().equals(right.trim());
    }

    static boolean routeMatches(String routePattern, String actualRoute) {
        if (!StringUtils.hasText(routePattern) || !StringUtils.hasText(actualRoute)) {
            return false;
        }
        String pattern = routePattern.trim();
        var parameter = java.util.regex.Pattern.compile(":([A-Za-z0-9_-]+)|\\{([A-Za-z0-9_-]+)\\}").matcher(pattern);
        StringBuilder regex = new StringBuilder("^");
        int start = 0;
        while (parameter.find()) {
            regex.append(java.util.regex.Pattern.quote(pattern.substring(start, parameter.start()))).append("[^/]+");
            start = parameter.end();
        }
        regex.append(java.util.regex.Pattern.quote(pattern.substring(start))).append("(?:/)?$");
        return actualRoute.trim().matches(regex.toString());
    }

    private void putIfText(Map<String, Object> map, String key, String value) {
        if (StringUtils.hasText(value)) {
            map.put(key, value);
        }
    }

    private String firstText(String primary, String fallback) {
        return StringUtils.hasText(primary) ? primary : fallback;
    }

    private ResponseEntity<StreamingResponseBody> streamResponse(StreamingResponseBody stream) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(stream);
    }

    public record EmbedTokenExchangeRequest(
            String projectCode,
            String agentId,
            String pageKey,
            String pageInstanceId,
            String route,
            String origin,
            BusinessPrincipal principal,
            String businessSessionId,
            Long businessSessionExpiresAt,
            String sdkInstanceId,
            String sdkLanguage) {
        public EmbedTokenExchangeRequest(String projectCode, String agentId, String pageKey,
                                         String pageInstanceId, String route, String origin,
                                         BusinessPrincipal principal, String businessSessionId, Long businessSessionExpiresAt) {
            this(projectCode, agentId, pageKey, pageInstanceId, route, origin, principal,
                    businessSessionId, businessSessionExpiresAt, null, null);
        }

        public EmbedTokenExchangeRequest(String projectCode, String agentId, String pageKey,
                                         String pageInstanceId, String route, String origin,
                                         BusinessPrincipal principal) {
            this(projectCode, agentId, pageKey, pageInstanceId, route, origin, principal, null, null);
        }
    }

    public record BusinessSessionRevokeRequest(String projectCode, String businessSessionId) { }

    public record EmbedTokenExchangeResponse(
            String token,
            long expiresIn,
            Map<String, String> sessionHint,
            boolean businessSessionBound,
            boolean businessSessionExpiryApplied) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BusinessPrincipal(
            String externalUserId,
            String globalUserId,
            String userName,
            List<String> roles,
            Map<String, Object> attributes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EmbedChatMessageRequest(String message, List<String> officeFileIds,
                                          com.fasterxml.jackson.databind.JsonNode managedExecutorRequested,
                                          com.fasterxml.jackson.databind.JsonNode pageObservation,
                                          com.fasterxml.jackson.databind.JsonNode workspace,
                                          Object a2uiVersion, Object a2uiCapabilities,
                                          com.fasterxml.jackson.databind.JsonNode skipMemory,
                                          com.fasterxml.jackson.databind.JsonNode modelInstanceId) {
        String selectedModel() {
            if (modelInstanceId == null || modelInstanceId.isNull()) return null;
            if (!modelInstanceId.isTextual() || modelInstanceId.textValue().isBlank()
                    || modelInstanceId.textValue().length() > 64
                    || !modelInstanceId.textValue().equals(modelInstanceId.textValue().strip())
                    || modelInstanceId.textValue().chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("模型标识无效");
            }
            return modelInstanceId.textValue();
        }
        public EmbedChatMessageRequest(String message, List<String> officeFileIds,
                                       com.fasterxml.jackson.databind.JsonNode managedExecutorRequested,
                                       com.fasterxml.jackson.databind.JsonNode pageObservation,
                                       com.fasterxml.jackson.databind.JsonNode workspace,
                                       Object a2uiVersion, Object a2uiCapabilities,
                                       com.fasterxml.jackson.databind.JsonNode skipMemory) {
            this(message, officeFileIds, managedExecutorRequested, pageObservation, workspace, a2uiVersion,
                    a2uiCapabilities, skipMemory, null);
        }
        public EmbedChatMessageRequest(String message, List<String> officeFileIds,
                                       com.fasterxml.jackson.databind.JsonNode managedExecutorRequested,
                                       com.fasterxml.jackson.databind.JsonNode pageObservation,
                                       com.fasterxml.jackson.databind.JsonNode workspace,
                                       Object a2uiVersion, Object a2uiCapabilities) {
            this(message, officeFileIds, managedExecutorRequested, pageObservation, workspace, a2uiVersion,
                    a2uiCapabilities, null);
        }
        public EmbedChatMessageRequest(String message, List<String> officeFileIds,
                                       com.fasterxml.jackson.databind.JsonNode managedExecutorRequested,
                                       com.fasterxml.jackson.databind.JsonNode pageObservation,
                                       com.fasterxml.jackson.databind.JsonNode workspace, Object a2uiVersion) {
            this(message, officeFileIds, managedExecutorRequested, pageObservation, workspace, a2uiVersion, null);
        }
        public EmbedChatMessageRequest(String message, List<String> officeFileIds,
                                       com.fasterxml.jackson.databind.JsonNode managedExecutorRequested,
                                       com.fasterxml.jackson.databind.JsonNode pageObservation,
                                       com.fasterxml.jackson.databind.JsonNode workspace) {
            this(message, officeFileIds, managedExecutorRequested, pageObservation, workspace, null);
        }
        public EmbedChatMessageRequest(String message, List<String> officeFileIds,
                                       com.fasterxml.jackson.databind.JsonNode managedExecutorRequested,
                                       com.fasterxml.jackson.databind.JsonNode pageObservation) {
            this(message, officeFileIds, managedExecutorRequested, pageObservation, null);
        }
        public EmbedChatMessageRequest(String message, List<String> officeFileIds,
                                       com.fasterxml.jackson.databind.JsonNode managedExecutorRequested) {
            this(message, officeFileIds, managedExecutorRequested, null);
        }

        public EmbedChatMessageRequest(String message, List<String> officeFileIds) {
            this(message, officeFileIds, null);
        }

        public EmbedChatMessageRequest(String message) {
            this(message, null);
        }
    }

    private void attachPageObservation(EmbedChatMessageRequest request, PlatformEmbedSessionEntity session,
                                       Map<String, Object> runtimeBody) {
        if (trustedExecutionGateway == null) return;
        var observation = EmbedPageObservation.read(request.pageObservation());
        if (observation == null) return;
        // A SPA can change screens without rebinding its authenticated page bridge.
        // Never use a browser-supplied route or key to look up another page.
        if (request.pageObservation().path("boundPage").booleanValue() && pageCatalog != null
                && StringUtils.hasText(session.getPageKey()) && StringUtils.hasText(session.getProjectCode())) {
            try {
                pageCatalog.findPageByKey(session.getProjectCode(), session.getPageKey())
                        .filter(page -> "ACTIVE".equals(page.lifecycleStatus())
                                && session.getProjectCode().equals(page.projectCode())
                                && session.getPageKey().equals(page.pageKey())
                                && routeMatches(page.routePattern(), session.getRoute()))
                        .ifPresent(page -> observation.describeBoundPage(page.pageKey(), page.name(), page.moduleName(), page.description()));
            } catch (RuntimeException unavailable) {
                log.debug("Embed page description unavailable");
            }
        }
        runtimeBody.put(EmbedPageObservation.KEY, observation);
    }

    private static void validateOfficeSelection(EmbedChatMessageRequest request) {
        var workspace = request.workspace();
        if (workspace != null && !workspace.isNull()
                && (!workspace.isObject() || !"document".equals(workspace.path("type").textValue())
                || !workspace.path("blocks").isArray() || workspace.path("blocks").size() > 2000
                || workspace.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 768 * 1024)) {
            throw new IllegalArgumentException("Invalid document workspace");
        }
        List<String> ids = request.officeFileIds();
        if (ids != null && (ids.size() > 8 || ids.stream().distinct().count() != ids.size()
                || ids.stream().anyMatch(id -> id == null || !id.matches("[0-9a-f-]{36}")))) {
            throw new IllegalArgumentException("Invalid office file selection");
        }
    }

    private void attachTurnOptions(EmbedChatMessageRequest request, Map<String, Object> body,
                                   PlatformEmbedTurnLeaseService.TurnAdmission admission, String model) {
        if (model != null) body.put("modelInstanceId", model);
        if (trustedExecutionGateway != null) A2uiNegotiation.declare(body, request.a2uiVersion(), request.a2uiCapabilities());
        // Untrusted editor observation. Never merge it with session credentials or the routing context.
        if (request.workspace() != null && request.workspace().isObject()) {
            body.put("workspace", request.workspace());
        }
        var requested = request.managedExecutorRequested();
        if (request.skipMemory() != null && request.skipMemory().booleanValue()) {
            body.put("skipMemory", true);
        }
        if (requested != null && requested.isBoolean() && requested.booleanValue()) {
            body.put("managedExecutorRequested", true);
        }
        if (request.officeFileIds() != null) {
            body.put("officeFileIds", request.officeFileIds());
            body.put("officeEpoch", admission.epoch());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EmbedInteractionSubmitRequest(String action,
                                                Map<String, Object> values,
                                                String idempotencyKey, Object a2uiVersion) {
        public EmbedInteractionSubmitRequest(String action, Map<String, Object> values, String idempotencyKey) {
            this(action, values, idempotencyKey, null);
        }
        public EmbedInteractionSubmitRequest(String action, Map<String, Object> values) {
            this(action, values, null);
        }
    }

    public record EmbedChatMessageResponse(
            String sessionId,
            String answer,
            String intentType,
            List<String> toolCalls,
            Map<String, Object> metadata,
            Object uiRequest) {
    }

    public record EmbedChatSessionCreateRequest(
            String pageKey,
            String pageInstanceId,
            String route,
            List<String> bridgeActions,
            String sdkVersion) {
    }

    public record EmbedChatSessionResponse(
            String sessionId,
            String agentId,
            Map<String, Object> principal) {
    }

    public record PageBridgeRebindRequest(
            String navigationRequestId,
            String pageKey,
            String pageInstanceId,
            String route,
            List<String> bridgeActions,
            String sdkVersion) {
    }

    public record PageBridgeRebindResponse(
            String sessionId,
            String pageKey,
            String pageInstanceId,
            String route) {
    }

    public record NavigationInteractionResponse(String navigationRequestId, String interactionId) { }

    public record PageActionDispatchRequest(
            String type,
            String protocolVersion,
            String requestId,
            String actionKey,
            String title,
            String nodeId,
            Map<String, Object> target,
            boolean confirm,
            Map<String, Object> args,
            Map<String, Object> metadata) {
    }

    public record PageActionResultRequest(
            String protocolVersion,
            String type,
            String requestId,
            String actionKey,
            String status,
            Object data,
            String message,
            String error,
            Boolean userConfirmed) {
        public PageActionResultRequest {
            if (status != null) status = status.trim().toUpperCase(Locale.ROOT);
        }
    }

    public record PageActionClaimRequest(String requestId,
                                         String actionKey) {
    }

    public record PageActionClaimResponse(String requestId,
                                          String actionKey,
                                          String status,
                                          boolean claimed,
                                          String traceId) {
    }

    public record PageActionResultResponse(
            String requestId,
            String actionKey,
            String status,
            String error) {
    }
}
