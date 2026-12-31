package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.agent.HumanInteractionDefaults;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigDraftRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.SkillBindingRequest;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

/** Owns project-signed Agent definitions. An app restart can register a draft but cannot publish it. */
@Service
@RequiredArgsConstructor
public class RuntimeSdkAgentRegistrationService {
    private static final Pattern CODE = Pattern.compile("[a-z0-9][a-z0-9_-]{0,95}");
    private final RuntimeAgentMapper agents;
    private final RuntimeAgentConfigService configs;
    private final ObjectMapper json;

    public record Batch(Long projectId, List<Definition> agents) {}
    public record Definition(String code, Long revision, String name, String description, String instructions,
                             String model, String modelAlias, String managedExecutor, List<String> workflows,
                             List<SkillBindingRequest> skills, List<String> handoffAgents,
                             Map<String, Object> middleware, Map<String, Object> businessDiscovery,
                             List<Map<String, Object>> marketTools) {
    }
    public record Receipt(String code, String agentId, long revision, String status) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<Receipt> sync(String projectCode, Batch batch) {
        if (projectCode == null || !CODE.matcher(projectCode).matches() || batch == null || batch.projectId() == null
                || batch.projectId() <= 0 || batch.agents() == null || batch.agents().isEmpty() || batch.agents().size() > 128) {
            throw new IllegalArgumentException("Invalid project Agent registration");
        }
        var ordered = new TreeMap<String, Definition>();
        for (Definition raw : batch.agents()) {
            var definition = normalize(raw, projectCode);
            if (ordered.putIfAbsent(definition.code(), definition) != null) {
                throw new IllegalArgumentException("Duplicate Agent code: " + definition.code());
            }
        }
        List<Receipt> receipts = new ArrayList<>();
        for (Definition item : ordered.values()) receipts.add(register(batch.projectId(), projectCode, item));
        return receipts;
    }

    private Receipt register(long projectId, String projectCode, Definition definition) {
        String slug = "sdk-" + projectId + "-" + definition.code();
        var reservation = new RuntimeAgentEntity();
        reservation.setId(UUID.randomUUID().toString().replace("-", ""));
        reservation.setKeySlug(slug);
        reservation.setProjectId(projectId);
        reservation.setProjectCode(projectCode);
        reservation.setName(definition.name());
        reservation.setSourceCode(definition.code());
        agents.reserveSdkIdentity(reservation);
        var agent = agents.lockByKeySlug(slug);
        if (agent == null || !"SDK".equals(agent.getDefinitionAuthority())
                || !Objects.equals(projectId, agent.getProjectId()) || !projectCode.equals(agent.getProjectCode())
                || !definition.code().equals(agent.getSourceCode())) {
            throw new RuntimeAgentConfigConflictException("Agent code conflicts with another definition: " + definition.code());
        }
        Long currentRevision = agent.getSourceRevision();
        if (currentRevision != null && definition.revision() < currentRevision) {
            return new Receipt(definition.code(), agent.getId(), currentRevision, "STALE");
        }
        String digest = digest(definition);
        if (definition.revision().equals(currentRevision)) {
            if (!digest.equals(agent.getSourceDigest())) {
                throw new RuntimeAgentConfigConflictException("Agent definition changed at the same revision: " + definition.code());
            }
            return new Receipt(definition.code(), agent.getId(), currentRevision, "UNCHANGED");
        }
        agent.setName(definition.name());
        agent.setDescription(definition.description());
        agent.setSourceRevision(definition.revision());
        agent.setSourceDigest(digest);
        agent.setUpdatedAt(LocalDateTime.now());
        agents.updateById(agent);
        // The Agent can appear alongside a newly registered Workflow whose first release is still pending.
        // Only publication resolves these codes to immutable, authorized Workflow versions.
        Map<String, Object> releaseConfig = new LinkedHashMap<>();
        releaseConfig.put("sdkWorkflowCodes", definition.workflows());
        releaseConfig.put("sdkModelAlias", definition.modelAlias());
        releaseConfig.put("sdkSourceRevision", definition.revision());
        releaseConfig.put("sdkSourceDigest", digest);
        if (definition.managedExecutor() != null) {
            releaseConfig.put("sdkExecutorAlias", definition.managedExecutor());
            releaseConfig.put("managedExecutor", Map.of("enabled", true, "autoRouteEnabled", false,
                    "executorProvider", "CODEX",
                    "allowedTools", List.of("managed_executor.start", "managed_executor.status", "managed_executor.read_result"),
                    "sandboxProfile", "ANALYZE_READONLY", "acceptanceProfile", "PROJECT_DEFAULT",
                    "maxWallTimeSeconds", 900, "approvalTimeoutSeconds",
                    Math.toIntExact(HumanInteractionDefaults.RESPONSE_WINDOW.toSeconds()),
                    "maxDelegationsPerRun", 1));
        }
        if (definition.handoffAgents() != null && !definition.handoffAgents().isEmpty()) {
            releaseConfig.put("handoffAgents", definition.handoffAgents());
        }
        if (definition.middleware() != null && !definition.middleware().isEmpty()) {
            releaseConfig.put("middleware", definition.middleware());
        }
        releaseConfig.putAll(dependencies(definition));
        String config = serialize(releaseConfig);
        configs.writeDraft(agent.getId(), new AgentConfigDraftRequest(definition.instructions(),
                definition.model(), null, null, null, null, null, null, null, "STANDARD",
                definition.businessDiscovery().isEmpty() ? "ALLOW_LIST" : "PROJECT_CAPABILITIES",
                config, List.of(), definition.skills(), List.of(), null));
        return new Receipt(definition.code(), agent.getId(), definition.revision(), currentRevision == null ? "CREATED" : "UPDATED");
    }

