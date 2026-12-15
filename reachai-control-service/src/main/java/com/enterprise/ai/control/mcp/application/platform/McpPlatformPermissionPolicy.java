package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformConsolePermissionPolicy;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.Tool;

import java.util.Set;

/**
 * Tool-level permission and execution-mode classification rules for Platform MCP connections.
 */
final class McpPlatformPermissionPolicy {

    static final Set<String> INVOCATION_TOOLS = Set.of("reachai_business_method_invocation_context",
            "reachai_business_method_invoke_read_only", "reachai_business_method_invocation_get",
            "reachai_business_method_request_write", "reachai_business_method_execute_approved",
            "reachai_http_api_invoke_read_only", "reachai_http_api_request_write", "reachai_http_api_execute_approved",
            "reachai_http_api_invocation_get");
    static final Set<String> GLOBAL_KNOWLEDGE_TOOLS = Set.of("reachai_business_indexes_list",
            "reachai_business_index_get", "reachai_business_index_stats", "reachai_business_index_search");
    static final Set<String> WORKFLOW_TRIAL_TOOLS = Set.of("reachai_workflow_trial_read_only", "reachai_workflow_trial_status");
    static final Set<String> READ_ONLY_TRIAL_TOOLS = Set.of("reachai_workflow_trial_read_only",
            "reachai_business_method_invoke_read_only", "reachai_http_api_invoke_read_only");
    static final Set<String> AGENT_RELEASE_TOOLS = Set.of("reachai_agent_request_publish", "reachai_agent_execute_approved_publish");
    static final Set<String> APPROVAL_TOOLS = Set.of("reachai_business_method_request_write", "reachai_business_method_execute_approved",
            "reachai_http_api_request_write", "reachai_http_api_execute_approved", "reachai_agent_request_publish", "reachai_agent_execute_approved_publish",
            "reachai_workflow_request_publish", "reachai_workflow_execute_approved_publish",
            "reachai_knowledge_settings_request_save", "reachai_knowledge_settings_execute_approved_save",
            "reachai_workflow_page_assistant_request_sync", "reachai_workflow_page_assistant_execute_approved_sync",
            "reachai_workflow_request_rollback", "reachai_workflow_execute_approved_rollback",
            "reachai_knowledge_import_job_request_commit", "reachai_knowledge_import_job_execute_approved_commit",
            "reachai_knowledge_import_job_request_cancel", "reachai_knowledge_import_job_execute_approved_cancel",
            "reachai_skill_version_request_review", "reachai_skill_version_request_lifecycle", "reachai_skill_version_execute_approved_change",
            "reachai_tool_acl_request_change", "reachai_tool_acl_execute_approved_change", "reachai_tool_acl_request_batch_grant",
            "reachai_business_index_request_change", "reachai_business_index_execute_approved_change",
            "reachai_agent_request_lifecycle_change", "reachai_agent_execute_approved_lifecycle_change",
            "reachai_http_api_connection_request_change", "reachai_http_api_connection_execute_approved_change",
            "reachai_business_system_request_change", "reachai_business_system_request_credential", "reachai_business_system_execute_approved_change",
            "reachai_onboarding_enrollment_request", "reachai_onboarding_enrollment_execute",
            "reachai_knowledge_chunk_request_change", "reachai_knowledge_chunk_execute_approved_change",
            "reachai_model_request_change", "reachai_model_execute_approved_change",
            "reachai_model_provider_account_request_change", "reachai_model_provider_account_execute_approved_change",
            "reachai_mcp_publication_request_change", "reachai_mcp_publication_execute_approved_change",
            "reachai_automation_request_change", "reachai_automation_execute_approved_change",
            "reachai_run_request_replay", "reachai_run_execute_approved_replay",
            "reachai_account_request_change", "reachai_account_execute_approved_change",
            "reachai_identity_mapping_request_change", "reachai_identity_mapping_execute_approved_change",
            "reachai_knowledge_request_delete", "reachai_knowledge_execute_approved_delete",
            "reachai_capability_change_request_review", "reachai_capability_change_execute_approved_review",
            "reachai_embed_request_change", "reachai_embed_execute_approved_change",
            "reachai_workflow_credential_request_change", "reachai_workflow_credential_execute_approved_change",
            "reachai_memory_erasure_request_create", "reachai_memory_erasure_execute_approved_create",
            "reachai_agent_workflow_request_publish", "reachai_agent_workflow_execute_approved_publish",
            "reachai_page_workflow_delivery_request", "reachai_page_workflow_delivery_execute_approved",
            "reachai_prompt_request_change", "reachai_prompt_execute_approved_change",
            "reachai_skill_request_metadata_update", "reachai_skill_execute_approved_metadata_update",
            "reachai_skill_request_author", "reachai_skill_execute_approved_author",
            "reachai_skill_version_request_edit", "reachai_skill_version_execute_approved_edit",
            "reachai_model_price_request_update", "reachai_model_price_execute_approved_update",
            "reachai_model_connection_request_create", "reachai_model_connection_execute_approved_create",
            "reachai_model_template_request_create", "reachai_model_template_execute_approved_create",
            "reachai_page_copilot_request_provision", "reachai_page_copilot_execute_approved_provision",
            "reachai_mcp_usage_activity_request_generate", "reachai_mcp_usage_activity_execute_approved_generate",
            "reachai_business_user_request_update", "reachai_business_user_execute_approved_update",
            "reachai_workflow_sdk_param_request_update", "reachai_workflow_sdk_param_execute_approved_update",
            "reachai_workflow_external_api_key_request_revoke", "reachai_workflow_external_api_key_execute_approved_revoke");
    static final Set<String> KNOWLEDGE_IMPORT_WRITE_TOOLS = Set.of("reachai_knowledge_import_job_retry", "reachai_knowledge_import_file_reparse",
            "reachai_knowledge_import_job_request_commit", "reachai_knowledge_import_job_execute_approved_commit",
            "reachai_knowledge_import_job_request_cancel", "reachai_knowledge_import_job_execute_approved_cancel");
    static final Set<String> PAGE_ASSISTANT_SYNC_TOOLS = Set.of("reachai_workflow_page_assistant_context",
            "reachai_workflow_page_assistant_request_sync", "reachai_workflow_page_assistant_execute_approved_sync");
    static final Set<String> OPEN_WORLD_TOOLS = Set.of("reachai_workflow_trial_read_only",
            "reachai_business_method_invoke_read_only", "reachai_business_method_execute_approved",
            "reachai_http_api_invoke_read_only", "reachai_http_api_execute_approved");

