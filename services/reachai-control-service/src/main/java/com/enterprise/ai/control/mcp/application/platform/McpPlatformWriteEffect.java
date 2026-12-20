package com.enterprise.ai.control.mcp.application.platform;

/** Classify the actual effects of operations routed through reachai_write_draft. */
enum McpPlatformWriteEffect {
    DRAFT, IMMEDIATE, TRIGGER, REVOKE_OR_DELETE;

    static McpPlatformWriteEffect of(String name) {
        return switch (name) {
            case "reachai_mcp_publication_create", "reachai_mcp_publication_add_item", "reachai_mcp_publication_remove_item",
                 "reachai_workflow_create_draft", "reachai_workflow_save_patch", "reachai_agent_learned_flow_draft_create",
                 "reachai_agent_save_draft", "reachai_agent_copy_version_to_draft" -> DRAFT;
            case "reachai_memory_erasure_retry", "reachai_my_memory_forget", "reachai_my_ai_connection_revoke",
                 "reachai_mcp_employee_connection_revoke", "reachai_registry_instances_purge_offline" -> REVOKE_OR_DELETE;
            case "reachai_knowledge_import_job_submit", "reachai_knowledge_import_job_retry", "reachai_knowledge_chunk_reembed",
                 "reachai_knowledge_import_file_reparse", "reachai_business_index_rebuild", "reachai_business_system_rescan",
                 "reachai_business_system_sdk_access_check", "reachai_business_system_sdk_sync_scan",
                 "reachai_ai_coding_task_verify", "reachai_model_catalog_sync", "reachai_automation_run_now",
                 "reachai_automation_occurrence_retry", "reachai_eval_experiment_create" -> TRIGGER;
            case "reachai_mcp_publication_rename", "reachai_my_memory_save", "reachai_my_memory_update",
                 "reachai_my_memory_group_change", "reachai_knowledge_base_create", "reachai_business_index_create",
                 "reachai_http_apis_upload", "reachai_api_market_select", "reachai_api_market_integration_disable",
                 "reachai_business_capability_group_save", "reachai_business_capability_classification_replace",
                 "reachai_http_api_accept", "reachai_page_workbench_page_create", "reachai_page_workbench_finding_mark",
                 "reachai_registry_instance_status", "reachai_ai_coding_task_create", "reachai_ai_coding_task_cancel",
                 "reachai_ai_coding_question_answer", "reachai_ai_coding_task_claim", "reachai_ai_coding_task_heartbeat",
                 "reachai_ai_coding_task_event", "reachai_ai_coding_task_ask", "reachai_ai_coding_task_artifact",
                 "reachai_project_onboarding_start", "reachai_retrofit_record", "reachai_onboarding_checkpoint_report",
                 "reachai_skill_package_import", "reachai_skill_capture_create", "reachai_model_catalog_settings_update",
                 "reachai_skill_market_import", "reachai_automation_pause", "reachai_automation_occurrence_cancel",
                 "reachai_eval_dataset_create", "reachai_eval_dataset_version_create", "reachai_eval_dataset_version_from_trace",
                 "reachai_eval_dataset_version_from_feedback", "reachai_eval_evaluator_suite_create", "reachai_eval_experiment_cancel",
                 "reachai_run_workflow_candidate_create", "reachai_workflow_credential_create", "reachai_workflow_debug_session_cancel",
                 "reachai_agent_knowledge_qa_prepare", "reachai_agent_create" -> IMMEDIATE;
            default -> throw new IllegalArgumentException("Missing platform write effect: " + name);
        };
    }
}
