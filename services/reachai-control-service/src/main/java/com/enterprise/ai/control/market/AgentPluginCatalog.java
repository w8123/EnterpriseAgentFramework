package com.enterprise.ai.control.market;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.control.market.PluginPackage.*;

/** Agent configuration stores references only. Source and triggers always come from enabled packages. */
@Service
public class AgentPluginCatalog {
    public record Resolved(String pluginId, String version, String sha256, String extensionId,
                           String kind, JsonNode definition, JsonNode tool) {}

    private final PluginRegistry registry;

    public AgentPluginCatalog(PluginRegistry registry) {
        this.registry = registry;
    }

    public void validate(PlatformAuthenticatedSession session, Map<String, Object> changes) {
        if (changes == null || !(changes.get("configJson") instanceof String raw) || raw.isBlank()) return;
        JsonNode refs;
        try {
            refs = JSON.readTree(raw).get("pluginBindings");
        } catch (IOException ex) {
            throw invalid("Agent 扩展配置不是有效的 JSON");
        }
        if (refs == null || refs.isArray() && refs.isEmpty()) return;
        if (session == null || !canBindPlugins(session)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "绑定插件需要插件或 Agent 读取权限");
        }
        try {
            if (resolve(refs).size() != refs.size()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "插件已停用、版本变更或扩展项不可用，请移除或重新绑定");
            }
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "插件目录不可用，请稍后重试");
        }
    }

    private static boolean canBindPlugins(PlatformAuthenticatedSession session) {
        if (session.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN)
                || session.hasGlobalPermission(PlatformPermissions.PLATFORM_READ)) {
            return true;
        }
        List<String> permissions = session.permissions();
        if (permissions == null) return false;
        return List.of(
                PlatformPermissions.PLATFORM_READ,
                PlatformPermissions.AGENT_READ,
                PlatformPermissions.AGENT_WRITE,
                PlatformPermissions.WORKFLOW_READ,
                PlatformPermissions.ALL).stream().anyMatch(permissions::contains);
    }

    List<Resolved> resolve(JsonNode refs) throws IOException {
        check(refs != null && refs.isArray() && refs.size() <= 12, "每个 Agent 最多绑定 12 个插件扩展项");
        var result = new ArrayList<Resolved>();
        var ids = new HashSet<String>();
        var names = new HashSet<String>();
        for (JsonNode ref : refs) {
            fields(ref, "pluginId", "version", "sha256", "extensionId");
            String id = text(ref, "pluginId", 81);
            String version = text(ref, "version", 26);
            String sha = text(ref, "sha256", 64);
            String key = text(ref, "extensionId", 48);
            check(PLUGIN_ID.matcher(id).matches() && VERSION.matcher(version).matches()
                    && sha.matches("[0-9a-f]{64}") && key.matches("[a-z][a-z0-9-]{0,47}") && ids.add(id + "/" + key),
                    "插件引用无效或重复");
            var pkg = registry.pinned(id, version, sha);
            if (pkg == null) continue;
            var item = pkg.find(key);
            if (item == null || !Set.of("agentTool", "messageEvent").contains(item.extension().kind())) continue;
            JsonNode definition = item.content();
            JsonNode tool = null;
            if (item.extension().kind().equals("agentTool")) {
                check(names.add(definition.get("name").asText()), "Agent 绑定的插件工具调用名重复");
                tool = pkg.find(definition.get("tool").asText()).content();
            }
            result.add(new Resolved(id, version, sha, key, item.extension().kind(), definition, tool));
        }
        return List.copyOf(result);
    }
}
