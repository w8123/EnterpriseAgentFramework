package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort;
import com.enterprise.ai.common.agent.BusinessWriteContract.MarketCondition;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService.Caller;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService.PersonalContext;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.ConditionRead;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.WriteCondition;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.enterprise.ai.control.runtime.BusinessWriteService.Entry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.*;

/** A restricted numeric assertion, not an expression language or a general-purpose query endpoint. */
@Service
@RequiredArgsConstructor
public class BusinessWriteConditions {
    private final RuntimeProxyClient runtime;
    private final EmployeeOperationService employees;
    private final AssistantCapabilityService reads;
    private final AgentBusinessPublication publication;
    private final PersonalBusinessIdentity identities;
    private final HostedAgentAccessPort hosted;
    private final ControlToolAclDecisionService acl;
    private final BusinessWriteGateway gateway;
    private final BusinessApplicationDirectory applications;
    private final AgentCapabilityModulePort modules;
    private final ObjectMapper json;

    private record Sources(JsonNode settings, List<AgentBusinessSystem> linked) {}
    private record Source(long projectId, AgentCapabilityScope scope, McpToolProjection tool, String version,
                          String revision, boolean owner) {}
    private sealed interface Result { BigDecimal value(); }
    private record Observation(long id, String project, String source, String version, String tenant, long account, String external,
                               List<String> roles, BigDecimal value, Map<String,Object> unchanged) implements Result {}
    private record MarketResult(long connection, String version, BigDecimal value) implements Result {}
    public record MarketOption(String connectionId, String operationId, String revision) {}

