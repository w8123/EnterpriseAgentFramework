package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.BusinessWriteContract;
import com.enterprise.ai.common.agent.BusinessWriteContract.Command;
import com.enterprise.ai.common.capability.HttpApiJsonBinding;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.governance.ControlToolAclDecisionService;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity.Target;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Write;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.WritePolicy;
import com.enterprise.ai.control.runtime.BusinessWriteService.Entry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.function.BooleanSupplier;

/** Only invoked from the durable personal approval service. Never register this as an agent tool. */
@Service
@RequiredArgsConstructor
public class BusinessWriteExecutor {
    private final BusinessApplicationDirectory applications;
    private final PersonalBusinessIdentity identities;
    private final InternalToolDirectory providers;
    private final ControlToolAclDecisionService acl;
    private final BusinessWriteGateway runtime;
    private final ObjectMapper json;

    // An operational pause leaves grants, old requests, review history and reconciliation intact.
    @org.springframework.beans.factory.annotation.Value("${eaf.agent.composition.pause-writes:false}")
    private boolean pauseWrites;
    private BusinessWriteConditions conditions;

    @org.springframework.beans.factory.annotation.Autowired
    void setConditions(BusinessWriteConditions conditions) { this.conditions = conditions; }

    public record Option(long projectId, String projectCode, String sourceKind, String sourceRef, String name,
                         String version, String inputSchema, WritePolicy policy, String condition) {}
    public record Step(long projectId, String projectCode, String sourceKind, String sourceRef,
                       String version, Map<String,Object> arguments) {}
    public record Receipt(String status, String code, String runId, String traceId, String businessRef) {}
    private record Prepared(Target target, Command command, String runtimeVersion, String fingerprint) {}

    public List<Option> options(long platformUserId, String agentId, String agentVersion) {
        return options(platformUserId, agentId, agentVersion, null);
    }

    List<Option> options(long platformUserId, String agentId, String agentVersion, Entry entry) {
        requireUse(platformUserId, agentId, agentVersion, entry, null);
        var accounts = new HashMap<String, PersonalBusinessIdentity.Resolution>();
        var options = new ArrayList<Option>();
        for (var write : providers.writes(agentId, agentVersion, null)) {
            if (pauseWrites || !write.permits(channel(entry))) continue;
            if (entry != null) {
                try { applications.requireWriteEntry(entry, write.projectCode()); }
                catch (ResponseStatusException denied) { continue; }
            }
            var resolution = accounts.computeIfAbsent(write.projectCode(), p -> identities.resolve(platformUserId, p));
            if (resolution.problem() != null || !allowed(write, resolution.target())) continue;
            var tool = write.tool();
            options.add(new Option(write.projectId(), write.projectCode(), tool.sourceKind().name(),
                    tool.sourceRef(), tool.name(), version(agentId, agentVersion, write), tool.inputSchemaJson(), write.policy(),
                    write.condition() == null ? null : write.condition().description()));
        }
        return List.copyOf(options);
    }

    public String preflight(long platformUserId, String agentId, String agentVersion, Step step) {
        return preflight(platformUserId, agentId, agentVersion, step, null);
    }

    String preflight(long platformUserId, String agentId, String agentVersion, Step step, Entry entry) {
        return prepare(platformUserId, agentId, agentVersion, step, entry).fingerprint();
    }

    public Receipt execute(long platformUserId, String agentId, String agentVersion, Step step,
                           String fingerprint, String executionId, BooleanSupplier stillApproved) {
        return execute(platformUserId, agentId, agentVersion, step, fingerprint, executionId, stillApproved, null);
    }

