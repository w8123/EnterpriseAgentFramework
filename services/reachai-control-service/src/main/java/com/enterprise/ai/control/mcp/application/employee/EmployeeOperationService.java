package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.control.memory.PersonalInputDefaultApplier;
import com.enterprise.ai.control.memory.PersonalInputDefaultService;
import com.enterprise.ai.common.capability.InputDefaultPolicy;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.mcp.application.port.AiToolConnectionRepository;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity.Target;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.control.mcp.application.port.McpCallAuditRepository;
import com.enterprise.ai.control.mcp.application.port.McpEmployeeAccessRepository;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.application.port.McpRuntimeExecutionGateway;
import com.enterprise.ai.control.mcp.application.port.McpWriteApprovalRepository;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService.McpToolCallResult;
import com.enterprise.ai.control.mcp.application.schema.McpDottedArgumentShape;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnection.ConnectedSystem;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnection;
import com.enterprise.ai.control.mcp.domain.employee.AiToolConnectionStatus;
import com.enterprise.ai.control.mcp.domain.employee.AiToolKind;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
import com.enterprise.ai.control.mcp.domain.employee.McpWriteApproval;
import com.enterprise.ai.control.mcp.domain.employee.McpWriteApprovalStatus;
import com.enterprise.ai.control.mcp.domain.publication.McpPublication;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationRevision;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationStatus;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService.APPROVAL_STATUS_TOOL;

/** Shared employee ACL, approval, execution and audit. Each channel supplies its own current grant. */
@Service
public class EmployeeOperationService implements PersonalInputDefaultService.AuthorizedInputs {
    static final Duration APPROVAL_TTL = Duration.ofHours(24);
    static final int MAX_OPEN_APPROVALS_PER_EMPLOYEE = 20;
    private static final int RESULT_JSON_LIMIT = 16_000;

    private final AiToolConnectionRepository connectionRepository;
    private final McpEmployeeAccessRepository accessRepository;
    private final McpPublicationRepository publicationRepository;
    private final BusinessUserSyncService businessUserSyncService;
    private final ControlToolAclDecisionService aclDecisionService;
    private final McpRuntimeExecutionGateway executionGateway;
    private final McpCallAuditRepository callAuditRepository;
    private final McpWriteApprovalRepository approvalRepository;
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalMapper;
    private final ObjectReader approvalArgumentsReader;
    private final InternalToolDirectory internal;
    private PersonalInputDefaultApplier inputDefaults;

    @org.springframework.beans.factory.annotation.Autowired
    void setInputDefaults(PersonalInputDefaultApplier inputDefaults) { this.inputDefaults = inputDefaults; }

