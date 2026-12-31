package com.enterprise.ai.control.internal;

import com.enterprise.ai.control.identity.RuntimeUserMappingLookup;
import com.enterprise.ai.control.internalauth.ControlInternalServiceAuthVerifier;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryProposalService;
import com.enterprise.ai.control.memory.PersonalMemoryRecallService;
import com.enterprise.ai.control.memory.PersonalMemorySettingsService;
import com.enterprise.ai.control.memory.PersonalMemoryIntent;
import com.enterprise.ai.control.memory.PersonalMemoryService;
import com.enterprise.ai.control.memory.PersonalMemoryService.MemoryView;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryHit;
import com.enterprise.ai.control.memory.PersonalMemoryService.RememberCommand;
import com.enterprise.ai.control.memory.PersonalMemoryService.RememberResult;
import com.enterprise.ai.control.memory.PersonalMemoryService.UpdateCommand;
import com.enterprise.ai.control.memory.PersonalMemorySharedQueryService;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Runtime-facing signed internal boundary for controlled Agentic personal-memory tools
 * ({@code search}, {@code save}, {@code update}, {@code forget}). Owner identity and project scope
 * are derived exclusively from the Runtime-attested execution session, never from model arguments.
 */
@RestController
@Slf4j
@RequestMapping("/internal/control/personal-memories")
public class InternalAgentPersonalMemoryController {

    private static final Set<String> ALLOWED_IDENTITY_SOURCES = Set.of("AGENT", "EMBED_SESSION");
    private static final Set<String> ALLOWED_TYPES = Set.of("FACT", "PREFERENCE", "RULE", "NOTE");

    private final ControlInternalServiceAuthVerifier authVerifier;
    private final PersonalMemoryService memoryService;
    private final PersonalMemorySharedQueryService sharedQuery;
    private final RuntimeUserMappingLookup mappingLookup;
    private final ObjectMapper objectMapper;
    private final PersonalMemoryRecallService recall;
    private final PersonalMemoryProposalService proposals;
    private final PersonalMemorySettingsService settings;

    public InternalAgentPersonalMemoryController(
            ControlInternalServiceAuthVerifier authVerifier,
            PersonalMemoryService memoryService,
            PersonalMemorySharedQueryService sharedQuery,
            RuntimeUserMappingLookup mappingLookup,
            ObjectMapper objectMapper,
            PersonalMemoryRecallService recall,
            PersonalMemoryProposalService proposals,
            PersonalMemorySettingsService settings) {
        this.authVerifier = authVerifier;
        this.memoryService = memoryService;
        this.sharedQuery = sharedQuery;
        this.mappingLookup = mappingLookup;
        this.objectMapper = objectMapper;
        this.recall = recall;
        this.proposals = proposals;
        this.settings = settings;
    }

