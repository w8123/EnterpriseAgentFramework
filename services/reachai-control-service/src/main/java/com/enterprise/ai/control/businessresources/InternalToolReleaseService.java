package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.InputDefaultPolicy;
import com.enterprise.ai.common.capability.InternalToolContracts;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.capability.InputDefaultCatalog;
import org.springframework.beans.factory.annotation.Autowired;
import com.enterprise.ai.control.runtime.BusinessApplicationDirectory;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Project;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.mcp.infrastructure.runtime.CapabilityItemContractResolver;
import com.enterprise.ai.control.mcp.infrastructure.runtime.HttpApiItemContractResolver;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** Only the provider selects sources. Their schema, risk, operation name and version come from Capability. */
@Service
@RequiredArgsConstructor
public class InternalToolReleaseService implements InternalToolDirectory {
    static final int MAX_OPERATIONS = 5000;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final BusinessResourceDirectory projects;
    private final CapabilityItemContractResolver methods;
    private final HttpApiItemContractResolver apis;
    private final PlatformAuthAuditService audit;
    private final BusinessApplicationDirectory applications;
    private final CapabilityProxyClient capability;
    private InputDefaultCatalog inputDefaults;
    @Autowired @org.springframework.context.annotation.Lazy
    private com.enterprise.ai.control.runtime.BusinessWriteConditions conditions;

    @Autowired
    void setInputDefaults(InputDefaultCatalog inputDefaults) { this.inputDefaults = inputDefaults; }

    public record Selection(String sourceKind, String sourceRef) {}
    public record Change(Integer revision, Boolean enabled, Boolean pagesEnabled, List<Selection> operations,
                         Boolean allowProject, List<Application> applications, List<WriteGrant> writeGrants,
                         String reviewDigest) {
    }
    public record WriteSelection(String agentId, String sourceKind, String sourceRef, String candidateVersion,
                                 WritePolicy policy, Set<String> channels, WriteCondition condition) {
    }
    public record WriteGrant(String agentId, String agentVersion, String sourceKind, String sourceRef,
                             String name, String version, String candidateDigest, WritePolicy policy,
                             Set<String> channels,
                             @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                             WriteCondition condition) {
        private boolean candidate() {
            return candidateDigest != null && candidateDigest.matches("[a-f0-9]{64}")
                    && agentVersion != null && agentVersion.matches("[1-9][0-9]{0,18}")
                    && policy != null && validChannels(channels);
        }
    }
    private record ApprovedWrite(WriteGrant grant, int revision) {}
    public record Operation(String sourceKind, String sourceRef, String name, String riskLevel,
                            String version, boolean available,
                            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                            InputDefaultPolicy inputDefaults) {
        private Operation applicationContract() {
            return inputDefaults == null ? this : new Operation(sourceKind,sourceRef,name,riskLevel,version,available, null);
        }
    }
    public record View(long projectId, String projectCode, int revision, boolean enabled, boolean pagesEnabled,
                       boolean writeApprovalRequired, List<Operation> operations,
                       boolean allowProject, List<Application> applications, List<WriteGrant> writeGrants) {}
    public record Review(long projectId, String projectCode, int revision, List<Operation> operations, String reviewDigest) {}
    public record ReviewIssue(String sourceKind, String sourceRef, String code, String message) {}

    static final class ReviewBlocked extends ResponseStatusException {
        final int selectedCount;
        final List<ReviewIssue> issues;

        ReviewBlocked(int count, List<ReviewIssue> issues) {
            super(HttpStatus.UNPROCESSABLE_ENTITY, "所选 " + count + " 项操作中有 " + issues.size() + " 项无法开放，请逐项核对");
            this.selectedCount = count;
            this.issues = List.copyOf(issues);
        }
    }

    // Return only fixed messages and the submitted key, never another project's facts, schema or upstream errors.
    private enum Blocker {
        MISSING_OR_OUT_OF_SCOPE("本系统未找到该操作，请核对来源和接纳状态"),
        DISABLED("操作已停用，请核对启用状态"),
        CONTRACT_NOT_READY("来源或契约尚未就绪，请核对最新接纳版本"),
        SCHEMA_INVALID("参数契约无法解析，请核对参数定义"),
        UNSUPPORTED_CONTRACT("当前调用方式不支持此契约"),
        RISK_UNVERIFIED("无法核实操作风险，请核对读写声明"),
        IRREVERSIBLE_UNSUPPORTED("不可逆操作不能开放给内部应用"),
        RESERVED_NAME("操作名称与系统保留名称冲突"),
        NAME_CONFLICT("多个操作使用相同的工具名称，请核对来源后选择一个");

        final String message;
        Blocker(String message) { this.message = message; }