    public EmployeeOperationService(AiToolConnectionRepository connectionRepository,
                                      McpEmployeeAccessRepository accessRepository,
                                      McpPublicationRepository publicationRepository,
                                      BusinessUserSyncService businessUserSyncService,
                                      ControlToolAclDecisionService aclDecisionService,
                                      McpRuntimeExecutionGateway executionGateway,
                                      McpCallAuditRepository callAuditRepository,
                                      McpWriteApprovalRepository approvalRepository,
                                      ObjectMapper objectMapper,
                                      InternalToolDirectory internal) {
        this.internal = internal;
        this.connectionRepository = connectionRepository;
        this.accessRepository = accessRepository;
        this.publicationRepository = publicationRepository;
        this.businessUserSyncService = businessUserSyncService;
        this.aclDecisionService = aclDecisionService;
        this.executionGateway = executionGateway;
        this.callAuditRepository = callAuditRepository;
        this.approvalRepository = approvalRepository;
        this.objectMapper = objectMapper;
        this.canonicalMapper = objectMapper.copy().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
        this.approvalArgumentsReader = objectMapper.readerFor(new TypeReference<Map<String, Object>>() {})
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    // A project+revision identifies an internal grant. The shared approval and connection tables
    // reserve zero for "no MCP publication"; MCP publication IDs are always strictly positive.
    static final long NO_PUBLICATION = 0L;

    public record Access(Long projectId, String projectCode, String label, boolean writeApprovalRequired,
                         long publicationId, Application application,
                         @com.fasterxml.jackson.annotation.JsonIgnore Map<String,Integer> pinRevisions) {
        public Access(Long projectId, String projectCode, String label, boolean writeApprovalRequired,
                      long publicationId, Application application) {
            this(projectId, projectCode, label, writeApprovalRequired, publicationId, application, Map.of());
        }
        public Access(Long projectId, String projectCode, String label, boolean writeApprovalRequired, long publicationId) {
            this(projectId, projectCode, label, writeApprovalRequired, publicationId, null);
        }
    }

    public record Revision(Long id, int revisionNo, List<McpToolProjection> tools) {}
    public record SystemSession(Access access, Revision revision, BusinessSystemAccount account, boolean pagesEnabled) {}
    public record AssistantDirectory(Access access, Long revisionId, List<McpToolProjection> tools, boolean pagesEnabled) {}

    public Optional<AssistantDirectory> applicationDirectory(Application app, long projectId, String project) {
        return applicationDirectory(app, projectId, project, null);
    }

    private Optional<AssistantDirectory> applicationDirectory(Application app, long projectId, String project, String name) {
        if (app == null) return Optional.empty();
        var release = name == null ? internal.active(app, project) : internal.activeOperation(app, project, name);
        return release.filter(r -> r.projectId() == projectId && r.revision() > 0
                && project.equals(r.projectCode()) && projectId > 0)
                .map(r -> new AssistantDirectory(new Access(projectId, project, project, true, NO_PUBLICATION, app, r.pinRevisions()),
                        (long) r.revision(), r.tools().stream().filter(t -> t.hasTrustedRiskContract()
                        && "READ".equals(t.riskLevel()) && "READ".equals(t.minimumRiskLevel())
                        && ("CAPABILITY".equals(t.sourceKind().name()) || "HTTP_API".equals(t.sourceKind().name()))
                        && !EmployeeMemoryTools.handles(t.name())).toList(), false));
    }

    public Optional<EmployeeSession> applicationSession(Application app, long projectId, String project,
                                                        Target target, boolean preview) {
        return applicationSession(app, projectId, project, target, preview, null);
    }

    Optional<EmployeeSession> applicationSession(Application app, long projectId, String project,
                                                 Target target, boolean preview, String name) {
        if (target == null || !project.equals(target.account().appId())) return Optional.empty();
        return applicationDirectory(app, projectId, project, name).map(directory -> {
            var account = target.account();
            var connection = preview
                    ? new AiToolConnection(null, target.tenant(), target.businessUserId(), project, account.externalUserId(),
                    null, AiToolKind.ASSISTANT, "preview", AiToolConnectionStatus.ACTIVE, null, null, null,
                    List.of(new ConnectedSystem(project, NO_PUBLICATION)))
                    : assistantConnection(target.tenant(), target.businessUserId(), project, account);
            var systems = List.of(new SystemSession(directory.access(), new Revision(directory.revisionId(),
                    Math.toIntExact(directory.revisionId()), directory.tools()), account, false));
            return new EmployeeSession(connection, systems, exposedNames(systems));
        });
    }

    public Optional<AssistantDirectory> assistantDirectory(String project) {
        return assistantDirectory(project, null);
    }

    private Optional<AssistantDirectory> assistantDirectory(String project, String name) {
        var release = name == null ? internal.active(project) : internal.activeOperation(null, project, name);
        return release
                .filter(r -> r.projectId() > 0 && r.revision() > 0 && r.projectCode().equals(project))
                .map(r -> new AssistantDirectory(new Access(r.projectId(), project, project, true, NO_PUBLICATION, null, r.pinRevisions()),
                        (long) r.revision(), r.tools().stream()
                        .filter(t -> t.hasTrustedRiskContract() && !irreversible(t) && !EmployeeMemoryTools.handles(t.name()))
                        .toList(), r.pagesEnabled()));
    }

    /**
     * Why {@link #assistantSession} found nothing, said the way an admin can act on it; null when a
     * session would open. Used where an admin chose the account, such as a system's evaluation account.
     */
    public String assistantSessionProblem(String tenantId, String projectCode, String externalUserId) {
        if (projectCode == null || projectCode.isBlank() || externalUserId == null || externalUserId.isBlank()) {
            return "缺少业务系统或账号";
        }
        String tenant = tenantId == null || tenantId.isBlank() ? "default" : tenantId.trim().toLowerCase(Locale.ROOT);
        String system = projectCode.trim();
        if (internal.active(system).isEmpty()) {
            return "业务系统 " + system + " 还没有授权内部应用使用业务能力。";
        }
        if (businessUserSyncService.activeBusinessUserId(tenant, system, externalUserId.trim()).isEmpty()) {
            return "账号 " + externalUserId.trim() + "（租户 " + tenant + "）还没有同步到 ReachAI："
                    + "请用这个账号登录业务系统，打开一次页面里的 AI 助手，ReachAI 就会认识它。"
                    + "也请确认填的是业务系统里的用户编号和租户编号。";
        }
        return null;
    }

    /** An employee preview never issues credentials or writes to the connection ledger. */
    public Optional<EmployeeSession> previewAssistant(String project, String externalUserId) {
        return openAssistant("default", project, externalUserId, true);
    }

    /** A management read must not issue an assistant connection or expose unauthorized schemas. */
    @Override
    public List<InputDefaultPolicy> permittedDefaultTools(String tenant, String project, String user) {
        return openAssistant(tenant, project, user, true).stream()
                .flatMap(session -> session.exposed().values().stream())
                .filter(t -> eligible(t) && allowed(t.system(), t.tool()))
                .map(t -> t.tool().inputDefaults()).toList();
    }

    private static boolean eligible(ExposedTool target) {
        var tool = target.tool();
        var p = tool.inputDefaults();
        return p != null && p.revision() > 0 && p.fields() != null && !p.fields().isEmpty()
                && tool.hasTrustedRiskContract() && "READ".equals(tool.riskLevel()) && !needsApproval(target)
                && "READ".equals(tool.minimumRiskLevel()) && target.system().access().projectCode().equals(p.projectCode())
                && tool.sourceKind().name().equals(p.sourceKind()) && tool.sourceRef().equals(p.sourceRef())
                && java.util.Set.of("CAPABILITY","HTTP_API").contains(p.sourceKind())
                && p.assetHash() != null && p.assetHash().equals(tool.capabilityContractHash());
    }

    public Optional<EmployeeSession> assistantSession(String tenantId, String projectCode, String externalUserId) {
        return openAssistant(tenantId, projectCode, externalUserId, false);
    }

    private Optional<EmployeeSession> openAssistant(String tenantId, String projectCode, String externalUserId, boolean preview) {
        return openAssistant(tenantId, projectCode, externalUserId, preview, null);
    }

    Optional<EmployeeSession> openAssistant(String tenantId, String projectCode, String externalUserId, boolean preview, String name) {
        if (projectCode == null || projectCode.isBlank() || externalUserId == null || externalUserId.isBlank()) {
            return Optional.empty();
        }
        String tenant = tenantId == null || tenantId.isBlank() ? "default" : tenantId.trim().toLowerCase(Locale.ROOT);
        String system = projectCode.trim();
        String account = externalUserId.trim();
        var directory = assistantDirectory(system, name);
        if (directory.isEmpty()) return Optional.empty();
        var owner = businessUserSyncService.activeBusinessUserId(tenant, system, account);
        if (owner.isEmpty()) return Optional.empty();
        return internalSystem(directory.get(), tenant, owner.get(), account).map(session -> {
            var connection = preview
                    ? new AiToolConnection(null, tenant, owner.get(), system, account, null,
                    AiToolKind.ASSISTANT, "preview", AiToolConnectionStatus.ACTIVE, null, null, null,
                    List.of(new ConnectedSystem(system, NO_PUBLICATION)))
                    : assistantConnection(tenant, owner.get(), system, session.account());
            var systems = List.of(session);
            return new EmployeeSession(connection, systems, exposedNames(systems));
        });
    }

    private Optional<SystemSession> internalSystem(AssistantDirectory directory, String tenant,
                                                    Long owner, String account) {
        String project = directory.access().projectCode();
        return businessUserSyncService.activeAccount(tenant, owner, project)
                .filter(a -> account.equals(a.externalUserId()) && project.equals(a.appId()))
                .map(a -> new SystemSession(directory.access(), new Revision(directory.revisionId(),
                        Math.toIntExact(directory.revisionId()), directory.tools()), a, directory.pagesEnabled()));
    }

    private AiToolConnection assistantConnection(String tenant, Long owner, String system, BusinessSystemAccount account) {
        var now = LocalDateTime.now();
        var targets = List.of(new ConnectedSystem(system, NO_PUBLICATION));
        java.util.function.Supplier<Optional<AiToolConnection>> existing = () ->
                connectionRepository.findByOwner(tenant, owner).stream()
                .filter(found -> found.toolKind() == AiToolKind.ASSISTANT && found.usable(now)
                        && found.ownedBy(tenant, owner) && system.equals(found.appId())
                        && account.externalUserId().equals(found.externalUserId()) && targets.equals(found.systems()))
                .findFirst();
        var connection = existing.get().orElseGet(() -> {
            // A private per-account ledger row associates approvals with their origin. No bearer key exists.
            String key = AiToolConnectionService.sha256Hex("internal-assistant:" + tenant + "\n" + owner + "\n"
                    + system + "\n" + account.externalUserId());
            try {
                return connectionRepository.create(new AiToolConnection(null, tenant, owner, system,
                        account.externalUserId(), account.userName(), AiToolKind.ASSISTANT, "assistant",
                        AiToolConnectionStatus.ACTIVE, null, null, now, targets), key);
            } catch (org.springframework.dao.DataIntegrityViolationException race) {
                return existing.get().orElseThrow(() -> race);
            }
        });
        connectionRepository.touchLastUsed(connection.id(), now);
        return connection;
    }

    List<Map<String, Object>> assistantTools(EmployeeSession session) {
        return session.connection().toolKind() == AiToolKind.ASSISTANT && session.systems().size() == 1
                ? businessTools(session) : List.of();
    }

    EmployeeCallResult callTool(EmployeeSession session, String name, Map<String, Object> arguments) {
        return callTool(session,name,arguments,null);
    }

    EmployeeCallResult callTool(EmployeeSession session, String name, Map<String, Object> arguments,
                                PersonalInputDefaultApplier.Context defaults) {
        ExposedTool target = session.exposed().get(name);
        if (session.connection().toolKind() != AiToolKind.ASSISTANT || target == null
                || target.system().access().publicationId() != NO_PUBLICATION) {
            throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "操作不在内部授权范围内");
        }
        return callExposed(session, name, target, arguments, defaults);
    }