    private McpPlatformPermissionPolicy() {
    }

    static boolean allowed(ConnectionIdentity identity, Tool tool) {
        if (identity == null || identity.session() == null || identity.session().user() == null) return false;
        if (tool.name().startsWith("reachai_ai_coding_")) {
            return PlatformPermissions.PLATFORM_READ.equals(tool.permission())
                    ? hasPermission(identity, PlatformPermissions.PLATFORM_READ) || hasPermission(identity, PlatformPermissions.WORKFLOW_READ)
                    : hasPermission(identity, PlatformPermissions.PLATFORM_WRITE) || hasPermission(identity, PlatformPermissions.WORKFLOW_WRITE);
        }
        if (Set.of("reachai_prompts_list", "reachai_prompt_get", "reachai_prompt_versions",
                "reachai_prompt_diff", "reachai_prompt_render",
                "reachai_project_store_namespaces", "reachai_project_store_search", "reachai_project_store_get")
                .contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.PLATFORM_READ)
                    || hasPermission(identity, PlatformPermissions.WORKFLOW_READ)
                    || hasPermission(identity, PlatformPermissions.AGENT_READ);
        }
        if (Set.of("reachai_prompt_request_change", "reachai_prompt_execute_approved_change").contains(tool.name())) {
            boolean canRead = hasPermission(identity, PlatformPermissions.PLATFORM_READ)
                    || hasPermission(identity, PlatformPermissions.WORKFLOW_READ)
                    || hasPermission(identity, PlatformPermissions.AGENT_READ);
            boolean canWrite = hasPermission(identity, PlatformPermissions.PLATFORM_WRITE)
                    || hasPermission(identity, PlatformPermissions.WORKFLOW_WRITE)
                    || hasPermission(identity, PlatformPermissions.AGENT_WRITE);
            return canRead && canWrite;
        }
        if (tool.name().startsWith("reachai_workflow_execution_")) {
            return hasPermission(identity, PlatformPermissions.RUNOPS_READ)
                    || hasPermission(identity, PlatformPermissions.WORKFLOW_READ);
        }
        if (Set.of("reachai_knowledge_settings_preview", "reachai_knowledge_settings_request_save", "reachai_knowledge_settings_execute_approved_save").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.KNOWLEDGE_READ) && hasPermission(identity, PlatformPermissions.KNOWLEDGE_WRITE);
        }
        if ("reachai_upload_get".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.KNOWLEDGE_WRITE) || hasPermission(identity, PlatformPermissions.SKILL_IMPORT);
        }
        if ("reachai_projects_list".equals(tool.name())) {
            return PlatformConsolePermissionPolicy.ruleFor("/api/scan-projects")
                    .map(rule -> PlatformConsolePermissionPolicy.admits(rule, "GET", "/api/scan-projects", identity.session()))
                    .orElse(false);
        }
        if (INVOCATION_TOOLS.contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.PLATFORM_READ)
                    && hasPermission(identity, PlatformPermissions.CAPABILITY_INVOKE);
        }
        if (WORKFLOW_TRIAL_TOOLS.contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.WORKFLOW_DEBUG)
                    && hasPermission(identity, PlatformPermissions.CAPABILITY_INVOKE);
        }
        if (AGENT_RELEASE_TOOLS.contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.AGENT_READ) && hasPermission(identity, PlatformPermissions.AGENT_PUBLISH);
        }
        if ("reachai_agent_sdk_readiness".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.AGENT_READ)
                    && hasPermission(identity, PlatformPermissions.WORKFLOW_READ)
                    && hasPermission(identity, PlatformPermissions.PLATFORM_READ);
        }
        if ("reachai_agent_sdk_registration_attempts".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.AGENT_READ)
                    && hasPermission(identity, PlatformPermissions.PLATFORM_READ);
        }
        if ("reachai_http_egress_hosts_list".equals(tool.name())) {
            return identity.session().permissions().contains(PlatformPermissions.ALL)
                    || identity.session().hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN);
        }
        if ("reachai_page_action_effect_review_get".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.EMBED_READ)
                    && hasPermission(identity, PlatformPermissions.EMBED_MANAGE)
                    && hasPermission(identity, PlatformPermissions.WORKFLOW_PUBLISH);
        }
        if ("reachai_personal_memory_identity_links".equals(tool.name())) {
            return identity.session().permissions().contains(PlatformPermissions.ALL)
                    || (identity.session().hasGlobalPermission(PlatformPermissions.BUSINESS_USER_MANAGE)
                        && identity.session().hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN));
        }
        if (Set.of("reachai_eval_evaluator_suites", "reachai_eval_evaluator_suite_create").contains(tool.name())) {
            return identity.session().permissions().contains(PlatformPermissions.ALL)
                    || identity.session().hasGlobalPermission(PlatformPermissions.AGENT_EVALUATE);
        }
        if (Set.of("reachai_page_copilot_request_provision", "reachai_page_copilot_execute_approved_provision").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.PLATFORM_READ)
                    && hasPermission(identity, PlatformPermissions.PLATFORM_WRITE)
                    && hasPermission(identity, PlatformPermissions.AGENT_READ)
                    && hasPermission(identity, PlatformPermissions.AGENT_WRITE)
                    && hasPermission(identity, PlatformPermissions.AGENT_PUBLISH);
        }
        if (Set.of("reachai_mcp_usage_activity_request_generate", "reachai_mcp_usage_activity_execute_approved_generate").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.MCP_HUB_READ)
                    && (hasPermission(identity, PlatformPermissions.MCP_WRITE_APPROVAL_MANAGE)
                        || hasPermission(identity, PlatformPermissions.MCP_EMPLOYEE_CONNECTION_MANAGE));
        }
        if (Set.of("reachai_business_user_request_update", "reachai_business_user_execute_approved_update").contains(tool.name())) {
            return identity.session().permissions().contains(PlatformPermissions.ALL)
                    || (identity.session().hasGlobalPermission(PlatformPermissions.BUSINESS_USER_READ)
                        && identity.session().hasGlobalPermission(PlatformPermissions.BUSINESS_USER_MANAGE));
        }
        if (Set.of("reachai_workflow_sdk_param_request_update", "reachai_workflow_sdk_param_execute_approved_update").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.WORKFLOW_READ)
                    && hasPermission(identity, PlatformPermissions.WORKFLOW_WRITE);
        }
        if (Set.of("reachai_workflow_external_api_key_request_revoke", "reachai_workflow_external_api_key_execute_approved_revoke").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.WORKFLOW_READ)
                    && hasPermission(identity, PlatformPermissions.WORKFLOW_PUBLISH);
        }
        if ("reachai_agent_learned_flow_draft_create".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.AGENT_READ)
                    && hasPermission(identity, PlatformPermissions.AGENT_WRITE)
                    && hasPermission(identity, PlatformPermissions.WORKFLOW_READ)
                    && hasPermission(identity, PlatformPermissions.WORKFLOW_WRITE);
        }
        if (PAGE_ASSISTANT_SYNC_TOOLS.contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.WORKFLOW_READ) && hasPermission(identity, PlatformPermissions.WORKFLOW_WRITE);
        }
        if (Set.of("reachai_workflow_request_publish", "reachai_workflow_execute_approved_publish",
                "reachai_workflow_request_rollback", "reachai_workflow_execute_approved_rollback").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.WORKFLOW_READ) && hasPermission(identity, PlatformPermissions.WORKFLOW_PUBLISH);
        }
        if (Set.of("reachai_skill_market_probe", "reachai_skill_market_import",
                "reachai_skill_request_author", "reachai_skill_execute_approved_author",
                "reachai_skill_version_request_edit", "reachai_skill_version_execute_approved_edit").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.SKILL_READ) && hasPermission(identity, PlatformPermissions.SKILL_IMPORT);
        }
        if (Set.of("reachai_skill_request_metadata_update", "reachai_skill_execute_approved_metadata_update").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.SKILL_READ)
                    && (hasPermission(identity, PlatformPermissions.SKILL_IMPORT) || hasPermission(identity, PlatformPermissions.SKILL_PUBLISH));
        }
        if ("reachai_skill_version_request_review".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.SKILL_READ) && hasPermission(identity, PlatformPermissions.SKILL_REVIEW);
        }
        if ("reachai_skill_version_request_lifecycle".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.SKILL_READ) && hasPermission(identity, PlatformPermissions.SKILL_PUBLISH);
        }
        if ("reachai_skill_version_execute_approved_change".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.SKILL_READ)
                    && (hasPermission(identity, PlatformPermissions.SKILL_REVIEW) || hasPermission(identity, PlatformPermissions.SKILL_PUBLISH));
        }
        if (Set.of("reachai_model_test", "reachai_model_test_draft", "reachai_model_test_connection_model",
                "reachai_model_request_change", "reachai_model_execute_approved_change",
                "reachai_model_price_request_update", "reachai_model_price_execute_approved_update",
                "reachai_model_connection_request_create", "reachai_model_connection_execute_approved_create",
                "reachai_model_template_request_create", "reachai_model_template_execute_approved_create",
                "reachai_model_provider_discover_draft").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.MODEL_READ) && hasPermission(identity, PlatformPermissions.MODEL_MANAGE);
        }
        if (Set.of("reachai_model_provider_account_models", "reachai_model_provider_account_request_change",
                "reachai_model_provider_account_execute_approved_change", "reachai_model_catalog_settings_update",
                "reachai_model_catalog_sync").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.MODEL_READ)
                    && identity.session().hasGlobalPermission(PlatformPermissions.MODEL_MANAGE);
        }
        if (tool.name().startsWith("reachai_embed_")) {
            return identity.session().hasGlobalPermission(PlatformPermissions.EMBED_READ)
                    && (!Set.of("reachai_embed_request_change", "reachai_embed_execute_approved_change").contains(tool.name())
                        || identity.session().hasGlobalPermission(PlatformPermissions.EMBED_MANAGE));
        }
        if ("reachai_runtime_user_mappings".equals(tool.name())) {
            return identity.session().hasGlobalPermission(PlatformPermissions.RUNTIME_USER_MAPPING_MANAGE);
        }
        if (Set.of("reachai_identity_mapping_request_change", "reachai_identity_mapping_execute_approved_change").contains(tool.name())) {
            return identity.session().hasGlobalPermission(PlatformPermissions.RUNTIME_USER_MAPPING_MANAGE)
                    || identity.session().hasGlobalPermission(PlatformPermissions.BUSINESS_USER_READ)
                    && identity.session().hasGlobalPermission(PlatformPermissions.BUSINESS_USER_MANAGE);
        }
        if (Set.of("reachai_business_users", "reachai_business_user_identities").contains(tool.name())) {
            return identity.session().hasGlobalPermission(PlatformPermissions.BUSINESS_USER_READ);
        }
        if (tool.name().startsWith("reachai_account") || Set.of("reachai_roles_list", "reachai_permissions_list").contains(tool.name())) {
            return identity.session().hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN);
        }
        if (Set.of("reachai_run_request_replay", "reachai_run_execute_approved_replay").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.RUNOPS_READ) && hasPermission(identity, PlatformPermissions.RUNOPS_OPERATE);
        }
        if (Set.of("reachai_automation_pause", "reachai_automation_request_change", "reachai_automation_execute_approved_change").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.AUTOMATION_READ) && hasPermission(identity, PlatformPermissions.AUTOMATION_WRITE);
        }
        if (Set.of("reachai_automation_run_now", "reachai_automation_occurrence_retry", "reachai_automation_occurrence_cancel").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.AUTOMATION_READ) && hasPermission(identity, PlatformPermissions.AUTOMATION_OPERATE);
        }
        if (Set.of("reachai_mcp_publication_request_change", "reachai_mcp_publication_execute_approved_change").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.MCP_HUB_READ)
                    && (hasPermission(identity, PlatformPermissions.MCP_PUBLICATION_MANAGE) || hasPermission(identity, PlatformPermissions.MCP_CREDENTIAL_MANAGE));
        }
        if (Set.of("reachai_mcp_publication_create", "reachai_mcp_publication_rename", "reachai_mcp_publication_add_item",
                "reachai_mcp_publication_remove_item").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.MCP_HUB_READ) && hasPermission(identity, PlatformPermissions.MCP_PUBLICATION_MANAGE);
        }
        if (tool.name().matches("reachai_business_system_(request|execute_approved)_.*")) {
            return hasPermission(identity, PlatformPermissions.PLATFORM_READ) && hasPermission(identity, PlatformPermissions.PLATFORM_WRITE);
        }
        if (Set.of("reachai_tool_acl_request_change", "reachai_tool_acl_execute_approved_change", "reachai_tool_acl_request_batch_grant").contains(tool.name())) {
            return hasPermission(identity, PlatformPermissions.TOOL_ACL_READ) && hasPermission(identity, PlatformPermissions.TOOL_ACL_MANAGE);
        }
        if (KNOWLEDGE_IMPORT_WRITE_TOOLS.contains(tool.name()) || tool.name().startsWith("reachai_knowledge_chunk_")
                || Set.of("reachai_knowledge_base_create", "reachai_knowledge_request_delete", "reachai_knowledge_execute_approved_delete").contains(tool.name())
                || "reachai_knowledge_import_job_submit".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.KNOWLEDGE_READ) && hasPermission(identity, PlatformPermissions.KNOWLEDGE_WRITE);
        }
        if (tool.name().startsWith("reachai_capability_change_")) {
            return hasPermission(identity, PlatformPermissions.PLATFORM_READ) && hasPermission(identity, PlatformPermissions.PLATFORM_WRITE);
        }
        if (tool.name().startsWith("reachai_http_api_connection_") && !"reachai_http_api_connection_get".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.PLATFORM_READ) && hasPermission(identity, PlatformPermissions.PLATFORM_WRITE);
        }
        if ("reachai_mcp_employee_connection_revoke".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.MCP_HUB_READ) && (hasPermission(identity, PlatformPermissions.MCP_EMPLOYEE_CONNECTION_MANAGE)
                    || hasPermission(identity, PlatformPermissions.MCP_CREDENTIAL_MANAGE));
        }
        if ("reachai_a2a_task_payload".equals(tool.name())) {
            return hasPermission(identity, PlatformPermissions.A2A_HUB_READ) && hasPermission(identity, PlatformPermissions.A2A_HUB_PAYLOAD_READ);
        }
        if (Set.of("reachai_business_index_create", "reachai_business_index_rebuild", "reachai_business_index_request_change",
                "reachai_business_index_execute_approved_change").contains(tool.name())) {
            return identity.session().hasGlobalPermission(PlatformPermissions.KNOWLEDGE_READ)
                    && identity.session().hasGlobalPermission(PlatformPermissions.KNOWLEDGE_WRITE);
        }
        if (GLOBAL_KNOWLEDGE_TOOLS.contains(tool.name()) || "reachai_knowledge_dependencies".equals(tool.name())) {
            return identity.session().hasGlobalPermission(PlatformPermissions.KNOWLEDGE_READ);
        }
        return tool.permission() == null || hasPermission(identity, tool.permission());
    }

    private static boolean hasPermission(ConnectionIdentity identity, String permission) {
        return identity.session().permissions().contains(PlatformPermissions.ALL)
                || identity.session().permissions().contains(permission);
    }
}