    private Definition normalize(Definition item, String projectCode) {
        if (item == null || item.code() == null || !CODE.matcher(item.code()).matches()
                || item.revision() == null || item.revision() < 1) throw new IllegalArgumentException("Invalid Agent code or revision");
        var codes = item.workflows() == null ? List.<String>of() : item.workflows();
        var unique = new LinkedHashSet<String>();
        for (String code : codes) {
            if (code == null || code.isBlank() || code.length() > 128 || !code.equals(code.trim()) || !unique.add(code)) {
                throw new IllegalArgumentException("Invalid or duplicate Workflow code: " + code);
            }
        }
        if (codes.size() > 64 || (item.skills() != null && item.skills().size() > 64)) {
            throw new IllegalArgumentException("An Agent can bind at most 64 Workflows and 64 Skills");
        }
        if (item.managedExecutor() != null && !CODE.matcher(item.managedExecutor()).matches()) {
            throw new IllegalArgumentException("Invalid managed executor alias");
        }
        String description = item.description() == null ? "" : item.description().trim();
        if (description.length() > 512) throw new IllegalArgumentException("Invalid Agent description");
        var handoffs = item.handoffAgents() == null ? List.<String>of() : item.handoffAgents();
        var uniqueHandoffs = new LinkedHashSet<String>();
        for (String h : handoffs) {
            if (h == null || h.isBlank() || !CODE.matcher(h.trim()).matches() || !uniqueHandoffs.add(h.trim())) {
                throw new IllegalArgumentException("Invalid or duplicate handoff Agent code: " + h);
            }
        }
        if (uniqueHandoffs.size() > 16) {
            throw new IllegalArgumentException("An Agent can declare at most 16 handoff target Agents");
        }
        Map<String, Object> mw = item.middleware() == null || item.middleware().isEmpty()
                ? null : new LinkedHashMap<>(item.middleware());
        var market = item.marketTools() == null ? List.<Map<String, Object>>of() : item.marketTools();
        if (!market.isEmpty()) MarketBinding.tools(json, serialize(Map.of("marketTools", market)));
        return new Definition(item.code(), item.revision(), required(item.name(), 128, "name"), description,
                required(item.instructions(), 32768, "instructions"), required(item.model(), 64, "model"),
                required(item.modelAlias(), 128, "model alias"), item.managedExecutor(), List.copyOf(unique),
                item.skills() == null ? List.of() : List.copyOf(item.skills()),
                List.copyOf(uniqueHandoffs), mw, businessSources(item.businessDiscovery(), projectCode), market);
    }

    private Map<String, Object> businessSources(Map<String, Object> input, String projectCode) {
        if (input == null || input.isEmpty()) return Map.of();
        if (!Set.of("sourceVersion", "ownerEnabled", "scope", "systems", "writeRequests").containsAll(input.keySet()))
            throw new IllegalArgumentException("Unsupported SDK Agent business source");
        var settings = new LinkedHashMap<>(input);
        if (!settings.containsKey("ownerEnabled")) settings.put("ownerEnabled", false);
        var node = json.valueToTree(settings);
        AgentBusinessSystem.requireSourceVersion(node);
        boolean owner = AgentBusinessSystem.ownerEnabled(node);
        var systems = AgentBusinessSystem.read(node);
        var writes = AgentBusinessSystem.writeRequests(node);
        if (systems.stream().anyMatch(system -> system.scope().pins() != null))
            throw new IllegalArgumentException("SDK Agent project pins are resolved at publication");
        if (owner) {
            var scope = AgentCapabilityScope.selection(node, projectCode);
            if (scope.pins() != null) throw new IllegalArgumentException("SDK Agent cannot supply owner pins");
            if (!node.has("scope")) settings.put("scope", Map.of("projectCode", projectCode, "mode", "ALL", "follow", "READ"));
        } else if (node.has("scope")) {
            throw new IllegalArgumentException("SDK Agent owner scope requires ownerEnabled");
        }
        if (systems.isEmpty()) settings.remove("systems");
        if (writes.isEmpty()) settings.remove("writeRequests");
        return !owner && systems.isEmpty() && writes.isEmpty() ? Map.of() : settings;
    }

    private static Map<String, Object> dependencies(Definition definition) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!definition.businessDiscovery().isEmpty()) result.put("businessDiscovery", definition.businessDiscovery());
        if (!definition.marketTools().isEmpty()) result.put("marketTools", definition.marketTools());
        return result;
    }

    private String digest(Definition definition) {
        // Catalog descriptions and approval timestamps can change without changing the code definition.
        var skills = definition.skills().stream().map(s -> List.of(s.publisher(), s.name(), s.version(), s.sourceSha256(),
                s.contentTreeSha256(), s.visibility(), Objects.toString(s.projectCode(), ""))).toList();
        var fields = List.of(definition.code(), definition.name(), definition.description(),
                definition.instructions(), definition.model(), definition.modelAlias(), Objects.toString(definition.managedExecutor(), ""),
                definition.workflows(), skills, definition.handoffAgents(),
                definition.middleware() == null ? Map.of() : definition.middleware(), dependencies(definition));
        String canonical;
        try {
            canonical = json.writer(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsString(fields);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid SDK Agent dependencies", invalid);
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private String serialize(Object value) {
        try { return json.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalArgumentException("Invalid SDK Agent JSON", invalid); }
    }

    private static String required(String value, int limit, String label) {
        if (value == null || value.isBlank() || value.trim().length() > limit) throw new IllegalArgumentException("Invalid Agent " + label);
        return value.trim();
    }
}