    List<Map<String, Object>> businessTools(EmployeeSession session) {
        // Resolve per system, preserving the published aliases even if another system's homonym is denied.
        Map<String, Map<String, String>> grants = new HashMap<>();
        for (var system : session.systems()) {
            var targets = session.exposed().values().stream()
                    .filter(target -> target.system() == system)
                    .map(t -> new ControlToolAclDecisionService.Target("TOOL", t.tool().sourceRef())).distinct().toList();
            if (!targets.isEmpty()) {
                grants.put(system.access().projectCode(), aclDecisionService.decideAll(system.account().roles(),
                        system.access().projectId(), system.access().projectCode(), targets));
            }
        }
        List<Map<String, Object>> tools = new ArrayList<>();
        boolean statusAvailable = exposesApprovalStatus(session);
        for (Map.Entry<String, ExposedTool> entry : session.exposed().entrySet()) {
            ExposedTool target = entry.getValue();
            var decisions = grants.getOrDefault(target.system().access().projectCode(), Map.of());
            if (!ControlToolAclDecisionService.DECISION_ALLOW.equals(decisions.get(target.tool().sourceRef()))) continue;
            boolean approval = needsApproval(target);
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("name", entry.getKey());
            String description = firstText(target.tool().description(), entry.getKey());
            if (session.systems().size() > 1) {
                description = "【" + target.system().access().label() + "】" + description;
            }
            if (approval) {
                description += "（写操作，调用后提交审批。通过后才会以员工身份执行。"
                        + (statusAvailable ? "用 " + APPROVAL_STATUS_TOOL + " 查询结果。" : "")
                        + "待审批时请勿重复提交。）";
            } else if (!"READ".equals(riskLevel(target.tool()))) {
                description += "（写操作，调用后可直接执行。请先核对目标和用户明确授权的内容。）";
            }
            view.put("description", description);
            view.put("inputSchema", schema(target.tool().inputSchemaJson()));
            Map<String, Object> annotations = new LinkedHashMap<>();
            annotations.put("riskLevel", riskLevel(target.tool()));
            annotations.put("sourceKind", target.tool().sourceKind().name());
            annotations.put("businessSystem", target.system().access().label());
            // MCP clients may discard non-standard annotation fields during schema parsing.
            annotations.put("readOnlyHint", "READ".equals(riskLevel(target.tool())));
            if (approval) {
                annotations.put("requiresApproval", true);
            }
            view.put("annotations", annotations);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("reachai/riskLevel", riskLevel(target.tool()));
            metadata.put("reachai/sourceKind", target.tool().sourceKind().name());
            metadata.put("reachai/businessSystem", target.system().access().label());
            metadata.put("reachai/requiresApproval", approval);
            view.put("_meta", metadata);
            tools.add(view);
        }
        return tools;
    }