        static Blocker from(String code) {
            return switch (code) {
                case "INTERNAL_TOOL_PROJECT_MISMATCH", "MCP_CAPABILITY_TOOL_NOT_FOUND",
                        "MCP_HTTP_API_NOT_FOUND", "MCP_HTTP_API_INVALID_REF" -> MISSING_OR_OUT_OF_SCOPE;
                case "MCP_CAPABILITY_TOOL_DISABLED" -> DISABLED;
                case "MCP_CAPABILITY_SCHEMA_UNRESOLVABLE", "MCP_HTTP_API_SCHEMA_UNRESOLVABLE" -> SCHEMA_INVALID;
                case "MCP_CAPABILITY_RISK_UNRESOLVABLE", "MCP_TOOL_RISK_INVALID" -> RISK_UNVERIFIED;
                case "MCP_HTTP_API_CONTRACT_UNSUPPORTED" -> UNSUPPORTED_CONTRACT;
                default -> CONTRACT_NOT_READY;
            };
        }
    }

    private static final class UnavailableOperation extends ResponseStatusException {
        final Blocker blocker;
        UnavailableOperation(Blocker blocker) {
            super(HttpStatus.UNPROCESSABLE_ENTITY, blocker.message);
            this.blocker = blocker;
        }
    }

    private record Grant(Application application, int revision, int since) {
        Grant {
            if (application == null || since <= 0 || since > revision) {
                throw new IllegalArgumentException("invalid application grant interval");
            }
        }
    }
    private record Snapshot(boolean pagesEnabled, List<Operation> operations, Integer projectRevision, List<Grant> grants,
                            List<ApprovedWrite> writeGrants, Map<String, Integer> ownerPins, Map<String, Integer> sharedPins) {
        Snapshot {
            operations = List.copyOf(operations);
            ownerPins = Map.copyOf(ownerPins);
            sharedPins = Map.copyOf(sharedPins);
            grants = List.copyOf(grants);
            for (Operation operation : operations) {
                String key = key(operation);
                if (projectRevision != null && (requiredPin(ownerPins, key) > projectRevision)) throw conflict();
                if ("READ".equals(operation.riskLevel())) requiredPin(sharedPins, key);
            }
            writeGrants = writeGrants == null ? List.of() : writeGrants.stream()
                    .filter(w -> w != null && w.revision() > 0 && w.grant() != null && w.grant().candidate()).toList();
        }
        List<WriteGrant> writes() { return writeGrants.stream().map(ApprovedWrite::grant).toList(); }
        List<Application> applications() { return grants.stream().map(Grant::application).toList(); }
    }
    private static int requiredPin(Map<String, Integer> pins, String key) {
        Integer pin = pins.get(key);
        if (pin == null || pin <= 0) throw conflict();
        return pin;
    }

    private record Stored(long projectId, String projectCode, int revision, boolean enabled, Snapshot snapshot) {}
    private record Prepared(Project project, Stored previous, Snapshot snapshot, int revision, String reviewDigest) {}

    @Override
    public Optional<Release> active(String projectCode) {
        return granted(null, projectCode, null);
    }

    @Override
    public Optional<Release> active(Application app, String projectCode) {
        return app == null ? Optional.empty() : granted(app, projectCode, null);
    }

    @Override
    public Optional<Release> activeOperation(Application app, String projectCode, String operation) {
        if (operation == null || operation.isBlank()) return Optional.empty();
        return granted(app, projectCode, operation);
    }

    @Override
    public List<Source> sources(Application app) {
        applications.requireRecipient(app);
        var sources = db.query("""
                select project_id,project_code,revision,enabled,operations_json
                from control_internal_tool_release where enabled=1 order by project_code
                """, (rs,n) -> new Stored(rs.getLong(1),rs.getString(2),rs.getInt(3),
                rs.getBoolean(4),decode(rs.getString(5))));
        return sources.stream().filter(row -> row.snapshot().applications().contains(app))
                .map(row -> {
                    Project current = projects.project(row.projectCode(), false);
                    if (current.id() != row.projectId()) throw conflict();
                    return new Source(current.id(), current.code(), current.name());
                }).toList();
    }

    private Optional<Release> granted(Application app, String projectCode, String name) {
        if (projectCode == null || projectCode.isBlank()) return Optional.empty();
        return load(projectCode).filter(Stored::enabled).flatMap(row -> {
            var snapshot = row.snapshot();
            var recipient = app == null ? null : snapshot.grants().stream()
                    .filter(grant -> app.equals(grant.application())).findFirst().orElse(null);
            if (app != null && recipient == null) return Optional.empty();
            Integer revision = recipient == null ? snapshot.projectRevision() : Integer.valueOf(recipient.revision());
            if (revision == null || revision <= 0) return Optional.empty();
            var current = projects.project(projectCode, false);
            if (current.id() != row.projectId()) throw conflict();
            var tools = new ArrayList<McpToolProjection>();
            var selected = snapshot.operations().stream()
                    .filter(op -> name == null || name.equals(op.name()))
                    .filter(op -> app == null || "READ".equals(op.riskLevel())).toList();
            if (name != null && selected.size() != 1) return Optional.empty();
            var facts = resolveBatch(current, selected.stream().map(InternalToolReleaseService::selection).toList(), false);
            var pins = new HashMap<String,Integer>();
            for (Operation operation : selected) {
                var tool = facts.current(operation);
                if (tool == null || app != null && !"READ".equals(tool.riskLevel())) continue;
                String key = key(operation);
                int pin = recipient == null ? requiredPin(snapshot.ownerPins(), key)
                        : Math.max(recipient.since(), requiredPin(snapshot.sharedPins(), key));
                if (pin <= 0 || pin > revision) throw conflict();
                pins.put(key, pin);
                tools.add(app == null && operation.inputDefaults() != null
                        ? tool.withInputDefaults(operation.inputDefaults()) : tool);
            }
            return Optional.of(new Release(row.projectId(), row.projectCode(), revision,
                    app == null && snapshot.pagesEnabled(), List.copyOf(tools), Map.copyOf(pins)));
        });
    }