    Receipt execute(long platformUserId, String agentId, String agentVersion, Step step,
                    String fingerprint, String executionId, BooleanSupplier stillApproved, Entry entry) {
        Prepared prepared;
        try {
            if (executionId == null || !executionId.matches("[A-Za-z0-9._:-]{1,128}")) return refused();
            prepared = prepare(platformUserId, agentId, agentVersion, step, entry);
            if (!prepared.fingerprint().equals(fingerprint)) return refused();
            // Remote preflight may outlive the approval. Check the exact attempt just before signing.
            requireUse(platformUserId, agentId, agentVersion, entry, step.projectCode());
            var current = selected(agentId, agentVersion, step, entry);
            var subject = identities.resolve(platformUserId, step.projectCode());
            if (subject.problem() != null || !allowed(current, subject.target())
                    || prepared.target().businessUserId() != subject.target().businessUserId()
                    || !prepared.target().tenant().equals(subject.target().tenant())
                    || !prepared.target().account().externalUserId().equals(subject.target().account().externalUserId())
                    || !prepared.command().roles().equals(subject.target().account().roles().stream().sorted().toList()))
                return refused();
            if (!stillApproved.getAsBoolean()) return refused();
        } catch (RuntimeException changed) {
            return refused(); // preflight cannot dispatch
        }
        try {
            var reply = runtime.execute(prepared.target(), prepared.command().dispatch(executionId, prepared.runtimeVersion()));
            if (reply == null) return unknown(null, BusinessWriteContract.traceId(executionId));
            if ("FAILED".equals(reply.status()) && "NOT_DISPATCHED".equals(reply.code())
                    && reply.runId() == null && reply.traceId() == null) return refused();
            var trace = BusinessWriteContract.traceId(executionId);
            if (!trace.equals(reply.traceId())) return unknown(null, trace);
            String run = reply.runId() != null && reply.runId().matches("[1-9][0-9]{0,18}") ? reply.runId() : null;
            if ("SUCCEEDED".equals(reply.status()) && "OK".equals(reply.code()) && run != null)
                return new Receipt("SUCCEEDED", "OK", run, trace, null);
            return unknown(run, trace);
        } catch (RuntimeException unavailable) {
            return unknown(null, BusinessWriteContract.traceId(executionId));
        }
    }

    private Write selected(String agent, String version, Step step, Entry entry) {
        return providers.selectedWrite(agent, version, step.projectCode(), step.sourceKind(), step.sourceRef())
                .filter(w -> !pauseWrites && w.permits(channel(entry)) && step.projectId() == w.projectId() && step.projectCode().equals(w.projectCode())
                        && w.tool().sourceKind().name().equals(step.sourceKind()) && w.tool().sourceRef().equals(step.sourceRef())
                        && version(agent, version, w).equals(step.version()))
                .orElseThrow(() -> invalid("应用写授权、操作或版本已变化，请重新核对"));
    }

    private Prepared prepare(long user, String agent, String version, Step step, Entry entry) {
        if (step == null || step.projectId() <= 0 || step.projectCode() == null || step.projectCode().isBlank()
                || step.arguments() == null) throw invalid("缺少明确的写操作、来源或参数");
        requireUse(user, agent, version, entry, step.projectCode());
        var write = selected(agent, version, step, entry);
        var identity = identities.resolve(user, write.projectCode());
        if (identity.problem() != null || !allowed(write, identity.target()))
            throw invalid("员工在目标系统没有唯一可用账号，或当前无权执行该操作");
        var target = identity.target();
        var args = arguments(write, step.arguments());
        var command = new Command(write.projectId(), write.projectCode(), step.sourceKind(), step.sourceRef(),
                write.tool().name(), write.tool().capabilityContractHash(), target.account().roles().stream().sorted().toList(),
                args, agent, version, null, null);
        String proof;
        try {
            var reply = runtime.preflight(target, command);
            if (reply == null || !"READY".equals(reply.status()) || reply.runtimeVersion() == null
                    || !reply.runtimeVersion().matches("[0-9a-f]{64}")) throw invalid("目标操作不可用");
            proof = reply.runtimeVersion();
        } catch (RuntimeException unavailable) {
            throw invalid("目标系统的员工凭据、连接、参数或操作版本未通过预检");
        }
        var fingerprint = digest(List.of(user, target.tenant(), target.businessUserId(),
                target.account().externalUserId(), step.version(), command, proof));
        if (write.condition() != null) {
            var observation = conditions.verify(user, agent, version, entry, write.condition(), args);
            fingerprint = digest(List.of(fingerprint, observation));
        }
        return new Prepared(target, command, proof, fingerprint);
    }

