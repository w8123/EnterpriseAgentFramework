package com.enterprise.ai.runtime.execution.market;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.common.capability.HttpApiRequestPolicy;
import com.enterprise.ai.common.capability.HttpApiRequestPolicy;
import com.enterprise.ai.common.capability.HttpApiResponseProtection;
import com.enterprise.ai.runtime.client.capability.RuntimeMarketCatalogClient;
import com.enterprise.ai.runtime.client.capability.RuntimeMarketCatalogClient.Operation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Operation-specific connections. Project membership affects grants only, never the destination or credentials. */
@Service
@RequiredArgsConstructor
public class RuntimeMarketConnections {
    private final RuntimeMarketConnectionMapper rows;
    private final RuntimeMarketCatalogClient catalog;
    private final ObjectMapper json;
    @Autowired
    private List<RuntimeMarketReferences> references = List.of();
    private final RuntimeMarketRecipients directory;

    public record App(String appKind, String appId) {
        public App {
            boolean scope = "ALL_AGENTS".equals(appKind) && "enterprise".equals(appId)
                    || "PROJECT".equals(appKind) && appId != null && appId.matches("[1-9][0-9]{0,18}")
                    && new java.math.BigInteger(appId).bitLength() <= 63;
            if (!(scope || "AGENT".equals(appKind) || "WORKFLOW".equals(appKind))
                    || !StringUtils.hasText(appId) || appId.length() > 128
                    || !appId.equals(appId.trim()) || appId.startsWith("@") || "*".equals(appId)) {
                throw new IllegalArgumentException("应用标识无效");
            }
        }
        boolean shared() { return "ALL_AGENTS".equals(appKind) || "PROJECT".equals(appKind); }
    }

    public record Save(Long id, Long expectedRevision, String name, String environment,
                       String purpose, String cost, long operationId, Boolean enabled, List<App> grants,
                       Map<String,Object> fixedAgentParams) {
    }
    public record Access(Operation operation, Map<String,Object> fixedAgentParams, Long grantRevision) {
    }
    private record Parameters(JsonNode parameters, Map<String,Object> fixedAgentParams) {}

    public static class Conflict extends IllegalArgumentException {
        Conflict() { super("市场操作或连接修订已变化，请重新读取后核对"); }
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list() {
        var connections = rows.selectList(Wrappers.<RuntimeMarketConnection>lambdaQuery()
                .orderByDesc(RuntimeMarketConnection::getId));
        var recipients = new HashSet<App>();
        for (var row : connections) if (Boolean.TRUE.equals(row.getEnabled())) recipients.addAll(grants(row));
        Set<Long> projects = new HashSet<>();
        for (var app : recipients) if ("PROJECT".equals(app.appKind())) projects.add(Long.valueOf(app.appId()));
        boolean enterprise = recipients.contains(new App("ALL_AGENTS","enterprise"));
        Map<String,RuntimeMarketRecipients.Owner> owners = !enterprise && projects.isEmpty() ? Map.of()
                : directory.agents(projects, enterprise);
        recipients.removeIf(App::shared);
        owners.keySet().forEach(id -> recipients.add(new App("AGENT", id)));
        Map<MarketBinding, List<RuntimeMarketReferences.Binding>> byPin = new LinkedHashMap<>();
        for (var reader : references) {
            for (var ref : reader.references(recipients)) {
                byPin.computeIfAbsent(ref.pin(), ignored -> new ArrayList<>()).add(ref.binding());
            }
        }
        return connections.stream().map(row -> {
            var view = view(row, true);
            var pin = new MarketBinding(row.getId(), row.getConnectionRevision(), row.getOperationId(), row.getSourceRevision());
            var allowed = grants(row);
            view.put("bindings", byPin.getOrDefault(pin, List.of()).stream()
                    .filter(b -> Boolean.TRUE.equals(row.getEnabled()) &&
                            permitted(allowed, new App(b.appKind(), b.appId()), owners.get(b.appId())))
                    .toList());
            return view;
        }).toList();
    }

    public List<Map<String, Object>> options(App app) {
        if (app.shared()) throw new IllegalArgumentException("请选择具体应用");
        var owner = "AGENT".equals(app.appKind()) ? directory.agent(app.appId()) : null;
        List<Map<String, Object>> result = new ArrayList<>();
        for (var row : rows.selectList(Wrappers.<RuntimeMarketConnection>lambdaQuery()
                .eq(RuntimeMarketConnection::getEnabled, true).orderByDesc(RuntimeMarketConnection::getId))) {
            if (permitted(grants(row), app, owner)) result.add(view(row, false));
        }
        return result;
    }