    public WriteGrant preview(PlatformAuthenticatedSession actor, String code, WriteSelection selection) {
        if (selection == null || applications.choices(actor).stream().noneMatch(choice -> "AGENT".equals(choice.kind())
                && choice.id().equals(selection.agentId()))) throw invalid("请选择可授权的 Agent");
        var project = projects.project(code, true);
        return writeGrant(project, selection);
    }

    public List<com.enterprise.ai.control.runtime.BusinessWriteConditions.MarketOption> marketOptions(
            PlatformAuthenticatedSession actor, String code, String agent, String version, String kind, String ref) {
        if (applications.choices(actor).stream().noneMatch(a -> "AGENT".equals(a.kind()) && a.id().equals(agent))
                || !applications.declaresWrite(agent,version,projects.project(code,true).code(),kind,ref))
            throw invalid("请选择声明了当前写操作的候选版本");
        applications.requireRecipient(new Application("AGENT",agent));
        return conditions.marketOptions(agent,version);
    }

    private WriteGrant writeGrant(Project project, WriteSelection selection) {
        if (selection.policy() == null || !validChannels(selection.channels()))
            throw invalid("请选择有效的授权入口和写入策略");
        String agentVersion = selection.candidateVersion();
        if (agentVersion == null || !agentVersion.matches("[1-9][0-9]{0,18}")
                || !applications.declaresWrite(selection.agentId(), agentVersion, project.code(),
                        selection.sourceKind(), selection.sourceRef())) throw invalid("请核对候选版本的写入声明与策略");
        var recipient = applications.requireRecipient(new Application("AGENT", selection.agentId()));
        if (recipient.get("projectId") != null) {
            if (!Set.of("PROJECT_EMBED").equals(selection.channels()) || project.code().equals(recipient.get("projectCode")))
                throw invalid("跨项目写授权请选择其他项目的 Agent 和所属项目助手入口");
        } else if (selection.channels().contains("PROJECT_EMBED")) {
            throw invalid("独立应用请选择个人入口或已授权宿主");
        }
        var digest = applications.writeGrantVersion(selection.agentId(), agentVersion);
        if (digest == null || !digest.matches("[a-f0-9]{64}")) throw invalid("候选版本不可用");
        var tool = resolve(project, new Selection(selection.sourceKind(), selection.sourceRef()));
        if (!writable(tool)) throw invalid("仅允许已核验的可审批写操作");
        if (selection.condition() != null && selection.policy() == WritePolicy.BLOCK)
            throw invalid("办理条件仅适用于声明写操作的候选版本");
        var condition = selection.condition() == null ? null
                : conditions.pin(selection.agentId(), agentVersion, tool, selection.condition());
        return new WriteGrant(selection.agentId(), agentVersion, selection.sourceKind(), selection.sourceRef(),
                tool.name(), version(tool), digest, selection.policy(),
                Set.copyOf(selection.channels()), condition);
    }

    private static boolean validChannels(Set<String> channels) {
        return channels != null && !channels.isEmpty() && channels.stream().allMatch(c ->
                c != null && Set.of("PERSONAL", "PROJECT_EMBED", "HOSTED_APP").contains(c));
    }

    private boolean writable(McpToolProjection tool) {
        return "WRITE".equals(tool.riskLevel()) && "WRITE".equals(tool.minimumRiskLevel());
    }

    @Override
    public List<Write> writes(String agentId, String agentVersion, String code) {
        return approvedWrites(agentId, agentVersion, code, null);
    }