    private static String channel(Entry entry) { return entry == null ? "PERSONAL" : entry.channel(); }

    private void requireUse(long user, String agent, String version, Entry entry, String target) {
        if (entry != null) {
            if (entry.user() != user || !entry.agentId().equals(agent) || !entry.version().equals(version))
                throw BusinessWriteStore.denied();
            applications.requireWriteEntry(entry, target);
            return;
        }
        var app = new Application("AGENT", agent);
        applications.requireExecution(user, app, version, null, null, null, null);
        applications.requireIndependentWritePolicy(app, version);
    }

    private boolean allowed(Write write, Target target) {
        var tool = write.tool();
        return write.revision() > 0 && target != null && write.projectCode().equals(target.account().appId())
                && tool.hasTrustedRiskContract() && "WRITE".equals(tool.riskLevel()) && "WRITE".equals(tool.minimumRiskLevel())
                && Set.of("CAPABILITY","HTTP_API").contains(tool.sourceKind().name())
                && ControlToolAclDecisionService.DECISION_ALLOW.equals(acl.decide(target.account().roles(),
                write.projectId(), write.projectCode(), "TOOL", tool.sourceRef()));
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> arguments(Write write, Map<String,Object> input) {
        try {
            var schema = json.readTree(write.tool().inputSchemaJson());
            if (!"object".equals(schema.path("type").asText())) throw invalid("操作缺少参数说明");
            var copy = (Map<String,Object>) HttpApiJsonBinding.copyWire(input, json);
            strictFields(schema, json.valueToTree(copy));
            if ("CAPABILITY".equals(write.tool().sourceKind().name())) HttpApiJsonBinding.bind(schema, copy, json);
            return copy; // HTTP uses the accepted source contract and its own binder at Runtime.
        } catch (Exception invalid) {
            throw invalid("写入参数超出已确认的操作契约或包含身份字段");
        }
    }

    private void strictFields(JsonNode schema, JsonNode value) {
        if (value.isArray()) {
            for (var item : value) strictFields(schema.path("items"), item);
        } else if (value.isObject()) {
            var fields = schema.path("properties");
            value.fieldNames().forEachRemaining(field -> {
                var key = field.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
                if (!fields.has(field) || Set.of("tenantid","projectid","projectcode","platformuserid","externaluserid",
                        "employeeroles","usertrusted","identity","roles","authorization","accesstoken","password",
                        "credentialref","identitysource","executionid","approverid").contains(key))
                    throw invalid("禁止覆盖执行身份或审批信息");
                strictFields(fields.get(field), value.get(field));
            });
        }
    }

    private String version(String agent, String version, Write write) {
        var fixed = digest(List.of(agent, version, write.projectId(), write.projectCode(), write.revision(),
                write.version(), write.tool().sourceKind(), write.tool().sourceRef(), write.policy(),
                new TreeSet<>(write.channels()), write.candidateDigest()));
        return write.condition() == null ? fixed : digest(List.of(fixed, write.condition()));
    }

    private String digest(Object value) {
        try {
            return InternalServiceHmac.bodySha256Hex(json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsBytes(value));
        } catch (java.io.IOException invalid) {
            throw invalid("无法核验写操作版本");
        }
    }

    private static Receipt refused() { return new Receipt("FAILED", "NOT_DISPATCHED", null, null, null); }
    private static Receipt unknown(String run, String trace) {
        return new Receipt("UNKNOWN", "BUSINESS_RESULT_UNCONFIRMED", run, trace, null);
    }
    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }
}
