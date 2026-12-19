package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiApprovalService.ApprovalView;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.Tool;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.enterprise.ai.control.identity.PlatformAiApprovalService.*;
import static com.enterprise.ai.control.mcp.application.platform.McpPlatformPermissionPolicy.allowed;

/** Route only from the approval owner's metadata. The existing claim still verifies and consumes it. */
final class McpPlatformApprovalRoutes {
    private McpPlatformApprovalRoutes() {}

    record Route(String action, Pattern subject, String executor, List<String> requests) {
        boolean matches(ApprovalView view) {
            return action.equals(view.action()) && view.subject() != null && !view.subject().isBlank()
                    && (subject == null || subject.matcher(view.subject()).matches());
        }
    }

    private static Route route(String action, String subject, String executor, String... requests) {
        return new Route(action, subject == null ? null : Pattern.compile(subject), executor, List.of(requests));
    }

    static final List<Route> ROUTES = List.of(
            route(TOOL_ACL_CHANGE, null,
                    "reachai_tool_acl_execute_approved_change", "reachai_tool_acl_request_change", "reachai_tool_acl_request_batch_grant"),
            route(MCP_PUBLICATION_CHANGE, null,
                    "reachai_mcp_publication_execute_approved_change", "reachai_mcp_publication_request_change"),
            route(ACCOUNT_CHANGE, null,
                    "reachai_account_execute_approved_change", "reachai_account_request_change"),
            route(IDENTITY_MAPPING_CHANGE, null,
                    "reachai_identity_mapping_execute_approved_change", "reachai_identity_mapping_request_change"),
            route(MEMORY_ERASURE_REQUEST, null,
                    "reachai_memory_erasure_execute_approved_create", "reachai_memory_erasure_request_create"),
            route(KNOWLEDGE_SETTINGS_WRITE, null,
                    "reachai_knowledge_settings_execute_approved_save", "reachai_knowledge_settings_request_save"),
            route(KNOWLEDGE_IMPORT_COMMIT, null,
                    "reachai_knowledge_import_job_execute_approved_commit", "reachai_knowledge_import_job_request_commit"),
            route(KNOWLEDGE_IMPORT_CANCEL, null,
                    "reachai_knowledge_import_job_execute_approved_cancel", "reachai_knowledge_import_job_request_cancel"),
            route(KNOWLEDGE_CHUNK_CHANGE, null,
                    "reachai_knowledge_chunk_execute_approved_change", "reachai_knowledge_chunk_request_change"),
            route(KNOWLEDGE_DELETE, null,
                    "reachai_knowledge_execute_approved_delete", "reachai_knowledge_request_delete"),
            route(BUSINESS_INDEX_CHANGE, null,
                    "reachai_business_index_execute_approved_change", "reachai_business_index_request_change"),
            route(BUSINESS_SYSTEM_CHANGE, null,
                    "reachai_business_system_execute_approved_change", "reachai_business_system_request_change", "reachai_business_system_request_credential"),
            route(BUSINESS_METHOD_WRITE, null,
                    "reachai_business_method_execute_approved", "reachai_business_method_request_write"),
            route(CAPABILITY_CHANGE_REVIEW, null,
                    "reachai_capability_change_execute_approved_review", "reachai_capability_change_request_review"),
            route(HTTP_API_WRITE, null,
                    "reachai_http_api_execute_approved", "reachai_http_api_request_write"),
            route(HTTP_API_CONNECTION_CHANGE, null,
                    "reachai_http_api_connection_execute_approved_change", "reachai_http_api_connection_request_change"),
            route(EMBED_CHANGE, null,
                    "reachai_embed_execute_approved_change", "reachai_embed_request_change"),
            route(REGISTRY_ENROLLMENT, null,
                    "reachai_onboarding_enrollment_execute", "reachai_onboarding_enrollment_request"),
            route(MODEL_INSTANCE_CHANGE, "MODEL_INSTANCE:.+",
                    "reachai_model_execute_approved_change", "reachai_model_request_change"),
            route(MODEL_PROVIDER_ACCOUNT_CHANGE, null,
                    "reachai_model_provider_account_execute_approved_change", "reachai_model_provider_account_request_change"),
            route(SKILL_VERSION_GOVERNANCE, "SKILL:[0-9]+:VERSION:[0-9]+",
                    "reachai_skill_version_execute_approved_change", "reachai_skill_version_request_review", "reachai_skill_version_request_lifecycle"),
            route(AUTOMATION_CHANGE, null,
                    "reachai_automation_execute_approved_change", "reachai_automation_request_change"),
            route(RUN_REPLAY, null,
                    "reachai_run_execute_approved_replay", "reachai_run_request_replay"),
            route(WORKFLOW_CREDENTIAL_CHANGE, null,
                    "reachai_workflow_credential_execute_approved_change", "reachai_workflow_credential_request_change"),
            route(AGENT_WORKFLOW_PUBLISH, null,
                    "reachai_agent_workflow_execute_approved_publish", "reachai_agent_workflow_request_publish"),
            route(PAGE_WORKFLOW_DELIVERY, null,
                    "reachai_page_workflow_delivery_execute_approved", "reachai_page_workflow_delivery_request"),
            route(AGENT_LIFECYCLE_CHANGE, null,
                    "reachai_agent_execute_approved_lifecycle_change", "reachai_agent_request_lifecycle_change"),
            route(WORKFLOW_PUBLISH, "WORKFLOW:.+",
                    "reachai_workflow_execute_approved_publish", "reachai_workflow_request_publish"),
            route(WORKFLOW_ROLLBACK, null,
                    "reachai_workflow_execute_approved_rollback", "reachai_workflow_request_rollback"),
            route(PAGE_ASSISTANT_SYNC, null,
                    "reachai_workflow_page_assistant_execute_approved_sync", "reachai_workflow_page_assistant_request_sync"),
            route(AGENT_PUBLISH, null,
                    "reachai_agent_execute_approved_publish", "reachai_agent_request_publish"),
            route(PROMPT_REGISTRY_CHANGE, null,
                    "reachai_prompt_execute_approved_change", "reachai_prompt_request_change"),
            route(SKILL_VERSION_GOVERNANCE, "SKILL:[0-9]+:METADATA",
                    "reachai_skill_execute_approved_metadata_update", "reachai_skill_request_metadata_update"),
            route(SKILL_VERSION_GOVERNANCE, "SKILL:AUTHOR:.+:.+",
                    "reachai_skill_execute_approved_author", "reachai_skill_request_author"),
            route(SKILL_VERSION_GOVERNANCE, "SKILL:[0-9]+:EDIT:[0-9]+",
                    "reachai_skill_version_execute_approved_edit", "reachai_skill_version_request_edit"),
            route(MODEL_INSTANCE_CHANGE, "MODEL_PRICE:.+",
                    "reachai_model_price_execute_approved_update", "reachai_model_price_request_update"),
            route(MODEL_INSTANCE_CHANGE, "MODEL_CONNECTION:.+",
                    "reachai_model_connection_execute_approved_create", "reachai_model_connection_request_create"),
            route(MODEL_INSTANCE_CHANGE, "MODEL_TEMPLATE:.+",
                    "reachai_model_template_execute_approved_create", "reachai_model_template_request_create"),
            route(PAGE_COPILOT_PROVISION, null,
                    "reachai_page_copilot_execute_approved_provision", "reachai_page_copilot_request_provision"),
            route(ACTIVITY_INSIGHT_GENERATE, null,
                    "reachai_mcp_usage_activity_execute_approved_generate", "reachai_mcp_usage_activity_request_generate"),
            route(BUSINESS_USER_CHANGE, null,
                    "reachai_business_user_execute_approved_update", "reachai_business_user_request_update"),
            route(WORKFLOW_PUBLISH, "WORKFLOW_SDK_PARAM:.+",
                    "reachai_workflow_sdk_param_execute_approved_update", "reachai_workflow_sdk_param_request_update"),
            route(WORKFLOW_EXTERNAL_API_KEY_REVOKE, null,
                    "reachai_workflow_external_api_key_execute_approved_revoke", "reachai_workflow_external_api_key_request_revoke"));