    @Override
    public Optional<Write> selectedWrite(String agentId, String agentVersion, String code, String kind, String ref) {
        if (code == null || code.isBlank() || kind == null || ref == null) return Optional.empty();
        var matches = approvedWrites(agentId, agentVersion, code, new Selection(kind, ref));
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    private boolean currentCondition(WriteGrant grant, McpToolProjection tool) {
        try {
            return grant.condition().equals(
                    conditions.pin(grant.agentId(), grant.agentVersion(), tool, grant.condition()));
        } catch (ResponseStatusException stale) { return false; }
    }

    private List<Write> approvedWrites(String agentId, String agentVersion, String code, Selection selection) {
        if (agentId == null || agentVersion == null) return List.of();
        var rows = code == null ? db.query("""
                select project_id,project_code,revision,enabled,operations_json
                  from control_internal_tool_release where enabled=1 order by project_code
                """, (rs,n) -> new Stored(rs.getLong(1),rs.getString(2),rs.getInt(3),
                rs.getBoolean(4),decode(rs.getString(5)))) : load(code).filter(Stored::enabled).stream().toList();
        var available = new ArrayList<Write>();
        for (var row : rows) {
            var grants = row.snapshot().writeGrants().stream().filter(w -> agentId.equals(w.grant().agentId())
                    && agentVersion.equals(w.grant().agentVersion()))
                    .filter(w -> selection == null || selection.sourceKind().equals(w.grant().sourceKind())
                            && selection.sourceRef().equals(w.grant().sourceRef())).toList();
            if (grants.isEmpty()) continue;
            var project = projects.project(row.projectCode(), false);
            if (project.id() != row.projectId() || !row.projectCode().equals(project.code())) throw conflict();
            for (var entry : grants) {
                var g = entry.grant();
                if (g.policy() == WritePolicy.BLOCK) continue;
                if (!g.candidateDigest().equals(applications.writeGrantVersion(agentId, agentVersion))
                        || !applications.declaresWrite(agentId, agentVersion, project.code(), g.sourceKind(), g.sourceRef())) continue;
                var op = new Operation(g.sourceKind(), g.sourceRef(), g.name(), "WRITE", g.version(), true, null);
                resolveCurrent(project, op).filter(this::writable).filter(tool -> tool.name().equals(g.name()))
                        .filter(tool -> g.condition() == null || currentCondition(g, tool))
                        .ifPresent(tool -> available.add(new Write(project.id(), project.code(), entry.revision(),
                                g.version(), tool, g.candidateDigest(), g.policy(), g.channels(), g.condition())));
            }
        }
        return List.copyOf(available);
    }

    public View get(String code) {
        Project project = projects.project(code, false);
        var row = load(code).orElse(null);
        if (row == null) return new View(project.id(), code, 0, false, false, true, List.of(), false, List.of(), List.of());
        if (row.projectId() != project.id()) throw conflict();
        var operations = row.snapshot().operations();
        var facts = resolveBatch(project, operations.stream().map(InternalToolReleaseService::selection).toList(), false);
        var items = operations.stream().map(op -> new Operation(op.sourceKind(), op.sourceRef(),
                op.name(), op.riskLevel(), op.version(), facts.current(op) != null, op.inputDefaults())).toList();
        return new View(project.id(), code, row.revision(), row.enabled(), row.snapshot().pagesEnabled(), true, items,
                row.snapshot().projectRevision() != null, row.snapshot().applications(), row.snapshot().writes());
    }

    @Transactional(readOnly = true)
    public Review review(PlatformAuthenticatedSession actor, String code, Change command) {
        if (command == null || !Boolean.TRUE.equals(command.enabled()) || command.reviewDigest() != null
                || command.operations() == null || command.operations().isEmpty()) {
            throw invalid("请选择要核对的内部操作");
        }
        var prepared = prepare(actor, code, command, true);
        return new Review(prepared.project().id(), code, command.revision(), prepared.snapshot().operations(),
                prepared.reviewDigest());
    }

    private Prepared prepare(PlatformAuthenticatedSession actor, String code, Change command, boolean reviewing) {
        Project project = projects.project(code, true);
        if (command == null || command.revision() == null || command.revision() < 0 || command.enabled() == null
                || command.pagesEnabled() == null || command.operations() == null || command.operations().size() > MAX_OPERATIONS
                || command.allowProject() == null || command.applications() == null || command.applications().size() > 200
                || command.writeGrants() != null && command.writeGrants().size() > 200
                || command.enabled() && command.operations().isEmpty() && !command.pagesEnabled()
                && (command.writeGrants() == null || command.writeGrants().isEmpty())) {
            throw invalid("请提交完整授权范围，最多 " + MAX_OPERATIONS + " 个操作、200 个接收应用和 200 项独立写授权");
        }
        var previous = load(code).orElse(null);
        if (previous == null ? command.revision() != 0 : previous.projectId() != project.id()
                || previous.revision() != command.revision()) throw conflict();

        // Revocation must not depend on a currently reachable upstream operation.
        if (command.enabled() && command.writeGrants() == null && previous != null && !previous.snapshot().writeGrants().isEmpty()) {
            throw invalid("请刷新并逐项核对当前写授权");
        }
        List<Operation> operations;
        if (!command.enabled()) {
            operations = previous == null ? List.of() : previous.snapshot().operations();
        } else {
            var names = new HashSet<String>();
            var selected = new ArrayList<Operation>();
            var facts = resolveBatch(project, command.operations(), command.allowProject());
            if (reviewing) facts.requireReviewable(command.operations());
            for (Selection input : command.operations()) {
                var tool = facts.tools.get(input);
                if (tool == null) throw invalid("操作已停用、来源不属于本系统或契约待确认：" + input.sourceRef());
                if (!names.add(tool.name())) throw invalid("存在同名工具，请核对来源后选择一个：" + tool.name());
                InputDefaultPolicy defaults = null;
                if (command.allowProject() && "READ".equals(tool.riskLevel())
                        && "READ".equals(tool.minimumRiskLevel())) {
                    defaults = facts.defaults.get(input);
                    if (defaults != null && !tool.capabilityContractHash().equals(defaults.assetHash())) throw conflict();
                }
                selected.add(new Operation(input.sourceKind(), input.sourceRef(), tool.name(),
                        tool.riskLevel(), version(tool), true, defaults));
            }
            operations = List.copyOf(selected);
        }
        int revision = Math.addExact(command.revision(), 1);
        Snapshot next;
        if (command.enabled()) {
            next = authorize(actor, project, command, operations, previous, revision);
        } else {
            // Retain the existing read/project setup. Turning a system back on must never restore standalone writes.
            var old = previous == null ? null : previous.snapshot();
            next = old == null ? new Snapshot(false, List.of(), null, List.of(), List.of(), Map.of(), Map.of())
                    : new Snapshot(old.pagesEnabled(), old.operations(), old.projectRevision(), old.grants(), List.of(), old.ownerPins(), old.sharedPins());
        }
        // Disabling a release never needs the provider to be online. Write-only changes use
        // the existing, individually pinned candidate reviews, even with an empty catalog.
        String digest = command.enabled() && !operations.isEmpty() ? reviewDigest(actor, project, revision, next) : null;
        return new Prepared(project, previous, next, revision, digest);
    }

    private String reviewDigest(PlatformAuthenticatedSession actor, Project project, int revision, Snapshot next) {
        // This is an optimistic comparison, not an authorization token. Include the exact effective
        // defaults and recipients. Maps and channel sets must compare equally across Control instances.
        var writes = next.writes().stream().map(w -> new WriteGrant(w.agentId(), w.agentVersion(), w.sourceKind(),
                w.sourceRef(), w.name(), w.version(), w.candidateDigest(), w.policy(), new TreeSet<>(w.channels()),
                w.condition())).toList();
        try {
            byte[] bytes = json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsBytes(List.of(
                    actor.user().getId(), project.id(), project.code(), revision, next.projectRevision() != null,
                    next.pagesEnabled(), next.operations(), next.applications(), writes));
            return InternalServiceHmac.bodySha256Hex(bytes);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("无法核对内部工具授权", invalid);
        }
    }

    @Transactional
    public View replace(PlatformAuthenticatedSession actor, String code, Change command) {
        var prepared = prepare(actor, code, command, false);
        if (!Objects.equals(prepared.reviewDigest(), command.reviewDigest())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "操作版本、风险或授权范围已变化，请重新核对后再确认");
        }
        var project = prepared.project();
        var previous = prepared.previous();
        var next = prepared.snapshot();
        int revision = prepared.revision();
        boolean pages = next.pagesEnabled();
        var operations = next.operations();
        String snapshot = encode(next);
        if (previous == null) {
            try {
                db.update("""
                        insert into control_internal_tool_release
                        (project_id,project_code,revision,enabled,operations_json,updated_by,updated_at)
                        values (?,?,?,?,?,?,current_timestamp)
                        """, project.id(), code, revision, command.enabled(), snapshot, actor.user().getId());
            } catch (DuplicateKeyException race) {
                throw conflict();
            }
        } else if (db.update("""
                update control_internal_tool_release set revision=?,enabled=?,operations_json=?,
                updated_by=?,updated_at=current_timestamp where project_id=? and project_code=? and revision=?
                """, revision, command.enabled(), snapshot, actor.user().getId(), project.id(), code, command.revision()) != 1) {
            throw conflict();
        }
        audit.record(actor, "INTERNAL_TOOL_RELEASE", "PROJECT", code, Map.of(
                "projectId", project.id(), "revision", revision, "enabled", command.enabled(),
                "pagesEnabled", pages, "operations", operations, "allowProject", next.projectRevision() != null,
                "applications", next.applications(), "writeGrants", next.writes()));
        return new View(project.id(), code, revision, command.enabled(), pages, true, operations,
                next.projectRevision() != null, next.applications(), next.writes());
    }

