package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.identity.PlatformAiApprovalService.ApprovalView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;

import static com.enterprise.ai.control.identity.PlatformAiApprovalService.*;

/** Only review contracts understood by the isolated card may leave the console. Unknown versions fail closed. */
@Component
@RequiredArgsConstructor
public class PlatformAiCardPolicy {
    private final ObjectMapper json;
    private static final Set<String> CARD_ACTIONS = Set.of(REGISTRY_ENROLLMENT, TOOL_ACL_CHANGE,
            CAPABILITY_CHANGE_REVIEW, WORKFLOW_PUBLISH, AGENT_PUBLISH);

    /** Discovery uses metadata only. The paired owner must still validate the frozen contract. */
    public static boolean supports(String action) {
        return action != null && CARD_ACTIONS.contains(action);
    }

    void check(ApprovalView row) {
        if (!supports(row.action()) || !(row.arguments() instanceof Map<?, ?>) || row.invocationId() == null || row.requestDigest() == null
                || !row.requestDigest().matches("[0-9a-f]{64}")) throw unsupported();
        JsonNode data = json.valueToTree(row.arguments());
        if (!row.invocationId().equals(data.path("invocationId").textValue())) throw unsupported();
        var version = data.path("contractVersion");
        boolean v1 = version.isIntegralNumber() && version.canConvertToInt() && version.intValue() == 1;
        boolean valid = switch (row.action()) {
            case REGISTRY_ENROLLMENT -> v1 && row.frozenProjectCode() != null
                    && row.frozenProjectCode().equals(data.path("projectCode").textValue())
                    && data.path("ttlHours").isInt() && data.path("ttlHours").intValue() == 72;
            case TOOL_ACL_CHANGE -> v1 && acl(row.subject(), data);
            case CAPABILITY_CHANGE_REVIEW -> v1 && capability(row.subject(), data);
            case WORKFLOW_PUBLISH -> v1 && workflow(row.subject(), data);
            case AGENT_PUBLISH -> v1 && agent(row.subject(), data);
            default -> false;
        };
        if (!valid) throw unsupported();
    }

    private boolean acl(String subject, JsonNode data) {
        var after = data.path("after");
        var before = data.path("before");
        String operation = data.path("operation").asText();
        if ("BATCH_GRANT".equals(operation)) {
            return "TOOL_ACL:BATCH".equals(subject) && data.path("overwritten").isArray() && text(after, "roleCode")
                    && Set.of("ALLOW", "DENY").contains(after.path("permission").asText())
                    && after.path("targets").isArray() && !after.path("targets").isEmpty()
                    && all(after.path("targets"), item -> text(item, "name") && text(item, "kind"));
        }
        if ("CREATE".equals(operation)) return "TOOL_ACL:NEW".equals(subject) && !data.hasNonNull("before") && text(after, "roleCode");
        if (!id(data.path("aclId")) || !subject.equals("TOOL_ACL:" + data.get("aclId")) || !before.has("updatedAt")) return false;
        return switch (operation) {
            case "UPDATE" -> text(after, "roleCode");
            case "TOGGLE" -> after.path("enabled").isBoolean();
            case "DELETE" -> !data.hasNonNull("after");
            default -> false;
        };
    }

    private boolean capability(String subject, JsonNode data) {
        var change = data.path("change");
        return text(data, "projectCode") && id(data.path("diffItemId"))
                && subject.equals("CAPABILITY_CHANGE:" + data.path("projectCode").asText() + ":" + data.get("diffItemId"))
                && Set.of("APPLY", "IGNORE", "ROLLBACK").contains(data.path("action").asText())
                && data.get("diffItemId").equals(change.get("id")) && data.get("projectCode").equals(change.get("projectCode"))
                && text(change, "qualifiedName") && text(change, "changeType");
    }

    private boolean workflow(String subject, JsonNode data) {
        return text(data, "workflowId") && subject.equals("WORKFLOW:" + data.path("workflowId").asText())
                && data.get("workflowId").equals(data.path("definition").get("id")) && text(data, "version")
                && text(data, "baseRevision") && data.path("publicationDigest").asText().matches("[0-9a-f]{64}")
                && data.has("activeVersionId") && data.has("projectCode") && data.has("projectId")
                && data.get("projectCode").equals(data.path("definition").get("projectCode"))
                && data.get("projectId").equals(data.path("definition").get("projectId"))
                && parse(data.path("publishedGraph").asText()).isObject();
    }

    private boolean agent(String subject, JsonNode data) {
        var base = data.path("snapshot");
        var identity = data.path("identity");
        var review = data.path("businessReview");
        var roles = parse(identity.path("allowedRolesJson").asText("[]"));
        return text(data, "agentId") && subject.equals("AGENT:" + data.path("agentId").asText())
                && "DRAFT".equals(base.path("status").asText()) && data.get("agentId").equals(base.get("agentId"))
                && id(data.path("configVersionId")) && data.get("configVersionId").equals(base.get("id"))
                && data.path("baseRevision").asText().matches("[0-9a-f]{64}")
                && data.path("workflowVersions").isObject() && all(data.path("workflowVersions"), PlatformAiCardPolicy::id)
                && data.has("activeConfigVersionId") && data.has("projectCode") && data.has("projectId")
                && text(identity, "name") && identity.path("enabled").isBoolean()
                && Set.of("PROJECT", "PUBLIC", "PRIVATE").contains(identity.path("visibility").asText())
                && roles.isArray() && all(roles, JsonNode::isTextual)
                && ("PROJECT_CAPABILITIES".equals(base.path("toolCatalogMode").asText())
                    ? review.path("digest").asText().matches("[a-f0-9]{64}")
                        && Set.of("selected", "writes", "removed").stream().allMatch(k -> review.path(k).isArray()
                            && all(review.path(k), n -> n.isTextual() && !n.textValue().isBlank()))
                    : !data.hasNonNull("businessReview"));
    }

    private JsonNode parse(String value) {
        try {
            JsonNode parsed = json.readTree(value);
            if (parsed == null) throw unsupported();
            return parsed;
        }
        catch (java.io.IOException e) { throw unsupported(); }
    }

    private static boolean text(JsonNode data, String key) {
        return data.path(key).isTextual() && !data.get(key).textValue().isBlank();
    }

    private static boolean id(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0 && value.longValue() <= 9007199254740991L;
    }

    private static boolean all(JsonNode node, java.util.function.Predicate<JsonNode> predicate) {
        return StreamSupport.stream(node.spliterator(), false).allMatch(predicate);
    }

    private static ResponseStatusException unsupported() {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "此申请需在工作台核对");
    }
}