    static boolean exposesApprovalStatus(EmployeeSession session) {
        return session.connection().toolKind() != AiToolKind.ASSISTANT
                && !session.exposed().containsKey(APPROVAL_STATUS_TOOL);
    }

    EmployeeCallResult callExposed(EmployeeSession session, String name, ExposedTool target,
                                            Map<String, Object> arguments) {
        return callExposed(session, name, target, arguments, null);
    }

    EmployeeCallResult callExposed(EmployeeSession session, String name, ExposedTool target,
                                   Map<String,Object> arguments, PersonalInputDefaultApplier.Context context) {
        if (!target.tool().hasTrustedRiskContract()) {
            throw new McpDomainException("MCP_TOOL_RISK_REPUBLICATION_REQUIRED",
                    "MCP 服务的风险契约需要重新发布后才能调用");
        }
        SystemSession system = target.system();
        if (!allowed(system, target.tool())) throw new McpDomainException("MCP_TOOL_ACL_DENIED",
                "你在" + system.access().label() + "没有使用这个能力的权限");
        if (context != null && context.trusted() && inputDefaults != null && eligible(target)
                && system.access().application() == null
                && system.access().publicationId() == NO_PUBLICATION && session.connection().toolKind() == AiToolKind.ASSISTANT
                && system.access().projectCode().equals(session.connection().appId())
                && system.account().externalUserId().equals(session.connection().externalUserId())) {
            String project = system.access().projectCode();
            var owner = PersonalMemoryPrincipal.business(session.connection().tenantId(), system.account().externalUserId(), project);
            PersonalInputDefaultApplier.Applied applied;
            try {
                applied = inputDefaults.apply(owner,project,target.tool().inputDefaults(),context,arguments);
            } catch (PersonalInputDefaultApplier.ReconfirmationRequired stale) {
                throw new McpDomainException("INPUT_DEFAULT_RECONFIRM","尚未查询，请确认本次条件或重新设置个人默认值");
            }
            var result = invokeGranted(session,name,target,applied.arguments());
            return new EmployeeCallResult(result.result(),result.system(),null,null,applied.labels());
        }
        return invokeGranted(session, name, target, arguments);
    }

    EmployeeCallResult invokeGranted(EmployeeSession session, String name, ExposedTool target,
                                              Map<String, Object> arguments) {
        SystemSession system = target.system();
        if (system.access().application() != null && !"READ".equals(riskLevel(target.tool()))) {
            throw new McpDomainException("BUSINESS_READ_ONLY", "独立应用只允许已核验的只读业务操作");
        }
        // Prepare once so approval freezes the exact shape that direct execution would receive.
        Map<String, Object> prepared = McpDottedArgumentShape.unflatten(
                arguments == null ? Map.of() : arguments, schema(target.tool().inputSchemaJson()));
        if (needsApproval(target)) {
            return new EmployeeCallResult(submitForApproval(session, name, target, prepared), system);
        }
        return new EmployeeCallResult(execute(session.connection(), system, target.tool(), prepared), system);
    }

