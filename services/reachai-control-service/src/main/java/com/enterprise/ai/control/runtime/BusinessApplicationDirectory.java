package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;

@Service
@RequiredArgsConstructor
public class BusinessApplicationDirectory {
    private final ResourceAccessService resources;
    private final RuntimeProxyClient runtime;

    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private HostedAgentAccessPort hosted;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    public record Choice(String kind, String id, String name) {}

    public List<Choice> choices(PlatformAuthenticatedSession actor) {
        var choices = new ArrayList<Choice>();
        for (String kind : List.of("AGENT", "WORKFLOW")) {
            var ids = actor.hasGlobalPermission(PlatformPermissions.PLATFORM_WRITE)
                    ? resources.registeredApplications(kind) : resources.allowedIds(actor, kind, "READ");
            if (ids.isEmpty() && !"AGENT".equals(kind)) continue;
            var reply = "AGENT".equals(kind) ? runtime.listAgents(null, null)
                    : runtime.listWorkflows(null, null, null, null, null);
            if (!reply.getStatusCode().is2xxSuccessful() || !(reply.getBody() instanceof List<?> rows)) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法核对应用目录");
            }
            for (Object item : rows) {
                if (item instanceof Map<?,?> row && row.get("id") instanceof String id) {
                    boolean own = independent(row);
                    if (own ? !ids.contains(id) : !"AGENT".equals(kind) || !projectAgent(row)
                            || !(actor.hasGlobalPermission(PlatformPermissions.PLATFORM_WRITE)
                            || actor.hasResourcePermission(PlatformPermissions.AGENT_READ, "PROJECT", null,
                                    (String) row.get("projectCode")))) continue;
                    String label = row.get("name") instanceof String name ? name : id;
                    choices.add(new Choice(kind, id, own ? label : label + " · " + row.get("projectCode")));
                }
            }
        }
        return List.copyOf(choices);
    }

    public boolean mayUse(long user, Application app) {
        return user > 0 && resources.allowsPersonalUse(user, app.kind(), app.id());
    }

    /** A delegated workflow is authorized through its exact caller chain, never a general employee grant. */
    public void requireExecution(long user, Application app, String version, Application root, String rootVersion,
                                 Application parent, String parentVersion) {
        if (root == null) {
            if (rootVersion != null || parent != null || parentVersion != null || !mayUse(user, app)) throw denied();
        } else {
            if (!"WORKFLOW".equals(app.kind()) || !mayUse(user, root) || root.equals(app)) throw denied();
            requireActive(root, rootVersion);
            if (parent != null) {
                if (!"AGENT".equals(root.kind()) || !"WORKFLOW".equals(parent.kind())
                        || parent.equals(app) || !dependency(root, parent)) throw denied();
                requireActive(parent, parentVersion);
                if (!dependency(parent, app)) throw denied();
            } else if (parentVersion != null || !dependency(root, app)) throw denied();
        }
        requireActive(app, version);
    }

    /** Check the served version first, then read live audience membership after all remote calls. */
    void requirePersonalDelivery(long user, Application app, String version) {
        requireActive(app, version);
        if (!mayUse(user, app)) throw denied();
    }

    private boolean dependency(Application from, Application to) {
        return resources.allowsUse(from.kind(), from.id(), to.kind(), to.id());
    }

    private void requireActive(Application app, String version) {
        if (version == null || !version.matches("[1-9][0-9]{0,18}")) throw denied();
        var row = owner(app);
        if ("AGENT".equals(app.kind())) {
            if (!Boolean.TRUE.equals(row.get("enabled")) || !(row.get("activeConfigVersionId") instanceof Number id)
                    || id.longValue() <= 0 || !version.equals(id.toString())) throw denied();
        } else {
            if (!"ACTIVE".equals(row.get("status"))) throw denied();
            var reply = runtime.listWorkflowVersions(app.id());
            if (!reply.getStatusCode().is2xxSuccessful() || !(reply.getBody() instanceof List<?> versions)
                    || versions.stream().noneMatch(v -> v instanceof Map<?,?> entry
                    && app.id().equals(entry.get("workflowId")) && "ACTIVE".equals(entry.get("status"))
                    && version.equals(Objects.toString(entry.get("id"), null)))) throw denied();
        }
    }

    public String activeAgentName(String agentId, long version) {
        var row = owner(new Application("AGENT", agentId));
        if (!Boolean.TRUE.equals(row.get("enabled")) || !(row.get("activeConfigVersionId") instanceof Number id)
                || id.longValue() != version || version < 1) throw denied();
        return row.get("name") instanceof String name && !name.isBlank() ? name : agentId;
    }

    private static boolean projectAgent(Map<?,?> row) {
        return row.get("projectId") instanceof Number number && number.longValue() > 0
                && row.get("projectCode") instanceof String code && !code.isBlank();
    }

    /** Authorization of an internal-tool recipient never grants access via the personal entry. */
    public Map<?,?> requireRecipient(Application app) {
        if (!"AGENT".equals(app.kind())) return owner(app);
        var response = runtime.getAgent(app.id());
        if (!response.getStatusCode().is2xxSuccessful() || !(response.getBody() instanceof Map<?,?> row)
                || !app.id().equals(row.get("id")) || !(projectAgent(row)
                || independent(row) && resources.isRegistered(app.kind(), app.id()))) throw denied();
        return row;
    }

    private ObjectNode config(String agent, String version) {
        if (version == null || !version.matches("[1-9][0-9]{0,18}")) throw denied();
        long id;
        try { id = Long.parseLong(version); } catch (NumberFormatException invalid) { throw denied(); }
        var response = runtime.agentVersion(agent, id);
        if (!response.getStatusCode().is2xxSuccessful() || !(response.getBody() instanceof Map<?,?> row)
                || !agent.equals(row.get("agentId")) || !version.equals(String.valueOf(row.get("id")))
                || !("DRAFT".equals(row.get("status")) || "ACTIVE".equals(row.get("status")))) throw denied();
        return JSON.valueToTree(row);
    }

    private static JsonNode settings(ObjectNode node) {
        try {
            String raw = node.path("configJson").asText("{}");
            var cfg = JSON.readTree(raw.isBlank() ? "{}" : raw);
            if (cfg == null || !cfg.isObject()) throw denied();
            node.set("configJson", cfg);
            return cfg.path("businessDiscovery");
        } catch (java.io.IOException invalid) { throw denied(); }
    }

    public boolean declaresWrite(String agent, String version, String code, String kind, String ref) {
        return AgentBusinessSystem.writeRequests(settings(config(agent, version))).stream()
                .anyMatch(w -> w.projectCode().equals(code) && w.sourceKind().equals(kind) && w.sourceRef().equals(ref));
    }

    /** Stable across activation. Only server-managed publication metadata and read pins may change. */
    public String writeGrantVersion(String agent, String version) {
        var recipient = requireRecipient(new Application("AGENT", agent));
        var node = config(agent, version);
        var discovery = settings(node);
        if (AgentBusinessSystem.writeRequests(discovery).isEmpty()) throw denied();
        // Runtime materializes the default owner selection when pinning a draft without an explicit scope.
        if (projectAgent(recipient) && AgentBusinessSystem.ownerEnabled(discovery)
                && !discovery.hasNonNull("scope") && discovery instanceof ObjectNode object) {
            object.set("scope", JSON.valueToTree(com.enterprise.ai.common.agent.AgentCapabilityScope.selection(
                    discovery, (String) recipient.get("projectCode"))));
        }
        if (discovery.path("scope") instanceof ObjectNode scope) scope.remove("pins");
        for (var s : discovery.path("systems"))
            if (s.path("scope") instanceof ObjectNode scope) scope.remove("pins");
        // The config revision survives activation and advances on edit or disable.
        if (node.path("updatedAt").asText("").isBlank()) throw denied();
        node.remove(List.of("status","publishedAt","publishedBy","createdAt"));
        for (String key : List.of("projectId","projectCode","definitionAuthority","keySlug","visibility","allowedRolesJson"))
            node.set(key, JSON.valueToTree(recipient.get(key)));
        try {
            return InternalServiceHmac.bodySha256Hex(JSON.writeValueAsBytes(JSON.convertValue(node, Map.class)));
        } catch (java.io.IOException invalid) { throw denied(); }
    }

    public void requirePublishedScope(String agent, String version, long projectId, String project,
                                      com.enterprise.ai.common.agent.AgentCapabilityScope scope) {
        var cfg = config(agent, version);
        if (!"ACTIVE".equals(cfg.path("status").asText()) || scope == null) throw denied();
        var settings = settings(cfg);
        if (settings.path("sourceVersion").asInt() != 2 || AgentBusinessSystem.read(settings).stream()
                .noneMatch(s -> s.projectId() == projectId && s.projectCode().equals(project)
                        && s.scope().execution().equals(scope.execution()))) throw denied();
    }

    public BusinessWriteService.Entry projectEntry(String project, String reference, String session, String tenant,
                                                     String external, List<String> roles) {
        if (reference == null || reference.isBlank() || project == null || external == null || !"default".equals(tenant))
            throw denied();
        var reply = runtime.listEmbedAgentIdentities(project, "embed-identity");
        if (!reply.getStatusCode().is2xxSuccessful() || !(reply.getBody() instanceof List<?> rows)) throw denied();
        var agents = rows.stream().filter(r -> r instanceof Map<?,?> a && project.equals(a.get("projectCode"))
                && (reference.equals(a.get("id")) || reference.equals(a.get("keySlug")))).toList();
        if (agents.size() != 1 || !(((Map<?,?>) agents.get(0)).get("id") instanceof String agent)) throw denied();
        var app = new Application("AGENT",agent);
        var info = requireRecipient(app);
        if (!reference.equals(agent) && !reference.equals(info.get("keySlug"))) throw denied();
        var allowed = allowedRoles(info);
        if (!allowed.isEmpty() && (roles == null || Collections.disjoint(allowed,roles))) throw denied();
        String version = Objects.toString(info.get("activeConfigVersionId"),null);
        long user = projectEmployee(app, version, project, session, tenant, external);
        return new BusinessWriteService.Entry(user,agent,version,"PROJECT_EMBED",project,session);
    }

    private static List<String> allowedRoles(Map<?,?> agent) {
        if (!(agent.get("allowedRolesJson") instanceof String raw) || raw.isBlank()) return List.of();
        try {
            var allowed = JSON.readTree(raw);
            if (!allowed.isArray()) throw denied();
            var result = new ArrayList<String>();
            for (var name : allowed) {
                if (!name.isTextual() || name.asText().isBlank()) throw denied();
                result.add(name.asText());
            }
            return List.copyOf(result);
        } catch (java.io.IOException invalid) { throw denied(); }
    }

    public long projectEmployee(Application app, String version, String projectCode, String sessionId,
                                String tenant, String externalUser) {
        var agent = requireRecipient(app);
        if (!"AGENT".equals(app.kind()) || !projectAgent(agent) || !agent.get("projectCode").equals(projectCode)
                || !Boolean.TRUE.equals(agent.get("enabled")) || version == null
                || !version.equals(Objects.toString(agent.get("activeConfigVersionId"), null))) throw denied();
        requireEntryTenant(app,version);
        return hosted.requireProjectLogin(projectCode, app.id(), (String) agent.get("keySlug"),
                sessionId, tenant, externalUser, allowedRoles(agent));
    }

    // PERSONAL_APP and HOSTED_APP carry the platform user, default tenant and no asserted project roles.
    // Target roles cannot substitute for an Agent entry role.
    void requireIndependentWritePolicy(Application app, String version) {
        if (!"AGENT".equals(app.kind()) || !allowedRoles(owner(app)).isEmpty()) throw denied();
        requireEntryTenant(app,version);
    }

    private void requireEntryTenant(Application app, String version) {
        var snapshot = config(app.id(),version);
        if (!"ACTIVE".equals(snapshot.path("status").asText())) throw denied();
        settings(snapshot);
        var tenants = snapshot.at("/configJson/policy/allowedTenantIds");
        if (!tenants.isMissingNode() && (!tenants.isArray() || !tenants.isEmpty()
                && java.util.stream.StreamSupport.stream(tenants.spliterator(),false)
                .noneMatch(t -> "default".equalsIgnoreCase(t.textValue())))) throw denied();
    }

    public void requireWriteEntry(BusinessWriteService.Entry entry, String targetProject) {
        var app = new Application("AGENT",entry.agentId());
        if ("PROJECT_EMBED".equals(entry.channel())) {
            if (entry.user() != projectEmployee(app, entry.version(), entry.projectCode(), entry.sessionId(), null, null)
                    || entry.projectCode().equals(targetProject)) throw denied();
        } else if ("HOSTED_APP".equals(entry.channel())) {
            requireExecution(entry.user(), app, entry.version(), null, null, null, null);
            requireIndependentWritePolicy(app, entry.version());
            hosted.requireWriteLogin(entry.projectCode(), entry.agentId(), entry.version(), entry.user(),
                    entry.sessionId(), targetProject);
        } else throw denied();
    }

    private Map<?,?> owner(Application app) {
        if (app == null || !("AGENT".equals(app.kind()) || "WORKFLOW".equals(app.kind()))
                || !resources.isRegistered(app.kind(), app.id())) throw denied();
        var reply = "AGENT".equals(app.kind()) ? runtime.getAgent(app.id()) : runtime.getWorkflow(app.id());
        if (!reply.getStatusCode().is2xxSuccessful() || !(reply.getBody() instanceof Map<?,?> row)
                || !app.id().equals(row.get("id")) || !independent(row)) throw denied();
        return row;
    }

    private static boolean independent(Map<?,?> row) {
        return row.get("projectId") == null && row.get("projectCode") == null;
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "应用、发布版本或调用授权已失效");
    }
}
