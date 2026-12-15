package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigDraftRequest;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.SkillBindingRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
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
                             Map<String, Object> middleware) {
        public Definition(String code, Long revision, String name, String description, String instructions,
                          String model, String modelAlias, String managedExecutor, List<String> workflows,
                          List<SkillBindingRequest> skills) {
            this(code, revision, name, description, instructions, model, modelAlias, managedExecutor,
                    workflows, skills, List.of(), null);
        }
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
            var definition = normalize(raw);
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
                    "allowedTools", List.of("managed_executor.start", "managed_executor.status", "managed_executor.read_result"),
                    "sandboxProfile", "ANALYZE_READONLY", "acceptanceProfile", "PROJECT_DEFAULT",
                    "maxWallTimeSeconds", 900, "approvalTimeoutSeconds", 300, "maxDelegationsPerRun", 1));
        }
        if (definition.handoffAgents() != null && !definition.handoffAgents().isEmpty()) {
            releaseConfig.put("handoffAgents", definition.handoffAgents());
        }
        if (definition.middleware() != null && !definition.middleware().isEmpty()) {
            releaseConfig.put("middleware", definition.middleware());
        }
        String config = serialize(releaseConfig);
        configs.writeDraft(agent.getId(), new AgentConfigDraftRequest("AGENTSCOPE", definition.instructions(),
                definition.model(), null, null, null, null, null, null, null, "STANDARD", "ALLOW_LIST",
                config, List.of(), definition.skills(), List.of()));
        return new Receipt(definition.code(), agent.getId(), definition.revision(), currentRevision == null ? "CREATED" : "UPDATED");
    }

    private Definition normalize(Definition item) {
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
        return new Definition(item.code(), item.revision(), required(item.name(), 128, "name"), description,
                required(item.instructions(), 32768, "instructions"), required(item.model(), 64, "model"),
                required(item.modelAlias(), 128, "model alias"), item.managedExecutor(), List.copyOf(unique),
                item.skills() == null ? List.of() : List.copyOf(item.skills()),
                List.copyOf(uniqueHandoffs), mw);
    }

    private String digest(Definition definition) {
        // Catalog descriptions and approval timestamps can change without changing the code definition.
        var skills = definition.skills().stream().map(s -> List.of(s.publisher(), s.name(), s.version(), s.sourceSha256(),
                s.contentTreeSha256(), s.visibility(), Objects.toString(s.projectCode(), ""))).toList();
        String canonical = serialize(List.of(definition.code(), definition.name(), definition.description(),
                definition.instructions(), definition.model(), definition.modelAlias(), Objects.toString(definition.managedExecutor(), ""),
                definition.workflows(), skills,
                definition.handoffAgents() == null ? List.of() : definition.handoffAgents(),
                definition.middleware() == null ? Map.of() : definition.middleware()));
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