    /**
     * Runs an approved request as the employee, after checking again that the connection, the
     * employee's account, the call permission and the tool contract are what they were.
     */
    public ApprovedExecution executeApproved(McpWriteApproval approval) {
        LocalDateTime now = LocalDateTime.now();
        Optional<AiToolConnection> connection = connectionRepository.findById(approval.connectionId())
                .filter(found -> found.usable(now));
        if (connection.isEmpty()) {
            return ApprovedExecution.refused("MCP_APPROVAL_CONNECTION_INACTIVE",
                    "员工的 AI 工具连接已断开或过期");
        }
        if (!hasActiveOrigin(connection.get())) {
            return ApprovedExecution.refused("MCP_APPROVAL_CONNECTION_INACTIVE",
                    "创建连接的业务身份已停用或变更");
        }
        var current = connection.get();
        boolean assistant = current.toolKind() == AiToolKind.ASSISTANT;
        var requested = new ConnectedSystem(approval.projectCode(), approval.publicationId());
        if (!current.ownedBy(approval.tenantId(), approval.businessUserId())
                || !current.toolKind().name().equals(approval.toolKind())
                || !current.systems().contains(requested)) {
            return ApprovedExecution.refused("MCP_APPROVAL_SYSTEM_UNAVAILABLE", "审批来源或业务身份已变更");
        }
        Optional<SystemSession> system;
        if (assistant) {
            if (approval.publicationId() != NO_PUBLICATION || !current.appId().equals(approval.projectCode())
                    || !current.externalUserId().equals(approval.externalUserId())) {
                return ApprovedExecution.refused("MCP_APPROVAL_SYSTEM_UNAVAILABLE", "内部授权来源已变更");
            }
            system = assistantDirectory(current.appId(), approval.toolName()).flatMap(directory -> internalSystem(directory,
                    current.tenantId(), current.businessUserId(), current.externalUserId()));
        } else {
            system = usableSystem(current, requested);
        }
        if (system.isEmpty() || system.get().access().publicationId() != approval.publicationId()
                || !Objects.equals(system.get().access().projectId(), approval.projectId())
                || !system.get().account().externalUserId().equals(approval.externalUserId())) {
            return ApprovedExecution.refused("MCP_APPROVAL_SYSTEM_UNAVAILABLE",
                    "员工在" + firstText(approval.systemName(), approval.projectCode()) + "已不可用（账号停用或系统授权已变更）");
        }
        Optional<McpToolProjection> tool = system.get().revision().tools().stream()
                .filter(candidate -> candidate.hasTrustedRiskContract() && !irreversible(candidate)
                        && candidate.sourceKind().name().equals(approval.sourceKind())
                        && candidate.sourceRef().equals(approval.sourceRef())
                        && Objects.equals(candidate.workflowVersionId(), approval.workflowVersionId())
                        && Objects.equals(candidate.capabilityContractHash(), approval.capabilityContractHash()))
                .findFirst();
        if (tool.isEmpty() || system.get().revision().revisionNo() != approval.revisionNo()) {
            return ApprovedExecution.refused("MCP_APPROVAL_TOOL_CHANGED", "这个能力已下线或合同已变化，请让员工重新提交");
        }
        String decision = aclDecisionService.decide(system.get().account().roles(), system.get().access().projectId(),
                system.get().access().projectCode(), "TOOL", tool.get().sourceRef());
        if (!ControlToolAclDecisionService.DECISION_ALLOW.equals(decision)) {
            return ApprovedExecution.refused("MCP_APPROVAL_ACL_DENIED", "员工现在没有使用这个能力的权限");
        }
        var verified = verifiedArguments(approval);
        if (verified.isEmpty()) {
            return ApprovedExecution.refused("MCP_APPROVAL_ARGUMENTS_INVALID",
                    "审批单的冻结参数缺失或校验失败，未执行，请让员工重新提交");
        }
        Map<String, Object> arguments = verified.get();
        try {
            // Approval freezes the already folded request. Never reshape it during replay.
            if (!McpDottedArgumentShape.unflatten(arguments, schema(tool.get().inputSchemaJson())).equals(arguments)) {
                return ApprovedExecution.refused("MCP_APPROVAL_ARGUMENTS_INVALID", "审批参数与当前能力的输入结构不一致，请重新提交");
            }
        } catch (McpDomainException invalid) {
            return ApprovedExecution.refused("MCP_APPROVAL_ARGUMENTS_INVALID", "审批参数或能力的输入结构无效，请重新提交");
        }
        long startedAt = System.nanoTime();
        McpToolCallResult result = execute(connection.get(), system.get(), tool.get(), arguments);
        audit(new EmployeeAuditRequest(new EmployeeSession(connection.get(), List.of(system.get()), Map.of()),
                system.get(), "approval/execute", approval.toolName(), result.success(),
                (System.nanoTime() - startedAt) / 1_000_000L,
                result.success() ? null : "RUNTIME",
                bounded(toJson(Map.of("approvalId", approval.id(), "arguments", arguments)), RESULT_JSON_LIMIT),
                bounded(toJson(result.output()), RESULT_JSON_LIMIT),
                result.errorCode(), result.traceId(), result.runId(), null));
        return new ApprovedExecution(result.success(), result.output(), result.errorCode(), null,
                result.runId(), result.traceId());
    }

    boolean allowed(SystemSession system, McpToolProjection tool) {
        return ControlToolAclDecisionService.DECISION_ALLOW.equals(aclDecisionService.decide(
                system.account().roles(), system.access().projectId(), system.access().projectCode(), "TOOL", tool.sourceRef()));
    }

