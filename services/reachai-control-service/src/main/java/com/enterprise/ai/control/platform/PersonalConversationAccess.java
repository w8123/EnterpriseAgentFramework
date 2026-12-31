package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** A platform login is not a business login. Intersect both grants independently on each request. */
@Service
@RequiredArgsConstructor
public class PersonalConversationAccess {
    private final EmployeePortalSessionService portals;
    private final PersonalConversationIndex index;
    private final RuntimeProxyClient runtime;
    private final ObjectMapper json;

    record Grant(PersonalConversationIndex.Owner owner, EmployeePortalSessionService.ChatGrant chat,
                 long version, String name) {}

    Map<String, Grant> grants(long actor, String credentials, String project) {
        if (!StringUtils.hasText(credentials)) return Map.of();
        String[] values = credentials.split(",", -1);
        if (values.length > 12) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        Map<String, Grant> result = new LinkedHashMap<>();
        for (String token : new LinkedHashSet<>(Arrays.asList(values))) {
            if (!token.trim().matches("[0-9a-f]{64}")) continue;
            var issued = portals.session(token.trim()).orElse(null);
            if (issued == null || issued.owner() == null || issued.chat() == null) continue;
            var employee = issued.owner();
            var chat = issued.chat();
            if ((StringUtils.hasText(project) && !project.equals(chat.projectCode()))
                    || !Objects.equals(chat.projectCode(), chat.appId())
                    || !Objects.equals(chat.appId(), employee.appId())
                    || !Objects.equals(chat.projectCode(), employee.projectCode())
                    || !Objects.equals(chat.externalUserId(), employee.externalUserId())
                    || !Objects.equals(chat.tenantId(), employee.tenantId())) continue;
            var owner = index.owner(chat.tenantId(), chat.projectCode(), chat.externalUserId(),
                    chat.globalUserId(), chat.agentId(), chat.roles());
            if (owner == null || owner.user() != actor || !Objects.equals(employee.businessUserId(), owner.businessUser())
                    || result.containsKey(owner.key())) continue;
            var response = runtime.listAgents(null, chat.projectCode());
            if (response == null || !response.getStatusCode().is2xxSuccessful())
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            var agent = PlatformEmbedAgentLookup.find(response.getBody(), chat.projectCode(), chat.agentId()).orElse(null);
            if (agent == null || !Boolean.TRUE.equals(agent.get("enabled"))
                    || !(agent.get("activeConfigVersionId") instanceof Number ver) || ver.longValue() <= 0
                    || !allows(agent.get("allowedRolesJson"), chat.roles())) continue;
            String name = agent.get("name") instanceof String label ? label : chat.agentId();
            result.put(owner.key(), new Grant(owner, chat, ver.longValue(), name));
        }
        return result;
    }

    private boolean allows(Object value, List<String> roles) {
        if (value == null || "".equals(value)) return true;
        if (!(value instanceof String raw)) return false;
        try {
            List<String> allowed = json.readValue(raw, new TypeReference<>() {});
            return allowed != null && (allowed.isEmpty() || allowed.stream().anyMatch(role ->
                    StringUtils.hasText(role) && roles.contains(role)));
        } catch (Exception invalid) { return false; }
    }
}