    private Snapshot authorize(PlatformAuthenticatedSession actor, Project project, Change command, List<Operation> operations,
                               Stored previous, int revision) {
        var selected = new LinkedHashSet<>(command.applications());
        List<WriteGrant> writes = command.writeGrants() == null ? List.of() : command.writeGrants();
        if (selected.size() != command.applications().size() || selected.contains(null)
                || !command.allowProject() && (selected.isEmpty() && (writes.isEmpty() || !operations.isEmpty()) || command.pagesEnabled()
                    || operations.stream().anyMatch(op -> !"READ".equals(op.riskLevel())))
                || !selected.isEmpty() && operations.stream().noneMatch(op -> "READ".equals(op.riskLevel()))) {
            throw invalid("应用共享目录仅开放只读操作，Agent 写入请单独逐项授权");
        }
        // Removing a different application must not invalidate a surviving grant.
        boolean sameContract = previous != null && previous.enabled() && operations.equals(previous.snapshot().operations());
        Map<Application, Grant> existing = new HashMap<>();
        // Project employee defaults never participate in an independent application's contract or pins.
        boolean sameApplicationContract = sameContract || previous != null && previous.enabled()
                && operations.stream().map(Operation::applicationContract).toList().equals(
                        previous.snapshot().operations().stream().map(Operation::applicationContract).toList());
        var priorSnapshot = previous != null && previous.enabled() ? previous.snapshot() : null;
        if (priorSnapshot != null) priorSnapshot.grants().forEach(g -> existing.put(g.application(), g));
        var approved = new ArrayList<ApprovedWrite>();
        if (!selected.isEmpty() || !writes.isEmpty()) {
            var allowed = new HashSet<Application>();
            applications.choices(actor).forEach(choice -> allowed.add(new Application(choice.kind(), choice.id())));
            if (!allowed.containsAll(selected)) throw invalid("请仅选择当前可授权的应用");
            var prior = new HashMap<WriteGrant,Integer>();
            if (previous != null && previous.enabled()) previous.snapshot().writeGrants()
                    .forEach(w -> prior.put(w.grant(), w.revision()));
            var unique = new HashSet<List<String>>();
            for (var grant : writes) {
                if (grant == null || !grant.candidate() || grant.sourceKind() == null
                        || grant.sourceRef() == null || !allowed.contains(new Application("AGENT", grant.agentId())))
                    throw invalid("请选择可授权的 Agent 和操作");
                // A pending release may coexist with the live version of the same operation.
                if (!unique.add(List.of(grant.agentId(), grant.agentVersion(), grant.sourceKind(), grant.sourceRef())))
                    throw invalid("同一版本的写操作不能重复授权");
                var input = new WriteSelection(grant.agentId(), grant.sourceKind(), grant.sourceRef(),
                        grant.agentVersion(), grant.policy(), grant.channels(), grant.condition());
                if (!writeGrant(project, input).equals(grant))
                    throw invalid("应用版本、写操作或来源契约已变化，请重新核对");
                if (!prior.containsKey(grant) && grant.policy() != WritePolicy.BLOCK) {
                    var owner = applications.requireRecipient(new Application("AGENT", grant.agentId()));
                    if (grant.agentVersion().equals(Objects.toString(owner.get("activeConfigVersionId"), null)))
                        throw invalid("该版本已上线。可撤销原授权，新增或调整写授权请使用新候选版本");
                }
                approved.add(new ApprovedWrite(grant, prior.getOrDefault(grant, revision)));
            }
        }
        Integer projectRevision = null;
        if (command.allowProject()) {
            projectRevision = sameContract && previous.snapshot().projectRevision() != null
                    && previous.snapshot().pagesEnabled() == command.pagesEnabled()
                    ? previous.snapshot().projectRevision() : revision;
        }
        // Directory revisions still fence in-flight calls and approvals. Agent pins follow uninterrupted
        // grants per operation, so an unrelated addition cannot invalidate or widen a released Agent.
        var priorOps = new HashMap<String, Operation>();
        if (priorSnapshot != null) priorSnapshot.operations().forEach(op -> priorOps.put(key(op), op));
        var ownerPins = new HashMap<String, Integer>();
        var sharedPins = new HashMap<String, Integer>();
        for (var op : operations) {
            String key = key(op);
            var old = priorOps.get(key);
            if (command.allowProject()) {
                boolean retained = op.equals(old) && priorSnapshot.projectRevision() != null;
                ownerPins.put(key, retained ? requiredPin(priorSnapshot.ownerPins(), key) : revision);
            }
            if ("READ".equals(op.riskLevel())) {
                boolean retained = old != null && op.applicationContract().equals(old.applicationContract());
                sharedPins.put(key, retained ? requiredPin(priorSnapshot.sharedPins(), key) : revision);
            }
        }
        var grants = selected.stream().map(app -> {
            var old = existing.get(app);
            return new Grant(app, old != null && sameApplicationContract ? old.revision() : revision,
                    old == null ? revision : old.since());
        }).toList();
        return new Snapshot(command.pagesEnabled(), operations, projectRevision, grants, approved, ownerPins, sharedPins);
    }