    private McpToolCallResult submitForApproval(EmployeeSession session, String exposedName, ExposedTool target,
                                                Map<String, Object> frozen) {
        AiToolConnection connection = session.connection();
        SystemSession system = target.system();
        LocalDateTime now = LocalDateTime.now();
        String argumentsJson = canonicalJson(frozen);
        String argumentsHash = AiToolConnectionService.sha256Hex(argumentsJson);
        Optional<McpWriteApproval> duplicate = approvalRepository.findOpenDuplicate(
                connection.id(), exposedName, argumentsHash, now);
        McpToolProjection tool = target.tool();
        if (duplicate.filter(row -> connection.ownedBy(row.tenantId(), row.businessUserId())
                && row.publicationId() == system.access().publicationId()
                && row.revisionNo() == system.revision().revisionNo()
                && connection.toolKind().name().equals(row.toolKind())
                && system.account().externalUserId().equals(row.externalUserId())
                && Objects.equals(row.projectId(), system.access().projectId())
                && row.projectCode().equals(system.access().projectCode()) && row.sourceKind().equals(tool.sourceKind().name())
                && row.sourceRef().equals(tool.sourceRef()) && Objects.equals(row.workflowVersionId(), tool.workflowVersionId())
                && Objects.equals(row.capabilityContractHash(), tool.capabilityContractHash())).isPresent()) {
            return pendingResult(duplicate.get(), true, exposesApprovalStatus(session));
        }
        if (approvalRepository.countOpenByOwner(connection.tenantId(), connection.businessUserId(), now)
                >= MAX_OPEN_APPROVALS_PER_EMPLOYEE) {
            return refusal("MCP_APPROVAL_TOO_MANY_PENDING",
                    "你已有 " + MAX_OPEN_APPROVALS_PER_EMPLOYEE + " 张写操作在等待审批，请等处理后再提交");
        }
        McpWriteApproval created = approvalRepository.create(new McpWriteApproval(null,
                connection.tenantId(), connection.id(), connection.businessUserId(),
                system.account().externalUserId(),
                firstText(system.account().userName(), connection.userName()),
                connection.toolKind().name(), system.access().projectId(), system.access().projectCode(),
                system.access().label(), system.access().publicationId(), system.revision().revisionNo(),
                exposedName, bounded(tool.description(), 1000), tool.sourceKind().name(), tool.sourceRef(),
                tool.workflowVersionId(), tool.capabilityContractHash(), riskLevel(tool),
                argumentsJson, argumentsHash, McpWriteApprovalStatus.PENDING,
                null, null, null, null, null, null, null, null,
                now.plus(APPROVAL_TTL), now));
        return pendingResult(created, false, exposesApprovalStatus(session));
    }