    /** IDs only, from the selected version. Runtime independently verifies the preset and response contract on pin. */
    public List<MarketOption> marketOptions(String agent, String version) {
        try {
            var tools = configuration(agent,version,false).path("marketTools");
            if (tools.isMissingNode()) return List.of();
            if (!tools.isArray() || tools.size() > 16) throw invalid();
            var result = new ArrayList<MarketOption>();
            var ids = new HashSet<String>();
            for (var tool : tools) {
                for (var key : List.of("connectionId","operationId","connectionRevision")) {
                    var id = tool.path(key);
                    if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() < 1) throw invalid();
                }
                var connection = tool.path("connectionId").asText();
                if (!ids.add(connection) || tool.size() != 4
                        || !tool.path("sourceRevision").asText().matches("[0-9a-f]{64}")) throw invalid();
                result.add(new MarketOption(connection,tool.path("operationId").asText(),tool.path("connectionRevision").asText()));
            }
            return List.copyOf(result);
        } catch (java.io.IOException | RuntimeException invalid) { throw invalid(); }
    }

    /** Called for target-project review and again on save. A grant never authorizes reads on its own. */
    public WriteCondition pin(String agent, String version, McpToolProjection write, WriteCondition condition) {
        try {
            var app = new Application("AGENT", agent);
            var systems = systems(agent, version, false);
            var schema = json.readTree(write.inputSchemaJson());
            if (!Set.of("integer","number").contains(fieldType(schema, condition.writePath()))) throw invalid();
            return new WriteCondition(condition.writePath(), pin(app, version, systems, schema, condition.primary()),
                    condition.subtract() == null ? null : pin(app, version, systems, schema, condition.subtract()));
        } catch (Exception invalid) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "请核对候选版本的只读来源、参数映射和数值字段。市场来源必须是已绑定的固定请求");
        }
    }

    private ConditionRead pin(Application app, String version, Sources systems, JsonNode schema,
                              ConditionRead read) throws java.io.IOException {
        if ("MARKET_API".equals(read.sourceKind())) {
            var evidence = gateway.pinMarket(market(app.id(),version,read,false));
            if (evidence == null || !evidence.matches("[0-9a-f]{64}")
                    || read.version() != null && !read.version().equals(evidence)) throw invalid();
            return new ConditionRead("",read.sourceKind(),read.sourceRef(),Map.of(),read.resultPath(),List.of(),evidence);
        }
        var source = source(app, systems, read, false);
        var input = json.readTree(source.tool().inputSchemaJson());
        path(read.resultPath());
        var unchanged = read.unchangedPaths() == null ? List.<String>of() : List.copyOf(read.unchangedPaths());
        if (unchanged.size() > 8 || new HashSet<>(unchanged).size() != unchanged.size()
                || read.bindings() == null || read.bindings().size() > 8
                || !"object".equals(input.path("type").asText())) throw invalid();
        unchanged.forEach(BusinessWriteConditions::path);
        for (var field : read.bindings().entrySet()) {
            var type = fieldType(input, field.getKey());
            var from = fieldType(schema, field.getValue());
            if (!type.equals(from) && !("number".equals(type) && "integer".equals(from))) throw invalid();
        }
        for (var required : input.path("required"))
            if (read.bindings().keySet().stream().noneMatch(k -> path(k)[0].equals(required.asText()))) throw invalid();
        return new ConditionRead(read.projectCode(),read.sourceKind(),read.sourceRef(),Map.copyOf(read.bindings()),
                read.resultPath(),unchanged,source.version());
    }

    /** Return evidence only to the encrypted plan's fingerprint. Never send source results to another project. */
    Object verify(long user, String agent, String version, Entry entry, WriteCondition condition, Map<String,Object> args) {
        List<Result> observations;
        BigDecimal requested;
        try {
            var app = new Application("AGENT",agent);
            var systems = systems(agent,version,true);
            requested = number(value(args,condition.writePath()));
            var first = observe(user, app, version, entry, systems, condition.primary(), args);
            observations = condition.subtract() == null ? List.of(first) : List.of(first,
                    observe(user,app,version,entry,systems,condition.subtract(),args));
            // Another query may have taken a long time. Recheck both employee identities before accepting the evidence.
            for (var result : observations) {
                if (!(result instanceof Observation observed)) continue;
                var identity = identities.resolve(user,observed.project());
                var current = identity.target();
                if (identity.problem() != null || current == null || observed.account() != current.businessUserId()
                        || !observed.tenant().equals(current.tenant()) || !observed.project().equals(current.account().appId())
                        || !observed.external().equals(current.account().externalUserId())
                        || !observed.roles().equals(current.account().roles().stream().sorted().toList())
                        || !ControlToolAclDecisionService.DECISION_ALLOW.equals(acl.decide(current.account().roles(),
                                observed.id(),observed.project(),"TOOL",observed.source()))) throw invalid();
            }
        } catch (Exception unavailable) {
            // Do not expose the other project's data or treat a failed query as a zero result.
            throw invalid();
        }
        var required = observations.get(0).value();
        if (observations.size() == 2) required = required.subtract(observations.get(1).value());
        if (required.signum() <= 0) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "核对结果不大于零，无需办理，未派发本步");
        if (required.compareTo(requested) != 0) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "业务条件与填写的数值不一致，请重新查询并核对，未派发本步");
        return observations;
    }

    private MarketCondition market(String agent, String version, ConditionRead read, boolean live) {
        path(read.resultPath());
        if (!"".equals(read.projectCode()) || read.sourceRef() == null || !read.sourceRef().matches("[1-9][0-9]{0,18}")
                || read.bindings() == null || !read.bindings().isEmpty() || read.unchangedPaths() == null
                || !read.unchangedPaths().isEmpty() || live && read.version() == null) throw invalid();
        return new MarketCondition(agent,version,Long.parseLong(read.sourceRef()),read.resultPath(),live ? read.version() : null);
    }

    private Result observe(long user, Application app, String version, Entry entry, Sources systems,
                                ConditionRead read, Map<String,Object> args) {
        if ("MARKET_API".equals(read.sourceKind())) {
            var command = market(app.id(),version,read,true);
            var evidence = gateway.readMarket(user,command);
            if (!command.expectedVersion().equals(evidence.version())) throw invalid();
            return new MarketResult(command.connectionId(),evidence.version(),number(evidence.value()));
        }
        var project = read.projectCode();
        var selected = source(app, systems, read, true);
        if (selected.owner() && (entry == null || !"PROJECT_EMBED".equals(entry.channel())
                || entry.user() != user || !app.id().equals(entry.agentId()) || !version.equals(entry.version())
                || !project.equals(entry.projectCode()))) throw invalid();
        if (entry != null) {
            if ("HOSTED_APP".equals(entry.channel())) {
                hosted.requireConditionRead(entry.projectCode(),app.id(),version,user,entry.sessionId(),project);
            } else if (!"PROJECT_EMBED".equals(entry.channel()) || !selected.owner() && project.equalsIgnoreCase(entry.projectCode())) {
                throw invalid();
            }
        }
        var resolution = identities.resolve(user, project);
        var target = resolution.target();
        if (resolution.problem() != null || target == null || !project.equals(target.account().appId())) throw invalid();
        if (selected.owner() && (applications.projectEmployee(app,version,project,entry.sessionId(),target.tenant(),
                target.account().externalUserId()) != user || !ControlToolAclDecisionService.DECISION_ALLOW.equals(
                acl.decide(target.account().roles(),selected.projectId(),project,"TOOL",read.sourceRef())))) throw invalid();
        var input = new TreeMap<String,Object>();
        read.bindings().forEach((field, from) -> put(input, path(field), value(args,from)));
        // Even a changed alias cannot redirect this call. Employee policy also checks this exact version at invocation.
        var scope = selected.scope().withPins(Map.of(read.key(),List.of(read.version()))).execution();
        var caller = new Caller(target.tenant(), project, target.account().externalUserId(), true, scope,
                selected.revision(),new PersonalContext(app,version,user,selected.projectId(),target));
        var reply = selected.owner() ? reads.callOwnerCondition(caller,selected.tool().name(),input)
                : reads.call(caller,selected.tool().name(),input);
        if (selected.owner() && applications.projectEmployee(app,version,project,entry.sessionId(),target.tenant(),
                target.account().externalUserId()) != user) throw invalid();
        if (!reply.success() || reply.approvalPending() || !"READ".equals(reply.riskLevel())
                || !read.sourceKind().equals(reply.sourceKind()) || !read.sourceRef().equals(reply.sourceRef()))
            throw invalid();
        var unchanged = new TreeMap<String,Object>();
        for (var field : read.unchangedPaths()) unchanged.put(field,value(reply.output(),field));
        return new Observation(selected.projectId(),project,read.sourceRef(),read.version(),target.tenant(),target.businessUserId(),
                target.account().externalUserId(),target.account().roles().stream().sorted().toList(),
                number(value(reply.output(),read.resultPath())),unchanged);
    }

    private Source source(Application app, Sources systems, ConditionRead read, boolean live) {
        if (!("CAPABILITY".equals(read.sourceKind()) || "HTTP_API".equals(read.sourceKind()))) throw invalid();
        var system = systems.linked().stream().filter(s -> s.projectCode().equals(read.projectCode())).findFirst().orElse(null);
        var project = read.projectCode();
        long id;
        AgentCapabilityScope scope;
        EmployeeOperationService.AssistantDirectory directory;
        if (system == null) {
            var agent = applications.requireRecipient(app);
            var settings = systems.settings();
            if (!project.equals(agent.get("projectCode")) || !(agent.get("projectId") instanceof Number number)
                    || number.longValue() <= 0 || !AgentBusinessSystem.ownerEnabled(settings)
                    || settings.has("interfaces") && !settings.path("interfaces").booleanValue()) throw invalid();
            id = number.longValue();
            scope = AgentCapabilityScope.selection(settings,project);
            directory = employees.assistantDirectory(project).orElseThrow();
            if (directory.access().application() != null || !project.equals(directory.access().projectCode())
                    || !Objects.equals(id,directory.access().projectId()) || directory.revisionId() <= 0) throw invalid();
            if (!live && scope.pins() == null) {
                var index = scope.usesModules() ? modules.index(id,project,false,scope.modules().keySet())
                        : AgentCapabilityModulePort.Index.empty();
                if (!index.complete() || !scope.permits(project,read.key(),true,index.groupsFor(read.sourceRef()).keySet()))
                    throw invalid();
            }
        } else {
            id = system.projectId();
            scope = system.scope();
            if (!live && scope.pins() == null) scope = publication.pin(app, system).scope();
            directory = employees.applicationDirectory(app,id,project).orElseThrow();
        }
        var matches = directory.tools().stream().filter(t -> t.sourceKind().name().equals(read.sourceKind())
                && t.sourceRef().equals(read.sourceRef()) && t.hasTrustedRiskContract()
                && "READ".equals(t.riskLevel()) && "READ".equals(t.minimumRiskLevel())).toList();
        if (matches.size() != 1) throw invalid();
        var tool = matches.get(0);
        var version = reads.version(directory.access(),directory.revisionId(),tool);
        if (version == null || (live || system != null || scope.pins() != null)
                && (scope.pins() == null || !List.of(version).equals(scope.pins().get(read.key())))
                || (live || read.version() != null) && !version.equals(read.version())) throw invalid();
        return new Source(id,scope,tool,version,directory.revisionId().toString(),system == null);
    }

    private Sources systems(String agent, String version, boolean live) throws java.io.IOException {
        var settings = configuration(agent,version,live).path("businessDiscovery");
        return new Sources(settings,AgentBusinessSystem.read(settings));
    }

    private JsonNode configuration(String agent, String version, boolean live) throws java.io.IOException {
        var reply = runtime.agentVersion(agent,Long.parseLong(version));
        if (!reply.getStatusCode().is2xxSuccessful() || !(reply.getBody() instanceof Map<?,?> row)
                || !agent.equals(row.get("agentId")) || !version.equals(String.valueOf(row.get("id")))
                || !("ACTIVE".equals(row.get("status")) || !live && "DRAFT".equals(row.get("status")))
                || !(row.get("configJson") instanceof String raw)) throw invalid();
        var config = json.readTree(raw);
        AgentBusinessSystem.requireSourceVersion(config.path("businessDiscovery"));
        return config;
    }

    private static String[] path(String field) {
        if (field == null || field.length() > 160
                || !field.matches("[A-Za-z][A-Za-z0-9_]{0,63}(\\.[A-Za-z][A-Za-z0-9_]{0,63}){0,4}")) throw invalid();
        var keys = field.split("\\.");
        for (var key : keys) {
            var normalized = key.toLowerCase(Locale.ROOT).replace("_","");
            if (Set.of("constructor","prototype","headers","header","cookie","url","host","uri","method","authorization",
                    "tenantid","projectid","projectcode","platformuserid","externaluserid","employeeroles","usertrusted",
                    "identity","roles","credentialref","identitysource","executionid","approverid").contains(normalized)
                    || normalized.matches(".*(password|token|secret|apikey|credential).*")) throw invalid();
        }
        return keys;
    }

    private static String fieldType(JsonNode schema, String field) {
        for (var key : path(field)) {
            if (!"object".equals(schema.path("type").asText())) throw invalid();
            schema = schema.path("properties").path(key);
        }
        var type = schema.path("type").asText();
        if (!Set.of("string","integer","number","boolean").contains(type)) throw invalid();
        return type;
    }

    private static Object value(Map<String,Object> data, String field) {
        Object result = data;
        for (var key : path(field)) {
            if (!(result instanceof Map<?,?> node)) throw invalid();
            result = node.get(key);
        }
        if (result instanceof Boolean || result instanceof Number
                || result instanceof String s && !s.isBlank() && s.length() <= 256) return result;
        throw invalid();
    }

    @SuppressWarnings("unchecked")
    private static void put(Map<String,Object> map, String[] path, Object value) {
        for (int i = 0; i < path.length-1; i++)
            map = (Map<String,Object>) map.computeIfAbsent(path[i], ignored -> new TreeMap<String,Object>());
        if (map.putIfAbsent(path[path.length-1], value) != null) throw invalid();
    }

    private static BigDecimal number(Object value) {
        if (!(value instanceof Number n)) throw invalid();
        var decimal = new BigDecimal(n.toString());
        if (decimal.precision() > 38 || decimal.scale() < -18 || decimal.scale() > 18 || decimal.signum() < 0) throw invalid();
        return decimal.stripTrailingZeros();
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "无法验证只读来源、员工权限或办理条件，未派发本步");
    }
}