    private static String key(Operation op) { return op.sourceKind() + ":" + op.sourceRef(); }
    private static Selection selection(Operation op) { return new Selection(op.sourceKind(), op.sourceRef()); }

    /** A write condition can depend on another project's read. Revoke that grant, never drop its guard. */
    void removeMethod(PlatformAuthenticatedSession actor, Project owner, String ref) {
        var rows = db.query("""
                select project_id,project_code,revision,enabled,operations_json from control_internal_tool_release
                where project_id=? or instr(operations_json,?)>0 order by project_id for update
                """, (rs,n) -> new Stored(rs.getLong(1),rs.getString(2),rs.getInt(3),
                rs.getBoolean(4),decode(rs.getString(5))), owner.id(), ref);
        String removed = "CAPABILITY:" + ref;
        for (Stored row : rows) {
            boolean local = owner.id() == row.projectId();
            if (local != owner.code().equals(row.projectCode())) throw conflict();
            Snapshot old = row.snapshot();
            var operations = old.operations().stream().filter(op -> !local || !removed.equals(key(op))).toList();
            var writes = old.writeGrants().stream().filter(w -> {
                WriteGrant grant = w.grant();
                if (local && "CAPABILITY".equals(grant.sourceKind()) && ref.equals(grant.sourceRef())) return false;
                WriteCondition guard = grant.condition();
                return guard == null || !dependsOn(guard.primary(), owner, removed) && !dependsOn(guard.subtract(), owner, removed);
            }).toList();
            boolean changed = operations.size() != old.operations().size();
            if (!changed && writes.size() == old.writeGrants().size()) continue;
            int revision = row.revision() + 1;
            var ownerPins = new HashMap<>(old.ownerPins());
            var sharedPins = new HashMap<>(old.sharedPins());
            if (changed) {
                ownerPins.remove(removed);
                sharedPins.remove(removed);
            }
            // Preserve uninterrupted per-operation grants while fencing previously fetched directories.
            var grants = !changed ? old.grants() : operations.stream().noneMatch(op -> "READ".equals(op.riskLevel()))
                    ? List.<Grant>of() : old.grants().stream().map(g -> new Grant(g.application(), revision, g.since())).toList();
            Integer projectRevision = old.projectRevision();
            if (changed && projectRevision != null) projectRevision = operations.isEmpty() && !old.pagesEnabled() ? null : revision;
            var next = new Snapshot(old.pagesEnabled(), operations, projectRevision, grants, writes, ownerPins, sharedPins);
            boolean enabled = row.enabled() && (old.pagesEnabled() || !operations.isEmpty() || !writes.isEmpty());
            if (db.update("""
                    update control_internal_tool_release set revision=?,enabled=?,operations_json=?,
                    updated_by=?,updated_at=current_timestamp where project_id=? and project_code=? and revision=?
                    """, revision, enabled, encode(next), actor.user().getId(), row.projectId(), row.projectCode(), row.revision()) != 1) {
                throw conflict();
            }
        }
    }