    private McpToolCallResult pendingResult(McpWriteApproval approval, boolean duplicate, boolean statusAvailable) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("approvalId", approval.id());
        output.put("approvalStatus", McpWriteApprovalStatus.PENDING.name());
        output.put("message", (duplicate ? "相同的操作已在等待审批，没有重复提交。" : "这个操作需要审批，已提交。")
                + "审批单 #" + approval.id() + "，审批人在 ReachAI「写操作审批」通过后会以你的身份执行。"
                + (statusAvailable ? "稍后可调用 " + APPROVAL_STATUS_TOOL + "（approvalId=" + approval.id() + "）查询结果。" : "")
                + "请勿重复提交。");
        output.put("expiresAt", String.valueOf(approval.expiresAt()));
        return new McpToolCallResult(true, output, null, null, null);
    }

    McpToolCallResult approvalStatus(EmployeeSession session, Map<String, Object> arguments) {
        AiToolConnection connection = session.connection();
        LocalDateTime now = LocalDateTime.now();
        Object rawId = arguments == null ? null : arguments.get("approvalId");
        if (rawId != null && !String.valueOf(rawId).isBlank()) {
            long id;
            try {
                id = Long.parseLong(String.valueOf(rawId).trim());
            } catch (NumberFormatException invalid) {
                return refusal("MCP_APPROVAL_ID_INVALID", "approvalId 应为审批单号（数字）");
            }
            Optional<McpWriteApproval> approval = approvalRepository.findById(id)
                    .filter(found -> visibleApproval(session, found));
            return approval.map(found -> new McpToolCallResult(true, employeeView(found, now), null, null, null))
                    .orElseGet(() -> refusal("MCP_APPROVAL_NOT_FOUND", "没有找到你提交的审批单 #" + id));
        }
        List<Map<String, Object>> recent = approvalRepository
                .findByOwner(connection.tenantId(), connection.businessUserId(), 10)
                .stream().filter(approval -> visibleApproval(session, approval))
                .map(approval -> employeeView(approval, now)).toList();
        return new McpToolCallResult(true, Map.of("approvals", recent), null, null, null);
    }

    /** A personal MCP key cannot read results submitted by the assistant or another connection. */
    private static boolean visibleApproval(EmployeeSession session, McpWriteApproval approval) {
        var key = session.connection();
        return key.toolKind() != AiToolKind.ASSISTANT && key.ownedBy(approval.tenantId(), approval.businessUserId())
                && key.id() == approval.connectionId() && key.toolKind().name().equals(approval.toolKind())
                && session.systems().stream().anyMatch(system ->
                system.access().publicationId() == approval.publicationId()
                        && system.access().projectCode().equals(approval.projectCode())
                        && system.account().externalUserId().equals(approval.externalUserId()));
    }

    /** A tool-level failure the AI tool can read and explain to the employee. */
    private static McpToolCallResult refusal(String code, String message) {
        return new McpToolCallResult(false, Map.of("message", message), null, null, code);
    }

    /** What the employee (and their AI tool) may see of one request. */
    public Map<String, Object> employeeView(McpWriteApproval approval, LocalDateTime now) {
        McpWriteApprovalStatus state = approval.visibleState(now);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("approvalId", approval.id());
        view.put("approvalStatus", state.name());
        view.put("tool", approval.toolName());
        view.put("businessSystem", firstText(approval.systemName(), approval.projectCode()));
        view.put("submittedAt", String.valueOf(approval.createdAt()));
        view.put("message", switch (state) {
            case PENDING -> "等待审批";
            case EXECUTING -> "审批已通过，正在执行";
            case SUCCEEDED -> "审批已通过，已执行成功";
            case FAILED -> "审批已通过，但执行失败";
            case REJECTED -> "审批被驳回";
            case EXPIRED -> "超过 24 小时没人处理，已过期；需要的话请重新提交";
        });
        if (approval.decidedAt() != null) {
            view.put("decidedAt", String.valueOf(approval.decidedAt()));
        }
        if (approval.decisionComment() != null && !approval.decisionComment().isBlank()) {
            view.put("comment", approval.decisionComment());
        }
        if (approval.resultJson() != null && !approval.resultJson().isBlank()) {
            view.put("result", parseAny(approval.resultJson()));
        }
        if (approval.errorCode() != null) {
            view.put("errorCode", approval.errorCode());
        }
        return view;
    }

    private McpToolCallResult execute(AiToolConnection connection, SystemSession system, McpToolProjection tool,
                                      Map<String, Object> arguments) {
        McpRuntimeExecutionGateway.ExecutionOutcome outcome;
        try {
            outcome = executionGateway.executeAsEmployee(new McpRuntimeExecutionGateway.EmployeeToolExecutionCommand(
                    tool.sourceKind().name(),
                    tool.sourceRef(),
                    tool.workflowVersionId(),
                    tool.name(),
                    arguments,
                    connection.id(),
                    connection.toolKind().name(),
                    system.account().externalUserId(),
                    system.access().projectId(),
                    system.access().projectCode(),
                    connection.tenantId(),
                    system.access().publicationId(),
                    system.revision().revisionNo(),
                    tool.capabilityContractHash(),
                    system.account().roles(), system.access().application() != null));
        } catch (RuntimeException boundaryFailure) {
            outcome = new McpRuntimeExecutionGateway.ExecutionOutcome(
                    false, "MCP_RUNTIME_EXECUTION_BOUNDARY_FAILED", Map.of(),
                    null, null, "MCP_RUNTIME_EXECUTION_BOUNDARY_FAILED");
        }
        return new McpToolCallResult(outcome.success(), outcome.output(),
                outcome.runId(), outcome.traceId(),
                outcome.success() ? null
                        : (outcome.errorCode() == null ? "MCP_TOOL_EXECUTION_FAILED" : outcome.errorCode()));
    }

    /** Append-only audit entry; the employee and AI tool are recorded alongside the system. */
    public void audit(EmployeeAuditRequest request) {
        AiToolConnection connection = request.session() == null ? null : request.session().connection();
        SystemSession system = request.system();
        Long projectId = system != null ? system.access().projectId() : request.overrideProjectId();
        String projectCode = system != null ? system.access().projectCode() : request.overrideProjectCode();
        callAuditRepository.append(new McpCallAuditRepository.Entry(
                "OUTBOUND",
                system == null || system.access().publicationId() == NO_PUBLICATION ? null : system.access().publicationId(),
                null,
                connection == null ? null : bounded(connection.userName(), 128),
                bounded(request.method() == null ? "unknown" : request.method(), 64),
                bounded(request.toolName(), 128),
                projectId,
                bounded(projectCode, 96),
                null,
                connection == null ? null : bounded(connection.tenantId(), 96),
                request.success(),
                request.latencyMs(),
                bounded(request.errorCategory(), 32),
                request.requestBody(),
                request.responseBody(),
                bounded(request.errorMessage(), 2000),
                bounded(request.traceId(), 64),
                bounded(request.runId(), 64),
                bounded(request.remoteIp(), 64),
                LocalDateTime.now(),
                connection == null ? null : connection.id(),
                system == null ? (connection == null ? null : bounded(connection.externalUserId(), 128))
                        : bounded(system.account().externalUserId(), 128),
                connection == null ? null : connection.toolKind().name()));
    }

    Optional<SystemSession> usableSystem(AiToolConnection connection, ConnectedSystem system) {
        if (connection.toolKind() == AiToolKind.ASSISTANT) return Optional.empty();
        Optional<McpEmployeeAccess> access = accessRepository.findByProjectCode(system.projectCode())
                .filter(McpEmployeeAccess::enabled)
                .filter(a -> system.projectCode().equals(a.projectCode()) && system.publicationId() == a.publicationId());
        if (access.isEmpty()) {
            return Optional.empty();
        }
        Optional<McpPublication> publication = publicationRepository.findById(access.get().publicationId())
                .filter(found -> found.state() == McpPublicationStatus.PUBLISHED && found.currentRevisionId() != null);
        if (publication.isEmpty()) {
            return Optional.empty();
        }
        Optional<McpPublicationRevision> revision = publicationRepository.findRevision(
                publication.get().id(), publication.get().currentRevisionId());
        Optional<BusinessSystemAccount> account = businessUserSyncService.activeAccount(
                connection.tenantId(), connection.businessUserId(), system.projectCode());
        if (revision.isEmpty() || account.isEmpty() || !system.projectCode().equals(account.get().appId())
                || revision.get().publicationId() != system.publicationId()
                || !Objects.equals(publication.get().currentRevisionId(), revision.get().id())) {
            return Optional.empty();
        }
        var grant = access.get();
        var snapshot = revision.get();
        return Optional.of(new SystemSession(new Access(grant.projectId(), grant.projectCode(), grant.label(),
                grant.writeApprovalRequired(), grant.publicationId()), new Revision(snapshot.id(),
                snapshot.revisionNo(), snapshot.tools()), account.get(), false));
    }

    boolean hasActiveOrigin(AiToolConnection connection) {
        return businessUserSyncService.hasActiveOrigin(connection.tenantId(), connection.businessUserId(),
                connection.appId(), connection.externalUserId());
    }

    /** Tool names stay as published unless two systems share one; then both get the system prefix. */
    static Map<String, ExposedTool> exposedNames(List<SystemSession> systems) {
        Map<String, Integer> counts = new HashMap<>();
        for (SystemSession system : systems) {
            for (McpToolProjection tool : system.revision().tools()) {
                if (tool.hasTrustedRiskContract() && !irreversible(tool)) {
                    counts.merge(tool.name(), 1, Integer::sum);
                }
            }
        }
        Map<String, ExposedTool> exposed = new LinkedHashMap<>();
        for (SystemSession system : systems) {
            for (McpToolProjection tool : system.revision().tools()) {
                if (!tool.hasTrustedRiskContract() || irreversible(tool)) {
                    continue;
                }
                String name = counts.get(tool.name()) > 1
                        ? prefix(system.access().projectCode()) + "__" + tool.name()
                        : tool.name();
                exposed.put(name, new ExposedTool(tool, system));
            }
        }
        return exposed;
    }

    private static String prefix(String projectCode) {
        return projectCode.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    static boolean needsApproval(ExposedTool target) {
        return target.system().access().writeApprovalRequired() && !"READ".equals(riskLevel(target.tool()));
    }

    private static String riskLevel(McpToolProjection tool) {
        return tool.riskLevel() == null || tool.riskLevel().isBlank()
                ? "WRITE" : tool.riskLevel().trim().toUpperCase(Locale.ROOT);
    }

    private String canonicalJson(Map<String, Object> arguments) {
        try {
            return canonicalMapper.writeValueAsString(arguments);
        } catch (Exception invalid) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "tools/call arguments cannot be stored");
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception invalid) {
            return "{}";
        }
    }

    /** Execution output as stored on the approval; oversized output keeps a truncation note instead. */
    public String resultJson(Map<String, Object> output) {
        String json = toJson(output);
        return json.length() <= RESULT_JSON_LIMIT ? json
                : toJson(Map.of("truncated", true, "preview", json.substring(0, RESULT_JSON_LIMIT - 200)));
    }

    /** Verify the exact frozen text before decoding. A valid empty object is distinct from missing data. */
    Optional<Map<String, Object>> verifiedArguments(McpWriteApproval approval) {
        String json = approval.argumentsJson();
        if (json == null || json.isBlank() || !AiToolConnectionService.sha256Hex(json).equals(approval.argumentsHash())) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(approvalArgumentsReader.readValue(json));
        } catch (JsonProcessingException invalid) {
            return Optional.empty();
        }
    }

    private Object parseAny(String json) {
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception invalid) {
            return json;
        }
    }

    private static String firstText(String preferred, String fallback) {
        return preferred == null || preferred.isBlank() ? fallback : preferred;
    }

    private static boolean irreversible(McpToolProjection tool) {
        return "IRREVERSIBLE".equalsIgnoreCase(tool.riskLevel() == null ? "" : tool.riskLevel());
    }

    private JsonNode schema(String inputSchemaJson) {
        try {
            var schema = inputSchemaJson == null ? null : objectMapper.readTree(inputSchemaJson);
            if (schema == null || !schema.isObject()) {
                throw new McpDomainException("MCP_PUBLICATION_REVISION_INVALID", "the frozen tool schema is invalid");
            }
            return McpDottedArgumentShape.nest(schema);
        } catch (McpDomainException invalid) {
            throw invalid;
        } catch (Exception invalid) {
            throw new McpDomainException("MCP_PUBLICATION_REVISION_INVALID", "the frozen tool schema is invalid");
        }
    }

    private static String bounded(String value, int maximumLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maximumLength ? trimmed : trimmed.substring(0, maximumLength);
    }

    public record ExposedTool(McpToolProjection tool, SystemSession system) {
    }

    public record EmployeeSession(AiToolConnection connection, List<SystemSession> systems,
                                  Map<String, ExposedTool> exposed) {
    }

    public record EmployeeCallResult(McpToolCallResult result, SystemSession system,
                                     Long overrideProjectId, String overrideProjectCode, List<String> appliedDefaults) {
        public EmployeeCallResult(McpToolCallResult result, SystemSession system,
                                  Long overrideProjectId, String overrideProjectCode) {
            this(result,system,overrideProjectId,overrideProjectCode,List.of());
        }
        public EmployeeCallResult(McpToolCallResult result, SystemSession system) {
            this(result, system, null, null);
        }
    }

    /** How an approved request ended; {@code refusal} explains a re-check that stopped it before running. */
    public record ApprovedExecution(boolean success, Map<String, Object> output, String errorCode, String refusal,
                                    String runId, String traceId) {
        static ApprovedExecution refused(String code, String reason) {
            return new ApprovedExecution(false, Map.of(), code, reason, null, null);
        }
    }

    public record EmployeeAuditRequest(EmployeeSession session, SystemSession system, String method,
                                       String toolName, boolean success, Long latencyMs,
                                       String errorCategory, String requestBody, String responseBody,
                                       String errorMessage, String traceId, String runId, String remoteIp,
                                       Long overrideProjectId, String overrideProjectCode) {
        public EmployeeAuditRequest(EmployeeSession session, SystemSession system, String method,
                                    String toolName, boolean success, Long latencyMs,
                                    String errorCategory, String requestBody, String responseBody,
                                    String errorMessage, String traceId, String runId, String remoteIp) {
            this(session, system, method, toolName, success, latencyMs, errorCategory,
                    requestBody, responseBody, errorMessage, traceId, runId, remoteIp, null, null);
        }
    }
}