    private static final Map<String, Route> BY_NAME = index();

    private static Map<String, Route> index() {
        Map<String, Route> routes = new HashMap<>();
        for (Route route : ROUTES) {
            if (routes.put(route.executor(), route) != null) throw new IllegalStateException(route.executor());
            for (String name : route.requests()) {
                if (routes.put(name, route) != null) throw new IllegalStateException(name);
            }
        }
        return Map.copyOf(routes);
    }

    static Set<String> names() { return BY_NAME.keySet(); }

    static boolean isExecute(String name) {
        Route route = name == null ? null : BY_NAME.get(name);
        return route != null && route.executor().equals(name);
    }

    static String paired(String name) {
        Route route = name == null ? null : BY_NAME.get(name);
        if (route == null) return null;
        if (!route.executor().equals(name)) return route.executor();
        return route.requests().size() == 1 ? route.requests().get(0) : null;
    }

    private static Route resolve(ConnectionIdentity identity, ApprovalView view) {
        if (view == null || !"APPROVED".equals(view.status()) || !identity.connectionId().equals(view.connectionId())) return null;
        Route result = null;
        for (Route route : ROUTES) {
            if (!route.matches(view)) continue;
            if (result != null) return null;
            result = route;
        }
        return result;
    }

    static Tool approvedTool(ConnectionIdentity identity, ApprovalView view, Map<String, Tool> tools) {
        var route = resolve(identity, view);
        Tool tool = route == null ? null : tools.get(route.executor());
        return tool != null && allowed(identity, tool) ? tool : null;
    }

    // Several executors share an action code. Reject a wrong tool before it can consume a valid approval.
    static void checkSharedAction(McpPlatformProtocolService service, ConnectionIdentity identity,
                                  String name, Map<String, Object> arguments) {
        Route route = BY_NAME.get(name);
        if (route == null || route.subject() == null || !route.executor().equals(name)) return;
        String id = McpPlatformToolSupport.requiredText(arguments, "approvalId");
        ApprovalView view = service.approvals.status(identity, id);
        if (resolve(identity, view) != route || !id.equals(view.id())) {
            throw new McpDomainException("MCP_APPROVAL_NOT_EXECUTABLE",
                    "审批未获批准或与操作不符。请在原连接用 reachai_read 查询 reachai_platform_approval_status，不要重新申请。");
        }
    }
}