    private static boolean dependsOn(ConditionRead read, Project project, String key) {
        return read != null && project.code().equals(read.projectCode()) && key.equals(read.key());
    }

    private Optional<Stored> load(String code) {
        return db.query("""
                select project_id,project_code,revision,enabled,operations_json
                from control_internal_tool_release where project_code=?
                """, (rs,n) -> new Stored(rs.getLong(1),rs.getString(2),rs.getInt(3),
                rs.getBoolean(4),decode(rs.getString(5))),code).stream()
                .filter(row -> code.equals(row.projectCode()) && row.revision() > 0).findFirst();
    }

    private Optional<McpToolProjection> resolveCurrent(Project project, Operation operation) {
        try {
            var tool = resolve(project, new Selection(operation.sourceKind(), operation.sourceRef()));
            return operation.version().equals(version(tool)) ? Optional.of(tool) : Optional.empty();
        } catch (ResponseStatusException unavailable) {
            if (unavailable.getStatusCode().value() == 422) return Optional.empty();
            throw unavailable;
        }
    }

    private final class Facts {
        final Map<Selection, McpToolProjection> tools = new HashMap<>();
        final Map<Selection, InputDefaultPolicy> defaults = new HashMap<>();
        final Map<Selection, Blocker> blockers = new HashMap<>();

        void requireReviewable(List<Selection> selected) {
            var names = new HashMap<String,Integer>();
            for (var tool : tools.values()) names.merge(tool.name(), 1, Integer::sum);
            var issues = new ArrayList<ReviewIssue>();
            for (var input : selected) {
                var tool = tools.get(input);
                Blocker reason = tool == null ? blockers.getOrDefault(input, Blocker.CONTRACT_NOT_READY)
                        : names.get(tool.name()) > 1 ? Blocker.NAME_CONFLICT : null;
                if (reason != null) issues.add(new ReviewIssue(input.sourceKind(), input.sourceRef(),
                        reason.name(), reason.message));
            }
            if (!issues.isEmpty()) throw new ReviewBlocked(selected.size(), issues);
        }

        McpToolProjection current(Operation op) {
            var tool = tools.get(selection(op));
            return tool != null && op.name().equals(tool.name()) && op.riskLevel().equals(tool.riskLevel())
                    && op.version().equals(version(tool)) ? tool : null;
        }
    }