    @PostMapping(value = "/agent-tool", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ToolResponse> executeTool(
            HttpServletRequest request,
            @RequestBody(required = false) byte[] exactBody) {
        byte[] rawBody = exactBody == null ? new byte[0] : exactBody;
        authVerifier.requireRuntime(request, rawBody);
        ToolRequest command = parseRequest(rawBody);
        PersonalMemoryPrincipal owner = resolveOwner(command);
        String verifiedProject = normalizeProject(command.projectCode());

        ToolResponse response = executeOperation(owner, verifiedProject, command);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    private ToolResponse executeOperation(PersonalMemoryPrincipal owner,
                                          String verifiedProject,
                                          ToolRequest command) {
        String op = normalizeUpper(command.operation());
        if (op == null) {
            return refusal("MEMORY_OPERATION_INVALID", "未知的记忆操作");
        }
        try {
            var preference = settings.get(owner);
            boolean stopped = PersonalMemoryIntent.stop(command.userMessage());
            boolean skip = Boolean.TRUE.equals(command.skipMemory()) || stopped;
            boolean read = command.allowRead() && preference.readEnabled() && !skip;
            boolean write = command.allowWrite() && preference.writeEnabled() && !skip;
            String scope = normalizeLower(command.scope());
            if ("CONTEXT".equals(op)) {
                boolean permissionsOnly = "permissions".equals(scope);
                if (stopped && command.allowWrite() && !permissionsOnly) {
                    settings.disableWriting(owner);
                    return new ToolResponse(true, "WRITING_DISABLED", null,null,null,null,null,null,
                            "已停止从对话保存记忆，已有记录保留。",List.of(),false,null,Map.of(),false,false,null,null);
                }
                Map<String, Object> context = Map.of();
                if (read && !permissionsOnly) {
                    Map<String,Object> body = new LinkedHashMap<>();
                    body.put("message", command.userMessage());
                    body.put("projectCode", verifiedProject);
                    body.put("agentId", command.agentId());
                    body.put("sessionId", command.sessionId());
                    body.put("traceId", command.traceId());
                    context = recall.recall(owner, body);
                }
                return new ToolResponse(true, "CONTEXT", null,null,null,null,null,null,
                        null,List.of(),false,null,context,read,write,null,null);
            }
            if (scope != null && !Set.of("project","personal").contains(scope)
                    || "project".equals(scope) && verifiedProject == null) {
                return refusal("MEMORY_SCOPE_INVALID", "项目范围不可用，请先选择有权限的项目");
            }
            if ("SEARCH".equals(op)) return read ? handleSearch(owner, verifiedProject, command)
                    : refusal("MEMORY_READ_DISABLED", "当前未开启读取个人记忆");
            if (!write) return refusal("MEMORY_WRITE_DISABLED", "当前未开启保存个人记忆");
            if (!"SAVE".equals(op) && !read)
                return refusal("MEMORY_READ_DISABLED", "只写模式仅支持明确新增");
            if (!PersonalMemoryIntent.explicit(op, command.userMessage()))
                return refusal("MEMORY_INTENT_REQUIRED", PersonalMemoryIntent.rejectionMessage(op, command.userMessage()));
            if (StringUtils.hasText(command.kind()) && !ALLOWED_TYPES.contains(normalizeUpper(command.kind())))
                return refusal("MEMORY_INVALID_INPUT", "不支持的记忆用途");
            if ("SAVE".equals(op)) {
                boolean widened = "personal".equals(scope) && verifiedProject != null
                        && !command.userMessage().matches(".*(个人记忆|跨项目|所有项目|所有系统|全局).*");
                if (!widened && PersonalMemoryIntent.verbatim(command.userMessage(), command.content())
                        && (command.tags() == null || command.tags().isEmpty())
                        && (!StringUtils.hasText(command.title()) || command.userMessage().contains(command.title()))) {
                    return handleSave(owner, verifiedProject, command, read);
                }
            }
            return reviewChange(owner, verifiedProject, command, op, read);
        } catch (ResponseStatusException rejected) {
            String reason = StringUtils.hasText(rejected.getReason()) ? rejected.getReason() : "记忆操作未通过校验";
            if (reason.contains("credentials and secrets")) {
                reason = "记忆里不能保存密码、Token 或密钥";
            } else if (rejected.getStatusCode().value() == 404) {
                reason = "没有找到这条记忆，或当前助手无权访问该项目的记忆";
            } else if (rejected.getStatusCode().value() == 429) {
                reason = "个人记忆条数已达上限，请先在「我的记忆」清理旧记录";
            }
            return refusal("MEMORY_REJECTED", reason);
        } catch (IllegalArgumentException invalid) {
            return refusal("MEMORY_INVALID_INPUT",
                    StringUtils.hasText(invalid.getMessage()) ? invalid.getMessage() : "记忆参数格式无效");
        }
    }

    private ToolResponse handleSearch(PersonalMemoryPrincipal owner,
                                      String verifiedProject,
                                      ToolRequest command) {
        String requestedScope = normalizeLower(command.scope());
        boolean personalOnly = "personal".equals(requestedScope);
        String queryProject = personalOnly ? null : verifiedProject;
        int limit = command.limit() == null ? 12 : Math.max(1, Math.min(command.limit(), 20));
        QueryCommand query = new QueryCommand(
                command.query() == null ? "" : command.query().trim(),
                null, limit, 6_000,
                trim(command.sessionId()), trim(command.traceId()),
                trim(command.agentId()), queryProject);

        List<Map<String, Object>> items;
        boolean truncated;
        if ("project".equals(requestedScope)) {
            var result = memoryService.queryProjectOnly(owner, query);
            truncated = result.truncated();
            items = result.hits().stream().map(hit -> toSearchHitMap(hit, false)).toList();
        } else if (PersonalMemorySharedQueryService.supportsSharing(owner)) {
            var result = sharedQuery.query(owner, query);
            truncated = result.truncated();
            items = result.hits().stream()
                    .map(shared -> toSearchHitMap(shared.hit(), shared.linkId() != null))
                    .toList();
        } else {
            var result = memoryService.query(owner, query);
            truncated = result.truncated();
            items = result.hits().stream()
                    .map(hit -> toSearchHitMap(hit, false))
                    .toList();
        }
        return new ToolResponse(true, "SEARCHED", null, null, null, null, null, null,
                items.isEmpty() ? "未找到匹配的个人记忆" : "已查询到 " + items.size() + " 条记忆",
                items, truncated, null);
    }

    private static Map<String, Object> toSearchHitMap(QueryHit hit, boolean shared) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("memoryId", hit.id());
        if (hit.revision() != null) view.put("revision", hit.revision());
        view.put("kind", hit.type());
        view.put("scope", hit.projectCode() == null ? "personal" : "project");
        view.put("where", shared ? "共享个人记忆"
                : hit.projectCode() == null ? "个人记忆" : "项目记忆(" + hit.projectCode() + ")");
        if (StringUtils.hasText(hit.title())) {
            view.put("title", hit.title());
        }
        view.put("content", hit.content());
        return Map.copyOf(view);
    }

    private ToolResponse handleSave(PersonalMemoryPrincipal owner,
                                    String verifiedProject,
                                    ToolRequest command, boolean read) {
        if (!StringUtils.hasText(command.content())) {
            return refusal("MEMORY_CONTENT_REQUIRED", "请提供需要记住的具体内容");
        }
        String type = resolveType(command.kind(), "PREFERENCE");
        String targetProject = "personal".equals(normalizeLower(command.scope())) ? null : verifiedProject;
        String turnKey = firstText(command.requestId(), command.traceId());
        if (turnKey == null) return refusal("MEMORY_TURN_REQUIRED", "当前请求缺少有效轮次");
        String idempotencyKey = "agent-tool:" + PersonalMemoryService.sha256(turnKey);
        RememberResult result = memoryService.remember(owner, new RememberCommand(
                type, read ? PersonalMemoryIntent.preferenceKey(type,command.content()) : null,
                trim(command.title()), command.content(), command.tags(), null,
                idempotencyKey, PersonalMemoryService.SOURCE_CONVERSATION,
                trim(command.sessionId()), trim(command.traceId()),
                firstText(command.agentKey(), command.agentId()), targetProject, null, null));
        if (!read) return new ToolResponse(true, "SAVED", null,null,null,null,null,null,
                "已处理记住请求，请在我的记忆中核对。",List.of(),false,null);
        if (result.requiresConfirmation())
            return reviewChange(owner, verifiedProject, command, "SAVE", true);
        // SAVE can create or replay a memory. Replacing one needs a separate UPDATE with a verified
        // revision and explicit user intent, or a proposal confirmed by its owner.
        MemoryView view = result.memory();
        String action = result.created() ? "SAVED" : "UNCHANGED";
        String msg = result.created()
                ? "已记住到「" + placeText(view) + "」，用户可在「我的记忆」查看、修改或删除。"
                : "「" + placeText(view) + "」中已有相同记忆，无需重复保存。";
        return new ToolResponse(true, action, view.id(), view.type(), view.layer(),
                view.layerName(), view.groupName(), view.title(), msg, List.of(), false, null, null,null,null,view.revision(),null);
    }

    private ToolResponse reviewChange(PersonalMemoryPrincipal owner, String project, ToolRequest c, String op, boolean read) {
        String scope = normalizeLower(c.scope());
        String target = "personal".equals(scope) ? null : project;
        String type = resolveType(c.kind(), "SAVE".equals(op) ? "PREFERENCE" : null);
        Set<String> allowed = project == null ? Set.of() : Set.of(project);
        if (!"SAVE".equals(op)) {
            if (!read || c.memoryId() == null || c.memoryId() <= 0)
                return refusal("MEMORY_ID_REQUIRED", "请先选择要变更的记忆");
            if (!memoryService.isOwnedBy(owner,c.memoryId()))
                return refusal("MEMORY_SOURCE_REQUIRED", "请在我的记忆中核对来源并管理这条记录");
            MemoryView old = memoryService.get(owner,c.memoryId());
            if (old.projectCode() != null && !allowed.contains(old.projectCode()))
                return refusal("MEMORY_SCOPE_FORBIDDEN", "当前助手无权修改其他项目的专属记忆");
            if (scope == null || "FORGET".equals(op)) target = old.projectCode();
            boolean single = c.expectedRevision() != null && c.expectedRevision().equals(old.revision())
                    && old.content() != null && old.content().length() >= 2 && c.userMessage().contains(old.content())
                    && java.util.Objects.equals(old.projectCode(),target)
                    && !c.userMessage().matches(".*(所有|全部|或者|以及|同时).*");
            if (single && "FORGET".equals(op) && c.userMessage().matches("^(?:请|请帮我|帮我)?(?:忘掉|忘记|删除|删掉)(?:记忆)?[：: ]*"
                    + java.util.regex.Pattern.quote(old.content()) + "[。！]?$")) {
                memoryService.forgetFromConversation(owner,c.memoryId(),allowed,c.expectedRevision());
                return new ToolResponse(true,"FORGOTTEN",c.memoryId(),null,null,null,null,null,
                        "已删除记忆，后续对话不再带入。", List.of(),false,null);
            }
            if (single && "UPDATE".equals(op) && StringUtils.hasText(c.content())
                    && PersonalMemoryIntent.exactReplacement(c.userMessage(),old.content(),c.content())
                    && !StringUtils.hasText(c.title()) && c.tags() == null
                    && (type == null || type.equals(old.type()))) {
                MemoryView next = memoryService.updateInProjects(owner,c.memoryId(),
                        new UpdateCommand(null,null,c.content(),null,null,null,c.expectedRevision()),allowed);
                return new ToolResponse(true,"UPDATED",next.id(),next.type(),next.layer(),next.layerName(),
                        next.groupName(),next.title(),"已更新「"+placeText(next)+"」中的记忆。",List.of(),false,null,
                        null,null,null,next.revision(),null);
            }
        }
        var receipt = proposals.propose(owner,null,firstText(c.requestId(),c.traceId()),
                new PersonalMemoryProposalService.Change(op,c.memoryId(),c.expectedRevision(),type,c.title(),
                        c.content(),c.tags(),target,null,null,c.sessionId(),firstText(c.agentKey(),c.agentId())),allowed);
        return new ToolResponse(true,receipt.state(),null,null,null,null,null,null,
                receipt.reviewMessage("「我的记忆」"),
                List.of(),false,null,null,null,null,null,receipt.id());
    }

    private PersonalMemoryPrincipal resolveOwner(ToolRequest command) {
        String source = normalizeUpper(command.identitySource());
        if (source == null || !ALLOWED_IDENTITY_SOURCES.contains(source)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "identity source cannot access personal memory");
        }
        String tenant = StringUtils.hasText(command.tenantId())
                ? command.tenantId().trim().toLowerCase(Locale.ROOT)
                : "default";
        String userId = trim(command.userId());
        if (!StringUtils.hasText(userId)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "verified user identity is required");
        }
        if ("EMBED_SESSION".equals(source)) {
            String project = normalizeProject(command.projectCode());
            if (project == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "embed business project is required");
            }
            return PersonalMemoryPrincipal.business(tenant, userId, project);
        }
        Long platformUserId = resolvePlatformUserId(tenant, userId);
        return new PersonalMemoryPrincipal(tenant, userId, platformUserId, null, null);
    }

    private Long resolvePlatformUserId(String tenantId, String runtimeUserId) {
        try {
            Long mapped = mappingLookup.activePlatformUserId(tenantId, runtimeUserId);
            if (mapped != null && mapped > 0) {
                return mapped;
            }
        } catch (RuntimeException ignored) {
            return null; // Failed identity lookup must not grant a different account sharing access.
        }
        if ("default".equals(tenantId) && runtimeUserId.matches("[1-9][0-9]{0,17}")) {
            try {
                return Long.parseLong(runtimeUserId);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private ToolRequest parseRequest(byte[] rawBody) {
        if (rawBody.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "personal memory tool request is empty");
        }
        try {
            ToolRequest parsed = objectMapper.readerFor(ToolRequest.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .readValue(new ByteArrayInputStream(rawBody));
            if (parsed == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "personal memory tool request is invalid");
            }
            return parsed;
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "personal memory tool request is malformed");
        }
    }

    private static String resolveType(String requested, String fallback) {
        String candidate = normalizeUpper(requested);
        if (candidate == null) {
            return fallback;
        }
        return ALLOWED_TYPES.contains(candidate) ? candidate : (fallback != null ? fallback : "NOTE");
    }

    private static String placeText(MemoryView view) {
        String layer = StringUtils.hasText(view.layerName()) ? view.layerName() : "个人记忆";
        return StringUtils.hasText(view.groupName()) ? layer + " · " + view.groupName() : layer;
    }

    private static ToolResponse refusal(String errorCode, String message) {
        return new ToolResponse(false, null, null, null, null, null, null, null,
                message, List.of(), false, errorCode);
    }

    private static String normalizeProject(String projectCode) {
        if (!StringUtils.hasText(projectCode)) return null;
        String trimmed = projectCode.trim().toLowerCase(Locale.ROOT);
        return trimmed.matches("[a-z0-9._:-]{1,96}") ? trimmed : null;
    }

    private static String normalizeUpper(String value) {
        return StringUtils.hasText(value) ? value.trim().toUpperCase(Locale.ROOT) : null;
    }

    private static String normalizeLower(String value) {
        return StringUtils.hasText(value) ? value.trim().toLowerCase(Locale.ROOT) : null;
    }

    private static String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) return value.trim();
        }
        return null;
    }

    public record ToolRequest(
            String identitySource,
            String tenantId,
            String userId,
            String projectCode,
            String agentId,
            String agentKey,
            String sessionId,
            String traceId,
            boolean allowRead,
            boolean allowWrite,
            String operation,
            String query,
            Integer limit,
            Long memoryId,
            String title,
            String content,
            String kind,
            String scope,
            List<String> tags,
            String userMessage,
            String requestId,
            String expectedRevision,
            Boolean skipMemory) {
    }

    public record ToolResponse(
            boolean success,
            String action,
            Long memoryId,
            String kind,
            String layer,
            String layerName,
            String groupName,
            String title,
            String message,
            List<Map<String, Object>> memories,
            boolean truncated,
            String errorCode,
            Map<String, Object> context,
            Boolean allowRead,
            Boolean allowWrite,
            String revision,
            String pendingId) {
        public ToolResponse(boolean success, String action, Long memoryId, String kind, String layer,
                            String layerName, String groupName, String title, String message,
                            List<Map<String, Object>> memories, boolean truncated, String errorCode) {
            this(success, action, memoryId, kind, layer, layerName, groupName, title, message, memories,
                    truncated, errorCode, null, null, null, null, null);
        }
    }
}