    private static boolean permitted(List<App> grants, App app, RuntimeMarketRecipients.Owner owner) {
        if (app.shared()) return false;
        if (grants.contains(app)) return true;
        if (owner == null || !"AGENT".equals(app.appKind())) return false;
        return grants.contains(new App("ALL_AGENTS", "enterprise"))
                || owner.projectId() != null && grants.contains(new App("PROJECT", owner.projectId().toString()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> save(Save command, String actor) {
        if (command == null || command.enabled() == null || command.operationId() <= 0
                || command.grants() == null || command.grants().size() > 256
                || command.grants().stream().anyMatch(Objects::isNull)
                || new HashSet<>(command.grants()).size() != command.grants().size()) {
            throw new IllegalArgumentException("请核对市场操作和完整应用授权列表");
        }
        String name = text(command.name(), 128);
        String environment = text(command.environment(), 32);
        String purpose = text(command.purpose(), 255);
        String cost = text(command.cost(), 128);
        boolean create = command.id() == null;
        var row = create ? new RuntimeMarketConnection() : rows.lock(command.id());
        if (row == null || !Objects.equals(command.expectedRevision(), row.getRevision())
                || !create && !Objects.equals(row.getOperationId(), command.operationId())) throw new Conflict();
        LocalDateTime now = LocalDateTime.now().withNano(0);
        if (create) {
            row.setCreatedAt(now);
            row.setRevision(0L);
            row.setConnectionRevision(0L);
        }
        var oldFixed = create ? null : parameters(row).fixedAgentParams();
        var fixed = command.fixedAgentParams();
        if (oldFixed != null && fixed == null)
            throw new IllegalArgumentException("已有预设的连接必须明确提交 Agent 请求参数");
        boolean changedParams = !Objects.equals(fixed, oldFixed);
        boolean scopeChanged = create || changedParams || !environment.equals(row.getEnvironment())
                || !purpose.equals(row.getPurpose()) || !cost.equals(row.getCost())
                || !command.enabled().equals(row.getEnabled());
        // Turning off a destination or withdrawing access must work even when the catalog is unavailable.
        boolean withdrawal = !create && !changedParams && grants(row).containsAll(command.grants())
                && (!command.enabled() || !scopeChanged && grants(row).size() > command.grants().size());
        if (!withdrawal) {
            Operation current = operation(command.operationId());
            var definition = current.acceptedContract().path("parameters");
            if (fixed != null) RuntimeMarketExecution.bind(current.acceptedContract(), fixed, json);
            if (!definition.isEmpty() && fixed == null && command.grants().stream().anyMatch(App::shared))
                throw new IllegalArgumentException("项目或企业共享的连接须先预设 Agent 请求参数");
            scopeChanged |= !current.sourceRevision().equals(row.getSourceRevision())
                    || !current.origin().equals(row.getOrigin()) || !Objects.equals(row.getVersionId(), current.versionId());
            row.setOperationId(current.operationId());
            row.setVersionId(current.versionId());
            row.setEntryId(current.entryId());
            row.setTitle(text(current.title(), 255));
            row.setSourceRevision(current.sourceRevision());
            row.setOrigin(current.origin());
            row.setParametersJson(write(fixed == null ? definition : new Parameters(definition, fixed)));
        }
        row.setName(name);
        row.setEnvironment(environment);
        row.setPurpose(purpose);
        row.setCost(cost);
        row.setGrantsJson(write(command.grants()));
        row.setEnabled(command.enabled());
        row.setSavedBy(text(actor, 128));
        row.setUpdatedAt(now);
        row.setRevision(row.getRevision() + 1);
        if (scopeChanged) row.setConnectionRevision(row.getConnectionRevision() + 1);
        int changed = create ? rows.insert(row) : rows.updateById(row);
        if (changed != 1 || row.getId() == null) throw new IllegalStateException("市场连接未保存");
        return view(row, true);
    }

    /** A fresh transaction avoids a caller's stale repeatable-read snapshot and MyBatis session cache on retry. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public Access authorize(App app, MarketBinding pin, boolean controlled) {
        verifyGrant(rows.selectById(pin.connectionId()), app, pin);
        Operation current = operation(pin.operationId());
        // Revocation/disable can arrive while we are resolving the owner contract.
        var row = rows.reread(pin.connectionId());
        verifyGrant(row, app, pin);
        if (!pin.sourceRevision().equals(current.sourceRevision())
                || !row.getOrigin().equals(current.origin()) || row.getVersionId() != current.versionId()
                || row.getEntryId() != current.entryId()) throw new Conflict();
        if (!"AGENT".equals(app.appKind())) return new Access(current, null, null);
        var fixed = parameters(row).fixedAgentParams();
        if (fixed == null && current.acceptedContract().path("parameters").isEmpty()) fixed = Map.of();
        if (fixed == null && controlled)
            throw new IllegalArgumentException("使用业务数据的 Agent 仅可选择管理员预设参数或无参数的市场连接");
        return new Access(current, fixed, row.getRevision());
    }

    private void verifyGrant(RuntimeMarketConnection row, App app, MarketBinding pin) {
        var allowed = row == null ? List.<App>of() : grants(row);
        var owner = "AGENT".equals(app.appKind()) && allowed.stream().anyMatch(App::shared)
                ? directory.agent(app.appId()) : null;
        if (row == null || !Boolean.TRUE.equals(row.getEnabled()) || !permitted(allowed, app, owner)) {
            throw new IllegalArgumentException("应用未获该市场连接使用权或连接已停用");
        }
        if (row.getConnectionRevision() != pin.connectionRevision() || row.getOperationId() != pin.operationId()
                || !pin.sourceRevision().equals(row.getSourceRevision())) throw new Conflict();
    }

    private Operation operation(long id) {
        Operation current;
        try { current = catalog.resolve(id); }
        catch (RuntimeException unavailable) { throw new Conflict(); }
        if (current == null || id != current.operationId() || current.versionId() <= 0 || current.entryId() <= 0
                || current.sourceRevision() == null || !current.sourceRevision().matches("[a-f0-9]{64}")) {
            throw new Conflict();
        }
        URI origin = URI.create(text(current.origin(), 512));
        JsonNode contract = current.acceptedContract();
        if (!"https".equalsIgnoreCase(origin.getScheme()) || origin.getHost() == null || origin.getUserInfo() != null
                || !origin.getRawPath().isEmpty() || origin.getRawQuery() != null || origin.getRawFragment() != null
                || !origin.toString().equals(current.origin()) || origin.getPort() == 0 || origin.getPort() > 65535
                || contract == null || !"GET".equals(contract.path("identity").path("method").asText())
                || !"NONE".equals(contract.path("authentication").path("state").asText())
                || HttpApiRequestPolicy.requiresWriteConfirmation(contract.path("sideEffect").asText())
                || HttpApiRequestPolicy.connectionAuthReason(contract, "NONE", null, null) != null
                || contract.path("parameters").size() > 64) {
            throw new IllegalArgumentException("市场操作仅支持来源已核验、不需要认证的只读 HTTPS GET");
        }
        for (JsonNode parameter : contract.path("parameters")) {
            JsonNode schema = parameter.path("schema");
            if (HttpApiResponseProtection.sensitive(parameter.path("name").asText())
                    || schema.path("writeOnly").asBoolean() || "password".equals(schema.path("format").asText())) {
                throw new IllegalArgumentException("无认证市场操作不接受敏感参数");
            }
        }
        return current;
    }

    private Map<String, Object> view(RuntimeMarketConnection row, boolean management) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("connectionId", row.getId());
        data.put("connectionRevision", row.getConnectionRevision());
        data.put("operationId", row.getOperationId());
        data.put("versionId", row.getVersionId());
        data.put("entryId", row.getEntryId());
        data.put("sourceRevision", row.getSourceRevision());
        data.put("name", row.getName());
        data.put("environment", row.getEnvironment());
        data.put("purpose", row.getPurpose());
        data.put("cost", row.getCost());
        data.put("title", row.getTitle());
        data.put("origin", row.getOrigin());
        var params = parameters(row);
        data.put("parameters", params.parameters());
        if (params.fixedAgentParams() != null) data.put("fixedAgentParams", params.fixedAgentParams());
        if (management) {
            data.put("revision", row.getRevision());
            data.put("enabled", row.getEnabled());
            data.put("grants", grants(row));
        }
        return data;
    }

    private Parameters parameters(RuntimeMarketConnection row) {
        try {
            var node = json.readTree(row.getParametersJson());
            if (node.isArray()) return new Parameters(node, null);
            if (node.size() == 2 && node.path("parameters").isArray() && node.path("fixedAgentParams").isObject())
                return json.treeToValue(node, Parameters.class);
        } catch (JsonProcessingException ex) { throw new IllegalStateException("市场连接参数不可读", ex); }
        throw new IllegalStateException("无法识别市场连接参数快照");
    }

    private List<App> grants(RuntimeMarketConnection row) {
        try { return json.readValue(row.getGrantsJson(), new TypeReference<List<App>>() {}); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("市场连接授权不可读"); }
    }

    private static String text(String value, int maxLength) {
        if (!StringUtils.hasText(value) || value.trim().length() > maxLength || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("市场连接字段不能为空或超出长度限制");
        }
        return value.trim();
    }

    private String write(Object value) {
        try {
            String encoded = json.writeValueAsString(value);
            if (encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 60000) {
                throw new IllegalArgumentException("市场操作参数或应用授权过长");
            }
            return encoded;
        } catch (JsonProcessingException ex) { throw new IllegalArgumentException("市场连接配置格式无效"); }
    }
}