    private Facts resolveBatch(Project project, List<Selection> selected, boolean includeDefaults) {
        var result = new Facts();
        var unique = new HashSet<Selection>();
        for (var input : selected) {
            if (input == null || !unique.add(input)) throw invalid("请选择有效且不重复的操作");
            validate(input);
        }
        for (int offset = 0; offset < selected.size(); offset += InternalToolContracts.BATCH_SIZE) {
            var page = selected.subList(offset, Math.min(selected.size(), offset + InternalToolContracts.BATCH_SIZE));
            InternalToolContracts.Result batch = null;
            // Keep the single-item lookup for execution and small mixed selections. Never retry a failed
            // batch as thousands of synchronous calls, or trust a stale directory when the owner is down.
            if (selected.size() > 2) {
                var request = new InternalToolContracts.Request(project.id(), project.code(),
                        page.stream().filter(s -> "CAPABILITY".equals(s.sourceKind())).map(Selection::sourceRef).toList(),
                        page.stream().filter(s -> "HTTP_API".equals(s.sourceKind())).map(Selection::sourceRef).toList(),
                        includeDefaults);
                try {
                    batch = capability.internalToolContracts(request);
                } catch (feign.FeignException unavailable) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂时无法批量核对内部操作契约", unavailable);
                }
                if (batch == null || batch.projectId() != project.id() || !project.code().equals(batch.projectCode())
                        || batch.methods() == null || batch.apis() == null || batch.enabledDefaults() == null) throw conflict();
                for (var policy : batch.enabledDefaults()) {
                    var input = new Selection(policy.sourceKind(), policy.sourceRef());
                    if (!includeDefaults || !project.code().equals(policy.projectCode()) || !page.contains(input)
                            || policy.fields() == null || policy.enabledOnly() == null
                            || result.defaults.put(input, policy.enabledOnly()) != null) throw conflict();
                }
            }
            for (var input : page) {
                McpToolProjection tool;
                try {
                    tool = resolve(project, input, batch);
                } catch (ResponseStatusException unavailable) {
                    if (unavailable.getStatusCode().value() != 422) throw unavailable;
                    if (unavailable instanceof UnavailableOperation blocked) result.blockers.put(input, blocked.blocker);
                    continue;
                }
                result.tools.put(input, tool);
                if (batch == null && includeDefaults && inputDefaults != null && "READ".equals(tool.riskLevel())) {
                    var policy = inputDefaults.fetch(project.code(), input.sourceKind(), input.sourceRef(), null).enabledOnly();
                    if (policy != null) result.defaults.put(input, policy);
                }
            }
        }
        return result;
    }

    private static void validate(Selection input) {
        var ref = input.sourceRef();
        if (input.sourceKind() == null || ref == null || ref.isBlank() || ref.length() > 512
                || !ref.equals(ref.trim()) || ref.contains("/") || ref.contains("?") || ref.contains("#")) {
            throw invalid("业务操作标识无效");
        }
        if (!"CAPABILITY".equals(input.sourceKind()) && !"HTTP_API".equals(input.sourceKind()))
            throw invalid("只支持业务方法和系统 HTTP API");
    }

    private McpToolProjection resolve(Project project, Selection input) {
        validate(input);
        return resolve(project, input, null);
    }

    private McpToolProjection resolve(Project project, Selection input, InternalToolContracts.Result batch) {
        var ref = input.sourceRef();
        McpToolProjection tool;
        try {
            tool = switch (input.sourceKind()) {
                case "CAPABILITY" -> batch == null ? methods.resolve(ref, project.id(), project.code())
                        : methods.project(ref, project.id(), project.code(), batch.methods().get(ref));
                case "HTTP_API" -> batch == null ? apis.resolve(ref, project.id(), project.code())
                        : apis.project(ref, project.id(), project.code(), batch.apis().get(ref));
                default -> throw invalid("只支持业务方法和系统 HTTP API");
            };
        } catch (McpDomainException unsupported) {
            throw new UnavailableOperation(Blocker.from(unsupported.code()));
        }
        if (tool == null || !input.sourceKind().equals(tool.sourceKind().name()) || !ref.equals(tool.sourceRef()))
            throw new UnavailableOperation(Blocker.MISSING_OR_OUT_OF_SCOPE);
        if (!tool.hasTrustedRiskContract()) throw new UnavailableOperation(Blocker.RISK_UNVERIFIED);
        if ("IRREVERSIBLE".equals(tool.riskLevel())) throw new UnavailableOperation(Blocker.IRREVERSIBLE_UNSUPPORTED);
        if (!("READ".equals(tool.riskLevel()) || "WRITE".equals(tool.riskLevel())))
            throw new UnavailableOperation(Blocker.RISK_UNVERIFIED);
        if (tool.name().startsWith("reachai_")) throw new UnavailableOperation(Blocker.RESERVED_NAME);
        if (tool.capabilityContractHash() == null || !tool.capabilityContractHash().matches("[a-f0-9]{64}"))
            throw new UnavailableOperation(Blocker.CONTRACT_NOT_READY);
        return tool;
    }

    private String version(McpToolProjection tool) {
        return InternalServiceHmac.bodySha256Hex(encode(tool).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("无法固定内部工具契约", invalid); }
    }

    private Snapshot decode(String value) {
        try { return json.readValue(value, Snapshot.class); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("内部工具授权记录无效", invalid); }
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "系统或内部工具授权已变化，请刷新确认");
    }

    private static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, reason);
    }
}
