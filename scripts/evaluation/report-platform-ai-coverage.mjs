import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { buildInventory } from './inventory-human-api-operations.mjs'

// Each link means a related AI tool exists, not that the entire human task is
// equivalent. Restrictions and unrepresented options remain visible here.
export const LINKS = [
  ['GET', '/api/ai-assist/artifacts/manifest', 'reachai_onboarding_resources', '读取首次注册所需的 SDK 制品与接入工具包；公开地址从 MCP 请求推导'],
  ['GET', '/api/knowledge/bases/{}/settings-context', 'reachai_knowledge_settings_context', '读取共同设置及修订，按实际归属授权'],
  ['PUT', '/api/knowledge/bases/{}/settings-if-unchanged', 'reachai_knowledge_settings_execute_approved_save', 'AI 先申请本人审核，固定前后设置与修订；原连接执行一次'],
  ['GET', '/api/knowledge/bases', 'reachai_knowledge_bases_list', '按实际项目和工作空间授权过滤后分页'],
  ['GET', '/api/knowledge/bases/{}', 'reachai_knowledge_bases_list', '按知识库实际归属授权读取单个知识库摘要'],
  ['GET', '/api/knowledge/bases/{}/files', 'reachai_knowledge_files', '按知识库实际归属授权，AI 分页读取'],
  ['GET', '/api/knowledge/bases/{}/stats', 'reachai_knowledge_stats', '沿用同一知识库统计投影'],
  ['GET', '/api/knowledge/bases/{}/ops-dashboard', 'reachai_knowledge_dashboard', '沿用同一解析与命中面板投影'],
  ['GET', '/api/knowledge/bases/{}/hit-logs', 'reachai_knowledge_hit_logs', '支持来源和低置信度筛选，最多 200 条'],
  ['GET', '/api/knowledge/files/{}/chunks', 'reachai_knowledge_file_chunks', '根据文件实际知识库归属授权，AI 分页读取'],
  ['GET', '/api/knowledge/dependencies', 'reachai_knowledge_dependencies', '需要全局知识读取权限，仅探测依赖状态'],
  ['GET', '/model/instances', 'reachai_models_list', '按当前模型读取授权过滤后分页；返回脱敏实例，非模板或凭据管理'],
  ['GET', '/model/instances/{}', 'reachai_model_get', '按实例实际所属项目授权，连接保持脱敏'],
  ['GET', '/api/skills', 'reachai_skills_list', '按本人和项目可见范围过滤后分页'],
  ['GET', '/api/skills/access', 'reachai_skill_access', '只读导入能力和包限制'],
  ['GET', '/api/skills/{}', 'reachai_skill_get', '包含版本目录与本人可用操作'],
  ['GET', '/api/skills/bindable-versions', 'reachai_skill_bindable_versions', '仅可见且可绑定到指定项目的已发布版本，仍需保存时授权'],
  ['GET', '/api/skills/{}/versions/{}/reviews', 'reachai_skill_reviews', '只读审核记录'],
  ['GET', '/api/skills/{}/versions/{}/files', 'reachai_skill_file_preview', '复用包内相对路径校验及截断标记，路径最长 256 字符，不执行脚本'],
  ['GET', '/api/scan-projects', 'reachai_projects_list', '仅授权项目的摘要，工作空间关联可能未解析'],
  ['GET', '/api/business-methods', 'reachai_business_methods_list', '需要项目编号，支持部分筛选'],
  ['GET', '/api/business-methods/{}', 'reachai_business_method_get', '按方法标识读取'],
  ['GET', '/api/business-methods/{}/invocation-context', 'reachai_business_method_invocation_context', '需要调用权限和 ACL'],
  ['POST', '/api/business-methods/{}/invocations', 'reachai_business_method_invoke_read_only', '只读试调用；业务方法写入另经个人审核工具执行'],
  ['GET', '/api/business-method-invocations/{}', 'reachai_business_method_invocation_get', '查询原调用'],
  ['GET', '/api/apis', 'reachai_http_apis_list', '需要项目编号，支持部分筛选'],
  ['GET', '/api/apis/{}', 'reachai_http_api_get', '按 API 编号读取'],
  ['GET', '/api/apis/{}/connection', 'reachai_http_api_connection_get', '只返回连接的安全投影'],
  ['POST', '/api/apis/{}/invocations', 'reachai_http_api_invoke_read_only', '只读试调用；HTTP API 写入另经个人审核工具执行'],
  ['GET', '/api/api-invocations/{}', 'reachai_http_api_invocation_get', '需要项目编码'],
  ['GET', '/api/knowledge/biz-index/list', 'reachai_business_indexes_list', '需要全局知识读取权限'],
  ['GET', '/api/knowledge/biz-index/{}', 'reachai_business_index_get', '需要全局知识读取权限'],
  ['GET', '/api/knowledge/biz-index/{}/stats', 'reachai_business_index_stats', '需要全局知识读取权限'],
  ['GET', '/api/knowledge/biz-index/{}/failures', 'reachai_business_index_failures', '需要全局知识读取权限'],
  ['POST', '/api/knowledge/biz-index/{}/search', 'reachai_business_index_search', '需要全局知识读取权限并限制搜索参数'],
  ['GET', '/api/agents', 'reachai_agents_list', '支持项目筛选'],
  ['GET', '/api/agents/{}', 'reachai_agent_get', '按 Agent 标识读取'],
  ['GET', '/api/agents/{}/config-versions', 'reachai_agent_config_versions', '读取已授权 Agent 的配置版本'],
  ['GET', '/api/agents/{}/config-versions/{}', 'reachai_agent_config_version_get', '只读核对目标 Agent 的具体配置版本，无需复制到草稿'],
  ['GET', '/api/projects/{}/input-default-policy', 'reachai_project_input_default_policy_get', '按项目和来源读取字段声明，不查询个人选择或修改策略'],
  ['GET', '/api/agents/{}/config-versions/history', 'reachai_agent_config_versions', '按已授权 Agent 列出版本，不等同于按页读取历史'],
  ['POST', '/api/agents/{}/config-versions/{}/publication-context', 'reachai_agent_request_publish', '申请发布时由平台读取并冻结上下文，不能为了预览发起审批'],
  ['GET', '/api/agents/{}/workflow-freshness', 'reachai_agent_workflow_freshness', '查看线上 Workflow 引用的版本状态'],
  ['GET', '/api/agents/{}/config-versions/draft-context', 'reachai_agent_draft_context', '读取共享草稿及修订'],
  ['PUT', '/api/agents/{}/config-versions/draft-if-unchanged', 'reachai_agent_save_draft', '按修订保存草稿，不发布'],
  ['POST', '/api/agents/{}/config-versions/{}/copy-to-draft-if-unchanged', 'reachai_agent_copy_version_to_draft', '按修订复制历史版本，不发布'],
  ['POST', '/api/agents', 'reachai_agent_create', '仅创建 Agent 身份，配置需另行保存'],
  ['POST', '/api/agents/{}/config-versions/{}/publish-if-unchanged', 'reachai_agent_execute_approved_publish', '先申请本人审核，冻结配置和 Workflow 版本；批准后消费一次'],
  ['GET', '/api/workflows', 'reachai_workflows_list', '支持部分筛选'],
  ['GET', '/api/workflows/{}/versions', 'reachai_workflow_versions', '读取发布历史，结果未知先核对原版本'],
  ['POST', '/api/workflows/{}/versions/publish', 'reachai_workflow_execute_approved_publish', '先申请本人审核，冻结完整发布内容，批准后消费一次'],
  ['GET', '/api/workflows/{}/working-copy', 'reachai_workflow_working_copy', '读取同一服务端工作副本'],
  ['POST', '/api/workflows', 'reachai_workflow_create_draft', '仅创建空草稿'],
  ['PUT', '/api/workflows/{}/working-copy', 'reachai_workflow_save_patch', '只支持结构化 GraphSpec 变更，非完整工作副本替换'],
  ['GET', '/api/workflows/graph-node-types', 'reachai_workflow_node_types', '读取节点类型'],
  ['GET', '/api/workflows/{}/page-assistant/attach-context', 'reachai_workflow_page_assistant_context', '同一 Studio 同步入口读取目标、修订和是否已接入，需要 Workflow 写权限'],
  ['POST', '/api/workflows/{}/page-assistant/attach-tool', 'reachai_workflow_page_assistant_execute_approved_sync', 'AI 先申请本人审核，冻结目标、修订与页面助手线上版本；原连接执行一次'],
  ['GET', '/api/workflows/search', 'reachai_workflows_search', '支持关键词、项目、类型和状态，不含定义来源筛选'],
  ['POST', '/api/workflows/{}/versions/validate', 'reachai_workflow_validate_release', '同一发布前校验，需要 Workflow 写权限，不保存不发布'],
  ['GET', '/api/workflows/knowledge-usage', 'reachai_knowledge_usage', '同一 Runtime 引用查询，无权读取的 Workflow 只计数'],
  ['GET', '/api/knowledge/import-jobs/{}', 'reachai_knowledge_import_job_get', '同一导入任务读取链路与资源授权，可带切片预览'],
  ['POST', '/api/knowledge/import-jobs/{}/retry', 'reachai_knowledge_import_job_retry', '同一重试入口与审计；AI 须提交刚读到的失败状态，结果未知不自动重试'],
  ['POST', '/api/knowledge/import-jobs/{}/commit', 'reachai_knowledge_import_job_execute_approved_commit', 'AI 先申请本人审核，冻结任务与切片预览摘要；原连接执行一次'],
  ['POST', '/api/knowledge/import-jobs/{}/cancel', 'reachai_knowledge_import_job_execute_approved_cancel', 'AI 先申请本人审核，取消会丢弃原件；原连接执行一次'],
  ['POST', '/api/skills/{}/versions/{}/reviews', 'reachai_skill_version_request_review', 'AI 先申请本人审核，冻结包摘要、风险报告与评审结论；原连接执行一次'],
  ['POST', '/api/skills/{}/versions/{}/publish', 'reachai_skill_version_request_lifecycle', 'AI 先申请本人审核，冻结包摘要与版本状态；原连接执行一次'],
  ['POST', '/api/skills/{}/versions/{}/default', 'reachai_skill_version_request_lifecycle', 'AI 先申请本人审核，冻结当前默认版本；原连接执行一次'],
  ['POST', '/api/skills/{}/versions/{}/deprecate', 'reachai_skill_version_request_lifecycle', 'AI 先申请本人审核；原连接执行一次'],
  ['POST', '/api/skills/{}/versions/{}/revoke', 'reachai_skill_version_request_lifecycle', 'AI 先申请本人审核，撤销不可恢复；原连接执行一次'],
  ['GET', '/api/skill-market/sources', 'reachai_skill_market_sources', '同一市场来源读取链路与权限'],
  ['GET', '/api/skill-market/search', 'reachai_skill_market_search', '同一市场搜索链路与权限，只读'],
  ['GET', '/api/skill-market/imports', 'reachai_skill_market_imports', '同一导入记录读取链路，按本人可见范围'],
  ['POST', '/api/skill-market/probes', 'reachai_skill_market_probe', '同一探查入口与导入权限，只读'],
  ['POST', '/api/skill-market/imports', 'reachai_skill_market_import', '同一导入入口、范围校验与审计；钉住提交和包摘要，导入后待评审'],
  ['GET', '/api/scan-projects/{}', 'reachai_business_system_get', '同一控制台代理与路径权限，按控制台规则去除已保存密钥'],
  ['GET', '/api/scan-projects/{}/operation-blockers', 'reachai_business_system_operation_blockers', '同一控制台代理与路径权限，只读'],
  ['GET', '/api/tool-acl', 'reachai_tool_acl_list', '同一控制器与路径权限，只读分页'],
  ['GET', '/api/tool-acl/roles', 'reachai_tool_acl_roles', '同一控制器与路径权限，只读'],
  ['POST', '/api/tool-acl/explain', 'reachai_tool_acl_explain', '同一判定服务，只读；需要规则读取权限'],
  ['POST', '/api/tool-acl', 'reachai_tool_acl_request_change', 'AI 先申请本人审核，冻结要写入的完整规则；原连接执行一次'],
  ['PUT', '/api/tool-acl/{}', 'reachai_tool_acl_request_change', 'AI 先申请本人审核，冻结现有规则（含更新时间）与新规则；原连接执行一次'],
  ['POST', '/api/tool-acl/{}/toggle', 'reachai_tool_acl_request_change', 'AI 先申请本人审核，冻结现有规则；原连接执行一次'],
  ['DELETE', '/api/tool-acl/{}', 'reachai_tool_acl_request_change', 'AI 先申请本人审核，冻结现有规则；原连接执行一次'],
  ['POST', '/api/scan-projects/{}/rescan', 'reachai_business_system_rescan', '同一控制台代理与路径权限，引用阻塞返回稳定代码，结果未知不重发'],
  ['POST', '/api/scan-projects/{}/sdk-access-check', 'reachai_business_system_sdk_access_check', '同一控制台代理与路径权限，结果未知不重发'],
  ['POST', '/api/scan-projects/{}/sdk-sync/scan', 'reachai_business_system_sdk_sync_scan', '同一控制台代理与路径权限，结果未知不重发'],
  ['POST', '/api/scan-projects/{}/manual-http-apis', 'reachai_http_apis_upload', '同一控制台代理与项目写权限；AI 走批量入口，每项单独校验，上传后仍需人接纳'],
  ['POST', '/api/scan-projects/{}/manual-http-apis/batch', 'reachai_http_apis_upload', '页面批量导入和 MCP 上传走同一批量入口，每项单独校验，上传后仍需人接纳'],
  ['POST', '/api/scan-projects', 'reachai_business_system_request_change', '本人审核后执行一次，同一控制台代理与路径权限；OpenAPI 文档上传未开放'],
  ['PUT', '/api/scan-projects/{}', 'reachai_business_system_request_change', '本人审核，冻结当前配置，被改动时拒绝执行'],
  ['DELETE', '/api/scan-projects/{}', 'reachai_business_system_request_change', '本人审核，引用阻塞返回稳定代码'],
  ['PATCH', '/api/scan-projects/{}/registry-credential', 'reachai_business_system_request_credential', '本人审核，审批只存加盐指纹，执行时须再次提供同一密钥'],
  ['PUT', '/api/knowledge/chunks/{}', 'reachai_knowledge_chunk_request_change', '本人审核，先核对知识库写权限与切片原文，改动后拒绝执行，保存自动重向量化'],
  ['POST', '/api/knowledge/chunks/{}/reembed', 'reachai_knowledge_chunk_reembed', '先核对知识库写权限，可安全重试'],
  ['POST', '/api/knowledge/import-jobs', 'reachai_knowledge_import_job_submit', '文件经 /mcp/platform/uploads 上传，同一范围校验与审计，入库仍须审核'],
  ['POST', '/api/skills/discoveries', 'reachai_skill_package_discover', '文件经 /mcp/platform/uploads 上传，只读检查'],
  ['POST', '/api/skills/imports', 'reachai_skill_package_import', '同一导入范围校验与审计，导入后待评审'],
  ['POST', '/api/skills/captures/preview', 'reachai_skill_capture_preview', '同一运行中心处理器与范围校验，只读'],
  ['POST', '/api/skills/captures', 'reachai_skill_capture_create', '保存为待评审版本，结果未知不重发'],
  ['GET', '/model/templates', 'reachai_model_templates_list', '只读模板目录'],
  ['PUT', '/model/instances/{}', 'reachai_model_request_change', '本人审核，按实例所属项目模型管理权限，冻结脱敏实例，改动后拒绝执行，不能换项目'],
  ['POST', '/model/instances/{}/archive', 'reachai_model_request_change', '本人审核，按实例所属项目模型管理权限'],
  ['POST', '/model/instances/{}/test', 'reachai_model_test', '按实例所属项目模型管理权限，只记录测试结果，可再次执行'],
  ['GET', '/model/instances/provider-accounts', 'reachai_model_provider_accounts_list', '与控制台相同的模型读取权限，连接脱敏'],
  ['POST', '/model/instances/provider-accounts', 'reachai_model_provider_account_request_change', '本人审核，平台级模型管理权限，新密钥只存指纹'],
  ['PUT', '/model/instances/provider-accounts/{}', 'reachai_model_provider_account_request_change', '本人审核，平台级模型管理权限，冻结脱敏账号，改动后拒绝执行'],
  ['POST', '/model/instances/provider-accounts/discover', 'reachai_model_provider_discover_draft', '不保存，与控制台同一模型管理权限'],
  ['POST', '/model/instances/provider-accounts/{}/models', 'reachai_model_provider_account_models', '平台级模型管理权限，只读'],
  ['POST', '/model/instances/provider-accounts/{}/instances', 'reachai_model_provider_account_request_change', '本人审核，最多 20 个，已接入的跳过'],
  ['GET', '/model/catalog/status', 'reachai_model_catalog_status', '只读'],
  ['PUT', '/model/catalog/settings', 'reachai_model_catalog_settings_update', '平台级模型管理权限，写入完整新值，可重复'],
  ['POST', '/model/catalog/sync', 'reachai_model_catalog_sync', '平台级模型管理权限，结果未知先查状态不重发'],
  ['GET', '/api/mcp/publications', 'reachai_mcp_publications_list', '同一控制器与 MCP Hub 读取权限'],
  ['GET', '/api/mcp/publications/{}', 'reachai_mcp_publication_get', '只读'],
  ['POST', '/api/mcp/publications', 'reachai_mcp_publication_create', '草稿，名称重复返回稳定代码'],
  ['PUT', '/api/mcp/publications/{}', 'reachai_mcp_publication_rename', '同一控制器与审计'],
  ['POST', '/api/mcp/publications/{}/items', 'reachai_mcp_publication_add_item', '只改草稿，发布后生效'],
  ['POST', '/api/mcp/publications/{}/items/batch', 'reachai_mcp_publication_add_items_batch', '批量向草稿添加条目，支持跳过重复项，发布后生效'],
  ['DELETE', '/api/mcp/publications/{}/items/{}', 'reachai_mcp_publication_remove_item', '只改草稿，发布后生效'],
  ['POST', '/api/mcp/publications/{}/resolve-preview', 'reachai_mcp_publication_resolve_preview', '只读'],
  ['POST', '/api/mcp/publications/{}/precheck', 'reachai_mcp_publication_precheck', '只读'],
  ['POST', '/api/mcp/publications/{}/publish', 'reachai_mcp_publication_request_change', '本人审核，冻结条目、修订与发布检查，不可逆工具需单独权限'],
  ['POST', '/api/mcp/publications/{}/suspend', 'reachai_mcp_publication_request_change', '本人审核'],
  ['POST', '/api/mcp/publications/{}/resume', 'reachai_mcp_publication_request_change', '本人审核'],
  ['POST', '/api/mcp/publications/{}/archive', 'reachai_mcp_publication_request_change', '本人审核'],
  ['POST', '/api/mcp/publications/{}/revisions/{}/rollback', 'reachai_mcp_publication_request_change', '本人审核，目标须是已有修订'],
  ['GET', '/api/mcp/publications/{}/clients', 'reachai_mcp_publication_clients', '只显示密钥前缀'],
  ['POST', '/api/mcp/publications/{}/clients/{}/revoke', 'reachai_mcp_publication_request_change', '本人审核，凭据管理权限'],
  ['PUT', '/api/mcp/publications/{}/clients/{}', 'reachai_mcp_publication_request_change', '本人审核，改角色另需角色管理权限'],
  ['GET', '/api/mcp/publications/{}/employee-access', 'reachai_mcp_publication_employee_access', '只读'],
  ['PUT', '/api/mcp/publications/{}/employee-access', 'reachai_mcp_publication_request_change', '本人审核'],
  ['GET', '/api/automations/page', 'reachai_automations_list', '分页版列表，同一控制器与项目授权'],
  ['GET', '/api/automations/readiness', 'reachai_automation_readiness', '只读'],
  ['GET', '/api/automations/{}', 'reachai_automation_get', '按自动化所属项目授权'],
  ['GET', '/api/automations/{}/occurrences/page', 'reachai_automation_occurrences', '分页版运行记录，只读'],
  ['POST', '/api/automations', 'reachai_automation_request_change', '本人审核，按目标项目写权限'],
  ['PUT', '/api/automations/{}', 'reachai_automation_request_change', '本人审核，按审核时修订提交'],
  ['POST', '/api/automations/{}:pause', 'reachai_automation_pause', '须提交当前修订'],
  ['POST', '/api/automations/{}:resume', 'reachai_automation_request_change', '本人审核'],
  ['DELETE', '/api/automations/{}', 'reachai_automation_request_change', '本人审核，按审核时修订归档'],
  ['POST', '/api/automations/{}:run', 'reachai_automation_run_now', '运行权限，结果未知不重发'],
  ['POST', '/api/automations/{}/occurrences/{}:retry', 'reachai_automation_occurrence_retry', '运行权限，结果未知不重发'],
  ['POST', '/api/automations/{}/occurrences/{}:cancel', 'reachai_automation_occurrence_cancel', '运行权限'],
  ['GET', '/api/runops/diagnostics', 'reachai_run_diagnostics', '按项目授权，只读'],
  ['GET', '/api/runops/traces/{}/compare/{}', 'reachai_run_compare', '两次运行都需读取权限'],
  ['POST', '/api/runops/traces/{}/replay', 'reachai_run_request_replay', '本人审核，冻结原运行版本与输入，结果未知不重发'],
  ['POST', '/api/runtime/evals/v2/datasets', 'reachai_eval_dataset_create', '同一控制器与项目授权，结果未知不重发'],
  ['POST', '/api/runtime/evals/v2/datasets/{}/versions', 'reachai_eval_dataset_version_create', '按数据集项目授权'],
  ['POST', '/api/runtime/evals/v2/datasets/{}/versions/from-trace', 'reachai_eval_dataset_version_from_trace', '按数据集项目授权'],
  ['POST', '/api/runtime/evals/v2/experiments', 'reachai_eval_experiment_create', '评测在只读沙箱执行，结果未知不重发'],
  ['POST', '/api/runtime/evals/v2/experiments/{}/cancel', 'reachai_eval_experiment_cancel', '可安全重复'],
  ['GET', '/api/platform/account-management/users', 'reachai_accounts_list', '要求平台级 platform:admin，经同一账号控制器读取'],
  ['GET', '/api/platform/account-management/roles', 'reachai_roles_list', '要求平台级 platform:admin'],
  ['GET', '/api/platform/account-management/permissions', 'reachai_permissions_list', '要求平台级 platform:admin'],
  ['GET', '/api/platform/account-management/audit-events', 'reachai_account_audit_events', '要求平台级 platform:admin'],
  ['PUT', '/api/platform/account-management/users/{}', 'reachai_account_execute_approved_change', 'ACCOUNT_CHANGE 本人审核；不能改本人账号'],
  ['POST', '/api/platform/account-management/users/{}/sessions/revoke', 'reachai_account_execute_approved_change', 'ACCOUNT_CHANGE 本人审核；不能让本人下线'],
  ['PUT', '/api/platform/account-management/users/{}/grants', 'reachai_account_execute_approved_change', 'ACCOUNT_CHANGE 本人审核；不能改本人授权'],
  ['POST', '/api/platform/account-management/roles', 'reachai_account_execute_approved_change', 'ACCOUNT_CHANGE 本人审核'],
  ['PUT', '/api/platform/account-management/roles/{}', 'reachai_account_execute_approved_change', 'ACCOUNT_CHANGE 本人审核；不能改本人持有的角色'],
  ['POST', '/api/knowledge/biz-index', 'reachai_business_index_create', '需要全局知识写入权限；结果未知返回 UNKNOWN'],
  ['POST', '/api/knowledge/biz-index/{}/rebuild', 'reachai_business_index_rebuild', '需要全局知识写入权限；结果未知返回 UNKNOWN'],
  ['POST', '/api/knowledge/biz-index/{}/retry', 'reachai_business_index_retry', '需要全局知识写入权限；结果未知返回 UNKNOWN'],
  ['PUT', '/api/knowledge/biz-index/{}', 'reachai_business_index_execute_approved_change', 'BUSINESS_INDEX_CHANGE 本人审核，冻结索引定义'],
  ['DELETE', '/api/knowledge/biz-index/{}', 'reachai_business_index_execute_approved_change', 'BUSINESS_INDEX_CHANGE 本人审核'],
  ['POST', '/api/tool-acl/batch', 'reachai_tool_acl_request_batch_grant', 'TOOL_ACL_CHANGE 本人审核，冻结会被覆盖的规则'],
  ['GET', '/api/a2a-hub/publications', 'reachai_a2a_publications_list', '经同一 A2A 管理控制器，要求 a2a-hub:read'],
  ['GET', '/api/a2a-hub/publications/{}', 'reachai_a2a_publication_get', '经同一 A2A 管理控制器，要求 a2a-hub:read'],
  ['GET', '/api/a2a-hub/remote-agents', 'reachai_a2a_remote_agents_list', '经同一 A2A 管理控制器，要求 a2a-hub:read'],
  ['GET', '/api/a2a-hub/remote-agents/{}', 'reachai_a2a_remote_agent_get', '经同一 A2A 管理控制器，要求 a2a-hub:read'],
  ['GET', '/api/a2a-hub/tasks', 'reachai_a2a_tasks_list', '经同一 A2A 管理控制器，要求 a2a-hub:read'],
  ['GET', '/api/a2a-hub/tasks/{}', 'reachai_a2a_task_get', '经同一 A2A 管理控制器，要求 a2a-hub:read'],
  ['GET', '/api/a2a-hub/tasks/{}/messages/{}/payload', 'reachai_a2a_task_payload', '经同一 A2A 管理控制器，要求 a2a-hub:read，载荷另需 a2a-hub:payload:read 并记审计'],
  ['GET', '/api/a2a-hub/tasks/{}/artifacts/{}/payload', 'reachai_a2a_task_payload', '经同一 A2A 管理控制器，要求 a2a-hub:read，载荷另需 a2a-hub:payload:read 并记审计'],
  ['GET', '/api/a2a-hub/principals', 'reachai_a2a_principals_list', '经同一 A2A 管理控制器，要求 a2a-hub:read'],
  ['GET', '/api/a2a-hub/trust-profiles', 'reachai_a2a_trust_profiles_list', '经同一 A2A 管理控制器，要求 a2a-hub:read'],
  ['GET', '/api/a2a-hub/credentials', 'reachai_a2a_credentials_list', '经同一 A2A 管理控制器，要求 a2a-hub:read'],
  ['GET', '/api/mcp/usage/range', 'reachai_mcp_usage', '同一用量报告返回 asOf 和授权系统列表，平台操作同时读取汇总'],
  ['GET', '/api/mcp/usage/query', 'reachai_mcp_usage', '可查已授权范围的用量统计，不保证支持页面的组合筛选条件'],
  ['GET', '/api/mcp/call-logs', 'reachai_mcp_call_logs', '要求 mcp-hub:read，不含正文'],
  ['GET', '/api/mcp/call-logs/{}', 'reachai_mcp_call_log_get', '正文只给 mcp-hub:payload:read'],
  ['GET', '/api/mcp/employee-connections', 'reachai_mcp_employee_connections', '要求 mcp-hub:read'],
  ['POST', '/api/mcp/employee-connections/{}/revoke', 'reachai_mcp_employee_connection_revoke', '与控制台相同的管理权限，直接断开并记审计'],
  ['GET', '/api/mcp/write-approvals', 'reachai_mcp_employee_write_approvals', '只读；批准与拒绝只由人操作'],
  ['GET', '/api/mcp/write-approvals/{}', 'reachai_mcp_employee_write_approval_get', '只读'],
  ['GET', '/api/runops/conversations', 'reachai_run_conversations', '按项目要求 runops:read'],
  ['GET', '/api/runops/conversations/{}', 'reachai_run_conversation_get', '按会话所属项目要求 runops:read'],
  ['POST', '/model/instances/test-draft', 'reachai_model_test_draft', '草稿自带凭据，不能引用已保存实例；按项目要求模型管理权限'],
  ['POST', '/model/instances/discover-models', 'reachai_model_test_draft', '草稿自带凭据，不能引用已保存实例；按项目要求模型管理权限'],
  ['PUT', '/api/agents/{}', 'reachai_agent_execute_approved_lifecycle_change', '列表开关（只改 enabled）经 AGENT_LIFECYCLE_CHANGE 本人审核；配置修改走草稿与发布'],
  ['DELETE', '/api/agents/{}', 'reachai_agent_execute_approved_lifecycle_change', 'AGENT_LIFECYCLE_CHANGE 本人审核'],
  ['PUT', '/api/apis/{}/connection', 'reachai_http_api_connection_execute_approved_change', 'HTTP_API_CONNECTION_CHANGE 本人审核，按审核时的覆盖修订提交'],
  ['GET', '/api/apis/{}/connection/project-default', 'reachai_http_api_connection_get', '有效连接视图包含项目默认连接及其修订'],
  ['PUT', '/api/apis/{}/connection/project-default', 'reachai_http_api_connection_execute_approved_change', 'HTTP_API_CONNECTION_CHANGE 本人审核，按项目默认修订提交'],
  ['DELETE', '/api/apis/{}/connection/override', 'reachai_http_api_connection_execute_approved_change', 'HTTP_API_CONNECTION_CHANGE 本人审核'],
  ['GET', '/api/platform/business-users', 'reachai_business_users', '需要全局业务用户读取权限'],
  ['GET', '/api/platform/business-users/{}/identities', 'reachai_business_user_identities', '需要全局业务用户读取权限'],
  ['POST', '/api/platform/business-users/{}/identities', 'reachai_identity_mapping_execute_approved_change', 'IDENTITY_MAPPING_CHANGE 本人审核，冻结该业务用户现有账号身份'],
  ['POST', '/api/knowledge/bases', 'reachai_knowledge_base_create', '按请求的范围要求知识写权限；只开放基本字段，检索参数之后在设置里改'],
  ['DELETE', '/api/knowledge/bases/{}', 'reachai_knowledge_execute_approved_delete', 'KNOWLEDGE_DELETE 本人审核，冻结知识库与文件清单'],
  ['DELETE', '/api/knowledge/files/{}', 'reachai_knowledge_execute_approved_delete', 'KNOWLEDGE_DELETE 本人审核，冻结文件'],
  ['POST', '/api/knowledge/retrieval/test', 'reachai_knowledge_retrieval_test', '要求每个知识库的读取权限，最多 20 个；默认不记命中'],
  ['GET', '/api/tools', 'reachai_tools_list', '同一能力目录与项目授权'],
  ['GET', '/api/traces/{}', 'reachai_trace_get', '按运行所属项目授权'],
  ['GET', '/api/runtime/interactions/human-approvals', 'reachai_runtime_human_approvals', '只读；确认仍在调试页由人操作'],
  ['GET', '/api/apis/{}/references', 'reachai_http_api_references', '同一影响面证据'],
  ['GET', '/api/capability-review/projects/{}/capabilities/{}/references', 'reachai_capability_references', '同一影响面证据'],
  ['GET', '/api/capability-review/projects/{}/changes', 'reachai_capability_changes', '同一变更列表与影响面'],
  ['POST', '/api/capability-review/projects/{}/diff-items/{}/review', 'reachai_capability_change_execute_approved_review', 'CAPABILITY_CHANGE_REVIEW 本人审核，冻结变更与影响面'],
  ['POST', '/api/capability-review/projects/{}/diff-items/{}/rollback', 'reachai_capability_change_execute_approved_review', 'CAPABILITY_CHANGE_REVIEW 本人审核，只回滚可回滚的变更'],
  ['GET', '/api/me/memories/tree', 'reachai_my_memory_tree', '只看连接所属本人的记忆'],
  ['GET', '/api/me/memories', 'reachai_my_memories_list', '只看连接所属本人的记忆'],
  ['POST', '/api/me/memories', 'reachai_my_memory_save', '提交新增提议，需本人确认后生效'],
  ['PUT', '/api/me/memories/{}', 'reachai_my_memory_update', '提出修改记忆的建议，需本人确认后生效'],
  ['DELETE', '/api/me/memories/{}', 'reachai_my_memory_forget', '提出遗忘单条记忆的建议，需本人确认后生效'],
  ['POST', '/api/me/memories/groups', 'reachai_my_memory_group_change', '提议新建分组，需本人确认'],
  ['PUT', '/api/me/memories/groups/{}', 'reachai_my_memory_group_change', '提议重命名分组，需本人确认'],
  ['DELETE', '/api/me/memories/groups/{}', 'reachai_my_memory_group_change', '提议删除分组，需本人确认'],
  ['POST', '/api/me/memories/projects', 'reachai_my_memory_group_change', '提议添加项目层，需本人确认'],
  ['GET', '/api/me/memories/export', 'reachai_my_memory_export', '同一导出内容'],
  ['GET', '/api/me/ai-connections', 'reachai_my_ai_connections', '不含令牌'],
  ['POST', '/api/me/ai-connections/{}/revoke', 'reachai_my_ai_connection_revoke', '只能吊销本人的连接；新建连接只由人操作'],
  ['GET', '/api/me/ai-access/calls', 'reachai_my_ai_calls', '本人 AI 连接的调用记录'],
  ['GET', '/api/me/ai-approvals/{}', 'reachai_platform_approval_status', '原连接可按申请编号查询或等待决定。本人审核内容和决定由登录会话处理'],
  ['GET', '/api/platform/embed/sessions', 'reachai_embed_sessions', '需要平台级嵌入读取权限；不含对话内容'],
  ['GET', '/api/platform/embed/pages', 'reachai_embed_pages', '需要平台级嵌入读取权限'],
  ['GET', '/api/platform/embed/page-actions/catalog', 'reachai_embed_page_actions', '需要平台级嵌入读取权限'],
  ['GET', '/api/platform/embed/readiness', 'reachai_embed_readiness', '同一就绪检查'],
  ['GET', '/api/platform/embed/credentials', 'reachai_embed_credential_policies', '不含密钥'],
  ['GET', '/api/platform/embed/page-actions/debug/{}', 'reachai_embed_page_action_debug_result', '只读调试结果；发起调试尚未开放'],
  ['PUT', '/api/platform/embed/credentials/{}/policy', 'reachai_embed_execute_approved_change', 'EMBED_CHANGE 本人审核，未传字段沿用当前值'],
  ['DELETE', '/api/platform/embed/pages/{}', 'reachai_embed_execute_approved_change', 'EMBED_CHANGE 本人审核，冻结页面与页面动作'],
  ['GET', '/api/api-market/entries', 'reachai_api_market_entries', '按目录读取 API 市场条目'],
  ['GET', '/api/api-market/entries/{}', 'reachai_api_market_entry', '读取单个市场条目与版本'],
  ['GET', '/api/api-market/sources', 'reachai_api_market_overview', 'kind=SOURCES'],
  ['GET', '/api/registry/projects/{}/page-workbench/pages', 'reachai_page_workbench_read', 'view=PAGES'],
  ['GET', '/api/registry/projects/{}/page-workbench/pages/{}/readiness', 'reachai_page_workbench_read', 'view=PAGE_READINESS'],
  ['GET', '/api/registry/projects/{}/page-workbench/pages/{}/actions/{}/references', 'reachai_page_workbench_read', 'view=ACTION_REFERENCES'],
  ['GET', '/api/registry/projects/{}/page-workbench/published', 'reachai_page_workbench_read', 'view=PUBLISHED'],
  ['POST', '/api/registry/projects/{}/page-workbench/pages', 'reachai_page_workbench_page_create', '直接登记；结果丢失报未知'],
  ['GET', '/api/registry/projects/{}/instances', 'reachai_registry_instances', '按项目授权读取'],
  ['POST', '/api/registry/projects/{}/instances/status', 'reachai_registry_instance_status', '直接执行，可改回'],
  ['POST', '/api/registry/projects/{}/instances/purge-offline', 'reachai_registry_instances_purge_offline', '只清理离线记录'],
  ['GET', '/api/workflows/credentials', 'reachai_workflow_credentials', '只返回打码预览'],
  ['POST', '/api/workflows/credentials', 'reachai_workflow_credential_create', '新凭据被引用前不生效，引用标识唯一；结果丢失报未知'],
  ['PUT', '/api/workflows/credentials/{}', 'reachai_workflow_credential_execute_approved_change', '本人审核后执行一次，审核单只存密钥指纹，执行时须再次提供同一密钥'],
  ['POST', '/api/workflows/runtime-validation', 'reachai_workflow_runtime_validate', '只校验不保存'],
  ['POST', '/api/workflows/studio/debug-run', 'reachai_workflow_trial_read_only', 'AI 用只读试运行；含写操作的调试运行由人在 Studio 进行，AI 的业务写入走审批工具'],
  ['GET', '/api/runtime/debug-sessions/{}', 'reachai_workflow_debug_session_get', '只读'],
  ['GET', '/api/runtime/debug-sessions/by-creation-key/{}', 'reachai_workflow_debug_session_get', '传 creationKey'],
  ['POST', '/api/runtime/debug-sessions/{}/cancel', 'reachai_workflow_debug_session_cancel', '直接执行；结果丢失报未知'],
  ['POST', '/api/apis/{}/accept', 'reachai_http_api_accept', '必须带读取到的来源修订'],
  ['POST', '/api/apis/batch-accept', 'reachai_http_apis_batch_accept', '按项目批量接纳来源已确认的 HTTP API，默认仅接纳只读接口'],
  ['POST', '/api/knowledge/import-files/{}/reparse-preview', 'reachai_knowledge_import_file_reparse', '与 /reparse 同一方法，只更新预览，写入仍需提交审核'],
  ['GET', '/api/platform/auth/me', 'reachai_context', '当前连接的账号与授权'],
  ['GET', '/api/internal-services/health', 'reachai_platform_services_health', '只读'],
  ['GET', '/api/platform/system-check', 'reachai_platform_system_check', '仅管理员'],
  ['GET', '/api/platform/auth-providers', 'reachai_platform_auth_providers', '仅管理员，不含密钥'],
  ['GET', '/api/ai-coding-console/tasks', 'reachai_ai_coding_tasks', '只含有权限的项目'],
  ['GET', '/api/ai-coding-console/tasks/{}', 'reachai_ai_coding_task_get', 'view=DETAIL'],
  ['GET', '/api/ai-coding-console/tasks/{}/managed-execution', 'reachai_ai_coding_task_get', 'view=MANAGED_EXECUTION'],
  ['GET', '/api/ai-coding-console/tasks/{}/managed-execution/events', 'reachai_ai_coding_task_get', 'AI 轮询 MANAGED_EXECUTION 代替事件流'],
  ['GET', '/api/ai-coding-console/tasks/{}/managed-execution/artifacts/{}', 'reachai_ai_coding_task_get', 'view=ARTIFACTS 列出产物；下载产物文件尚未开放'],
  ['POST', '/api/ai-coding-console/tasks/{}/cancel', 'reachai_ai_coding_task_cancel', '操作人记为当前账号'],
  ['POST', '/api/ai-coding-console/tasks/{}/questions/{}/answer', 'reachai_ai_coding_question_answer', '回答人记为当前账号'],
  ['POST', '/api/ai-coding-console/tasks/{}/acceptance-verification', 'reachai_ai_coding_task_get', 'view=ACCEPTANCE_READINESS'],
  ['GET', '/api/registry/projects/{}/business-resources', 'reachai_project_business_resources_get', '按项目分页读取正式模块、资源与归属版本，不提供导入凭据'],
  ['POST', '/api/registry/projects/{}/business-resources/modules', 'reachai_project_business_module_create', '创建正式模块，不开放资源或授予权限'],
  ['PUT', '/api/registry/projects/{}/business-resources/modules/{}', 'reachai_project_business_module_update', '仅按版本修改有效模块名称和说明，归档由人在平台处理'],
  ['PUT', '/api/registry/projects/{}/business-resources/assignments', 'reachai_project_business_resources_assign', '按版本调整主归属与跨模块引用，页面与能力分批提交'],
  ['GET', '/api/registry/projects/{}/semantics', 'reachai_project_semantics_get', '读取项目业务地图、词典、业务对象与分歧'],
  ['GET', '/api/registry/projects/{}/semantics/cards', 'reachai_project_semantics_get', '按板块或能力读取语义卡'],
  ['PUT', '/api/registry/projects/{}/semantics/glossary', 'reachai_project_semantics_upsert', 'AI 可增量上报板块、未锁定的词条和业务对象'],
  ['PUT', '/api/registry/projects/{}/semantics/cards', 'reachai_project_semantics_upsert', 'AI 仅可上报未锁定卡片，锁定与解锁由人决定'],
  ['GET', '/api/registry/projects/{}/retrofit-records', 'reachai_retrofit_records', '按项目平台读权限列出 AI 改造记录与实时契约对账汇总'],
  ['GET', '/api/registry/projects/{}/onboarding-checkpoint', 'reachai_onboarding_checkpoint', '按项目平台读权限读取接入检查点、模块选择、敏感接口确认结果与断线恢复提示词'],
  ['PUT', '/api/registry/projects/{}/onboarding-checkpoint/module-selection', 'reachai_onboarding_modules_select', '根据用户明确选择和当前修订提交接入范围并开始，不保存勾选草稿，不替代敏感操作与最终开放确认'],
  ['GET', '/api/registry/projects/{}/retrofit-records/{}', 'reachai_retrofit_records', '传 recordCode 读取单条完整改造记录与能力实时对账状态'],
  ['POST', '/api/registry/projects/{}/retrofit-records/sdk-sync', 'reachai_retrofit_record', '设 triggerSdkSync=true 在汇报或更新记录后触发签名 SDK 同步并对账'],
  ['GET', '/api/compliance/erasure-requests/{}', 'reachai_memory_erasure_get', '合规管理员只读'],
  ['POST', '/api/compliance/erasure-requests', 'reachai_memory_erasure_execute_approved_create', 'MEMORY_ERASURE_REQUEST 本人审核，冻结租户、运行时用户、原因和请求键；结果未知不重发'],
  ['POST', '/api/compliance/erasure-requests/{}/retry', 'reachai_memory_erasure_retry', '只重新处理未完成的数据域'],
  ['POST', '/api/agents/{}/workflow-freshness/publish-latest', 'reachai_agent_workflow_execute_approved_publish', 'AGENT_WORKFLOW_PUBLISH 本人审核，冻结线上配置和各 Workflow 版本；发布人为当前账号'],
  ['POST', '/api/agents/{}/knowledge-qa', 'reachai_agent_knowledge_qa_prepare', '只创建不挂 Agent 时直接执行；挂到 Agent 发布走 reachai_agent_workflow_request_publish 的 KNOWLEDGE_QA 审核'],
  ['GET', '/api/runops/traces/{}/workflow-candidate/eligibility', 'reachai_run_workflow_candidate_eligibility', '按运行所属项目的运行中心读权限'],
  ['POST', '/api/runops/traces/{}/workflow-candidate/tasks', 'reachai_run_workflow_candidate_create', '只产出草稿 Workflow，同一运行复用已有任务；需项目平台或 Workflow 写权限，创建人为当前账号'],
  ['POST', '/api/workflows/{}/versions/{}/rollback', 'reachai_workflow_execute_approved_rollback', 'AI 先申请本人审核，冻结目标版本 GraphSpec 摘要、线上版本和修订；原连接执行一次'],
  ['GET', '/api/workflows/{}/agent-references', 'reachai_workflow_agent_references', '无权项目只计数'],
  ['GET', '/api/agents/statistics', 'reachai_agent_statistics', '按项目授权'],
  ['GET', '/api/runtime/evals/v2/readiness', 'reachai_eval_readiness', '只读'],
  ['GET', '/api/runtime/evals/v2/datasets', 'reachai_eval_datasets', '按目标 Agent 项目授权，未指定时需全局评测权限'],
  ['GET', '/api/runtime/evals/v2/datasets/{}', 'reachai_eval_dataset_get', '按数据集所属项目授权'],
  ['GET', '/api/runtime/evals/v2/experiments', 'reachai_eval_experiments', '按目标 Agent 项目授权，未指定时需全局评测权限'],
  ['GET', '/api/runtime/evals/v2/experiments/{}', 'reachai_eval_experiment_get', '只读查询，不重新运行'],
  ['POST', '/api/workflows/studio/read-only-trials', 'reachai_workflow_trial_read_only', '仅已保存草稿和服务端确认的只读节点；固定 trialId，结果未知先查状态'],
  ['GET', '/api/runops/overview', 'reachai_run_overview', '按全局或已授权项目范围全量聚合统计'],
  ['GET', '/api/runops/traces/recent', 'reachai_runs_list', '支持部分筛选'],
  ['GET', '/api/runops/traces/{}', 'reachai_run_get', '读取运行详情'],
  ['GET', '/api/agents/{}/sdk-readiness', 'reachai_agent_sdk_readiness', '按项目的 Agent、Workflow 与平台读取权限诊断代码定义 Agent 就绪状态'],
  ['GET', '/api/agents/sdk-registration-attempts', 'reachai_agent_sdk_registration_attempts', '按项目的 Agent 与平台读取权限查看尚未就绪的 Java SDK 登记尝试'],
  ['GET', '/api/workflows/{}/external-api', 'reachai_workflow_external_api_get', '按项目 Workflow 读权限查看对外 API 开关与脱敏状态，不含密钥'],
  ['GET', '/api/workflows/{}/external-api/keys', 'reachai_workflow_external_api_keys_list', '按项目 Workflow 读权限查看多 API Key 列表（仅含密钥提示）'],
  ['GET', '/api/platform/http-egress-hosts', 'reachai_http_egress_hosts_list', '要求平台级 platform:admin，只读内网出站白名单'],
  ['GET', '/api/platform/project-resource-grants/{}', 'reachai_project_resource_grants_get', '按项目平台读权限查看模型、执行器与知识库别名授权'],
  ['GET', '/api/mcp/usage/cost', 'reachai_mcp_usage_cost', '要求 mcp-hub:read，运行记录部分按 runops:read'],
  ['GET', '/api/mcp/usage/routes', 'reachai_mcp_usage_routes', '要求 mcp-hub:read，运行记录部分按 runops:read'],
  ['GET', '/api/mcp/usage/activity', 'reachai_mcp_usage_activity', '要求 mcp-hub:read，按项目范围读取用户操作统计'],
  ['GET', '/api/mcp/usage/activity/settings', 'reachai_mcp_usage_activity_settings', '只读指定项目的操作采集和隐私设置，仍由管理人员修改'],
  ['GET', '/api/mcp/usage/evidence', 'reachai_mcp_usage_evidence', '限定项目和报告时间，只读调用、助手、员工写审批和对话元数据，CHAT 另核对同项目运行记录权限'],
  ['GET', '/api/mcp/usage/activity/insights', 'reachai_mcp_usage_activity_insights', '要求 mcp-hub:read，按项目范围只读主动感知归纳结果'],
  ['GET', '/api/mcp/employee-access/by-project', 'reachai_mcp_employee_access_by_project', '按项目要求 mcp-hub:read，只读员工 MCP 发布聚合状态'],
  ['GET', '/model/instances/{}/price', 'reachai_model_price_get', '先核对实例所属项目的模型读取权限，再只读模型单价'],
  ['GET', '/api/ai-coding-console/projects/{}/credential-policy', 'reachai_ai_coding_credential_policy_get', '按项目平台或 Workflow 读权限只读 AI 编码凭据策略；修改保留给人'],
  ['GET', '/api/platform/personal-memory-identity-links', 'reachai_personal_memory_identity_links', '要求平台级管理员与全局业务用户管理权限，只读跨系统记忆身份关联'],
  ['GET', '/api/registry/projects/{}/page-workbench/pages/{}/actions/{}/effect-review', 'reachai_page_action_effect_review_get', '要求项目嵌入管理与 Workflow 发布权限，只读页面动作影响面契约与审核记录'],
  ['GET', '/api/runtime/evals/v2/evaluator-suites', 'reachai_eval_evaluator_suites', '要求全局评测权限，只读 EvalOps v2 裁判套件列表'],
  ['POST', '/api/runtime/evals/v2/datasets/{}/versions/from-feedback', 'reachai_eval_dataset_version_from_feedback', '按工作流评测集所属项目授权，从运行反馈沉淀新版本'],
  ['GET', '/api/prompts', 'reachai_prompts_list', '按项目平台、Workflow 或 Agent 读权限读取提示词目录与标签映射'],
  ['GET', '/api/prompts/{}/versions', 'reachai_prompt_versions', '按项目读权限读取提示词不可变版本时间线'],
  ['GET', '/api/prompts/{}/diff', 'reachai_prompt_diff', '按项目读权限对比同一提示词两个版本的模板与 Schema 差异'],
  ['POST', '/api/prompts/{}/render', 'reachai_prompt_render', '按项目读权限执行变量 Schema 校验与只读渲染预览'],
  ['POST', '/api/prompts', 'reachai_prompt_execute_approved_change', 'PROMPT_REGISTRY_CHANGE 本人审核，冻结当前最新版本号与完整发布内容'],
  ['PUT', '/api/prompts/{}/labels/{}', 'reachai_prompt_execute_approved_change', 'PROMPT_REGISTRY_CHANGE 本人审核，冻结当前版本与标签指针映射'],
  ['GET', '/api/runops/workflow-executions/{}', 'reachai_workflow_execution_get', '按项目运行中心或 Workflow 读权限查看受控工作流运行摘要'],
  ['GET', '/api/runops/workflow-executions/{}/trace', 'reachai_workflow_execution_trace', '按项目读权限查看工作流 OTLP Span 快照'],
  ['GET', '/api/runops/workflow-executions/{}/checkpoints', 'reachai_workflow_execution_checkpoints', '按项目读权限列出工作流步级检查点时间线'],
  ['GET', '/api/runops/workflow-executions/{}/checkpoints/{}', 'reachai_workflow_execution_checkpoint_get', '按项目读权限读取单步检查点状态快照'],
  ['GET', '/api/runops/workflow-executions/{}/feedback', 'reachai_workflow_execution_feedback', '按项目读权限读取工作流执行评估反馈与纠偏记录'],
  ['GET', '/api/knowledge/external/providers', 'reachai_knowledge_external_providers', '按知识读取权限只读支持的外部知识库供应商类型目录'],
  ['GET', '/api/skills/{}/agent-bindings', 'reachai_skill_agent_bindings', '按 Skill 可见范围与对应项目的 Agent 读权限读取已绑定 Agent 列表'],
  ['PATCH', '/api/skills/{}', 'reachai_skill_execute_approved_metadata_update', 'SKILL_VERSION_GOVERNANCE 本人审核，冻结当前 Skill 元数据快照，改动后拒绝执行'],
  ['POST', '/api/skills/author', 'reachai_skill_execute_approved_author', 'SKILL_VERSION_GOVERNANCE 本人审核，冻结完整名称、范围、项目与 SKILL.md 内容摘要，原连接单次执行'],
  ['POST', '/api/skills/{}/versions/{}/edit', 'reachai_skill_version_execute_approved_edit', 'SKILL_VERSION_GOVERNANCE 本人审核，冻结基线版本与文件内容摘要，原连接单次生成新版本'],
  ['PUT', '/model/instances/{}/price', 'reachai_model_price_execute_approved_update', 'MODEL_INSTANCE_CHANGE 本人审核，核对实例所属项目模型管理权限，冻结当前价格与脱敏实例状态'],
  ['POST', '/model/instances/{}/connection-models', 'reachai_model_connection_execute_approved_create', 'MODEL_INSTANCE_CHANGE 本人审核，核对源实例所属项目模型管理权限，冻结源实例脱敏快照与待创建模型参数'],
  ['POST', '/model/instances/{}/test-connection-model', 'reachai_model_test_connection_model', '按源实例所属项目要求模型管理权限，复用服务端已保存连接探测指定模型连通性，不保存实例'],
  ['POST', '/api/mcp/usage/activity/insights/generate', 'reachai_mcp_usage_activity_execute_approved_generate', 'ACTIVITY_INSIGHT_GENERATE 本人审核，按项目 MCP Hub 读与管理权限冻结设置与归纳参数，结果未知不重发'],
  ['PUT', '/api/platform/business-users/{}', 'reachai_business_user_execute_approved_update', 'BUSINESS_USER_CHANGE 本人审核，要求全局业务用户读与管理权限，冻结当前资料快照'],
  ['PUT', '/api/workflows/{}/sdk-param-overrides', 'reachai_workflow_sdk_param_execute_approved_update', 'WORKFLOW_PUBLISH 本人审核，核对项目 Workflow 读写权限并冻结工作副本修订、骨架摘要与当前热调覆盖'],
  ['DELETE', '/api/workflows/{}/external-api/keys/{}', 'reachai_workflow_external_api_key_execute_approved_revoke', 'WORKFLOW_EXTERNAL_API_KEY_REVOKE 本人审核，按项目 Workflow 发布权限核实目标 Key 未吊销并冻结前缀与状态'],
  ['GET', '/api/flow-evolution/overview', 'reachai_flow_evolution_overview', '按授权项目范围只读流程改进总览'],
  ['GET', '/api/flow-evolution/experience', 'reachai_flow_evolution_experience_list', '按指定项目查看已有执行经验及审核状态'],
  ['POST', '/api/flow-evolution/sop/preview', 'reachai_flow_evolution_sop_preview', '核对建议对应的节点改动与历史样本，不应用草稿'],
  ['POST', '/api/flow-evolution/sop/effects', 'reachai_flow_evolution_sop_effects', '比较建议基线与当前线上工作流版本的效果'],
  ['POST', '/api/runtime/evals/v2/evaluator-suites', 'reachai_eval_evaluator_suite_create', '要求全局评测权限创建 EvalOps v2 裁判套件版本，结果未知先查套件列表不重发'],
]

// Request sites deliberately left without a platform AI tool, each with its reason. "not-yet" marks work still
// open; the other kinds are boundaries recorded in docs/status.md. A route here that later gets a link is an error,
// and an unmapped route missing here stays visible as unclassified.
const A2A_FROZEN = ['a2a-frozen', 'A2A 写操作按产品方向冻结，只开放只读']
const SECRET_ONCE = ['secret-shown-once', '会生成只展示一次给人的密钥或令牌，不交给 AI']
const HUMAN_DECISION = ['human-decision', '人对 AI 或员工操作的批准、验收或合规签署，AI 不能替人决定']
const RESOURCE_ADMIN = ['human-decision', '资源负责人分配人员与应用权限，平台 AI 连接不继承该授权']
const PERSONAL_APP = ['human-only', '个人应用受众由本人登录核验，平台 AI 连接不代表员工运行']
const PERSONAL_WORK = ['session', '个人工作台按本人交互登录态核对待办、简报、已读状态与偏好']
const PERSONAL_CONVERSATIONS = ['session', '对话按本人账号和当前业务连接核对归属与可见范围']
const INDEPENDENT_PROMPT = ['not-yet', '提示词工具使用项目和键，独立模板需要连接明确限定可用的模板 ID']
export const UNOPENED = {
  'GET /api/me/memories/preferences': ['human-only', '本人查看记忆偏好'],
  'PUT /api/me/memories/preferences': ['human-only', '本人修改记忆偏好'],
  'GET /api/me/memories/erase-preview': ['human-only', '本人预览清空范围'],
  'POST /api/me/memories/proposals/{}': HUMAN_DECISION,
  'GET /api/me/memories/input-defaults': ['human-only', '本人查看输入默认值'],
  'PUT /api/me/memories/input-defaults': ['human-only', '本人设置输入默认值'],
  'DELETE /api/me/memories/input-defaults/{}?revision={}': ['human-only', '本人按修订号撤销输入默认值'],
  'POST /model/instances/{}/discover-capabilities': ['not-yet', '已保存实例的能力识别和目录更新尚未开放给平台 AI'],
  'POST /api/registry/projects/{}/semantics/disputes/{}/resolve': ['human-decision', '业务口径分歧仅由有项目维护权限的人员裁决，AI 只能提出问题和选项'],
  'GET /api/me/business-writes/options': PERSONAL_APP,
  'GET /api/me/business-writes': PERSONAL_APP,
  'GET /api/me/business-writes/{}': PERSONAL_APP,
  'POST /api/me/business-writes': HUMAN_DECISION,
  'POST /api/me/business-writes/{}/actions': HUMAN_DECISION,
  'GET /api/agents/{}/host-grants': PERSONAL_APP,
  'POST /api/agents/{}/host-grants': HUMAN_DECISION,
  'POST /api/agents/{}/host-grants/{}/revoke': HUMAN_DECISION,
  'GET /api/registry/projects/{}/host-grants': PERSONAL_APP,
  'POST /api/registry/projects/{}/host-grants/{}/decision': HUMAN_DECISION,
  'GET /api/employee-portal/assistant/apps': PERSONAL_APP,
  'GET /api/registry/projects/{}/internal-tools/write-preview': ['human-only', '项目管理者审核写授权时，只列候选版本明确申请的市场选项'],
  'POST /api/registry/projects/{}/internal-tools/preview': HUMAN_DECISION,
  'POST /api/registry/projects/{}/internal-tools/write-preview': HUMAN_DECISION,
  'PUT /api/projects/{}/input-default-policy': ['not-yet', '配置默认值字段需要核对来源、修订号和契约摘要，现有记忆工具不维护这项声明'],
  'GET /api/me/apps': PERSONAL_APP,
  'POST /api/me/apps/{}/{}/run': PERSONAL_APP,
  'GET /api/api-market/applications': RESOURCE_ADMIN,
  'POST /api/api-market/connections/list': RESOURCE_ADMIN,
  'POST /api/api-market/connections/save': RESOURCE_ADMIN,
  'POST /api/api-market/connections/options': RESOURCE_ADMIN,
  'GET /api/registry/projects/{}/internal-tools/applications': ['human-only', '项目负责人按可见应用清单指定内部工具接收方'],
  'GET /api/registry/projects/{}/internal-tools': ['human-only', '内部操作范围由业务系统管理者审核，与 MCP 发布分开'],
  'PUT /api/registry/projects/{}/internal-tools': ['human-only', '仅允许业务系统管理者明确批准内部工具范围'],
  'GET /api/platform/resource-access': RESOURCE_ADMIN,
  'GET /api/platform/resource-access/impacts': RESOURCE_ADMIN,
  'POST /api/platform/resource-access/{}/{}/transfer': HUMAN_DECISION,
  'GET /api/platform/resource-access/{}/{}': RESOURCE_ADMIN,
  'GET /api/platform/resource-access/{}/{}/candidates': RESOURCE_ADMIN,
  'GET /api/platform/resource-access/{}/{}/inspection': RESOURCE_ADMIN,
  'PUT /api/platform/resource-access/{}/{}': RESOURCE_ADMIN,
  'POST /api/platform/resource-access/{}/{}/preview': RESOURCE_ADMIN,
  'POST /model/instances/{}/resource-access': RESOURCE_ADMIN,
  'GET /api/prompts/resources/templates': INDEPENDENT_PROMPT,
  'POST /api/prompts/resources/templates': INDEPENDENT_PROMPT,
  'GET /api/prompts/resources/templates/{}/versions': INDEPENDENT_PROMPT,
  'POST /api/prompts/resources/templates/{}/versions': INDEPENDENT_PROMPT,
  'GET /api/prompts/resources/templates/{}/diff': INDEPENDENT_PROMPT,
  'PUT /api/prompts/resources/templates/{}/labels/{}': INDEPENDENT_PROMPT,
  'POST /api/prompts/resources/templates/{}/render': INDEPENDENT_PROMPT,
  'GET ./examples/packing.plugin.json': ['human-only', '管理端随包提供的装箱示例文件，供人检查插件格式'],
  'GET /api/plugins': ['not-yet', '尚未提供已安装插件及其可见扩展项的目录工具'],
  'GET /api/plugins/market': ['not-yet', '企业签名插件目录与 Skill 市场的来源和校验方式不同'],
  'GET /api/plugins/{}/contributions/{}': ['not-yet', '读取扩展内容需要核对插件修订与扩展项权限'],
  'POST /api/plugins/market/preview': ['human-only', '管理员在安装前查看市场包原文并检查摘要和差异'],
  'POST /api/plugins/market/install': ['human-only', '管理员确认来源和版本后安装市场包'],
  'POST /api/plugins/preview': ['human-only', '离线包由人选择本地文件并核对预览'],
  'POST /api/plugins/install': ['human-only', '管理员核对摘要和当前修订后安装离线文件'],
  'POST /api/plugins/{}/state': ['human-only', '插件启停、回退和卸载影响企业可用的扩展项'],
  'POST /api/plugins/{}/pages/{}/run': ['human-only', '管理员在表单确认输入后运行指定修订的插件代码'],
  'POST /api/plugins/{}/tools/{}/run': ['human-only', '控制台直接试运行需要人确认，独立于授权后的 Agent 和工作流调用'],
  'GET /api/plugins/studio/releases': ['not-yet', '未提供按发布状态和作者身份过滤的企业版本列表工具'],
  'GET /api/plugins/studio/releases/{}/{}': ['not-yet', '未提供按作者、审核权限和修订读取插件源码的工具'],
  'POST /api/plugins/studio/check': ['human-only', '工作台校验开发者选定的本地草稿文件'],
  'POST /api/plugins/studio/test': ['human-only', '开发者审阅草稿代码后使用模拟数据运行测试'],
  'POST /api/plugins/studio/submit': ['human-only', '开发者确认插件包和摘要后提交企业审核'],
  'POST /api/plugins/studio/releases/{}/{}/review': HUMAN_DECISION,
  'GET /api/platform/project-resource-grants/references/model/{}': ['not-yet', '按模型反查项目授权关系需要跨项目可见性校验'],
  'GET /model/catalog/governance': ['not-yet', '目录同步状态不包含模型计量汇总和限额'],
  'PUT /model/catalog/governance': ['human-only', '模型限额由平台管理人员设置'],
  'POST /model/chat/probe': ['human-only', '控制台对选定模型执行能力探测，区别于实例连通性检查'],
  'GET /api/platform/personnel': ['not-yet', '账号查询不等同于人员目录'],
  'GET /api/platform/personnel/{}/access': ['not-yet', '未提供按人员汇总的访问权限查询'],
  'GET /api/platform/project-members': ['not-yet', '可访问的项目与可管理成员的项目范围不同'],
  'GET /api/platform/project-members/detail': ['not-yet', '未提供项目成员和角色明细查询'],
  'POST /api/platform/personnel/import/preview': ['not-yet', '人员导入预览包含员工资料与匹配结果'],
  'POST /api/platform/personnel/import/confirm': ['human-decision', '批量新增或更新人员由管理人员确认'],
  'POST /api/platform/personnel/units': ['human-only', '组织单元维护由管理人员操作'],
  'GET /api/a2a-hub/status': ['covered-elsewhere', '控制台读取 A2A 协议公共网关开关状态；AI 通过 reachai_a2a_overview 读取'],
  'GET /api/compliance/erasure-requests': ['not-yet', '近期擦除请求列表服务于合规管理员切换查看；AI 通过 reachai_memory_erasure_get 按 requestId 读取'],
  'POST /api/a2a-hub/publications/{}/revisions': A2A_FROZEN,
  'POST /api/platform/personnel/{}/identities/{}/unbind': ['human-decision', '解除人员与业务身份关联影响身份归属，由管理员核对后执行'],
  'POST /api/platform/personnel/{}/associate': ['human-decision', '人员与账号关联影响身份归属'],
  'POST /api/platform/personnel/{}/preview': ['not-yet', '人员变更影响预览没有对应查询'],
  'POST /api/platform/personnel/{}/sign-in': ['human-decision', '登录资格变更由管理人员决定'],
  'POST /api/platform/project-members/change': ['human-decision', '成员与项目角色调整影响授权范围'],
  'PUT /api/platform/personnel/{}': ['human-only', '人员档案由管理人员维护'],
  'POST /api/me/documents/commands': ['session', '个人文档草稿和版本管理依赖工作台登录态与归属校验，平台 MCP 不接管文档'],
  'POST /api/me/documents/execute': ['session', '个人文档助手使用当前用户的文档和选区，属于文档工作台会话'],
  'POST /api/runtime/agents/execute': ['session', '工作台以用户会话运行已选 Agent，独立于平台 MCP 的配置管理权限'],
  'GET /api/ai-assist/projects/{}/onboarding-manifest': ['secret-shown-once', '接入清单含项目的 AI Coding 密钥，只给项目维护人看'],
  'POST /api/scan-projects/{}/manual-http-apis/import/preview': ['covered-elsewhere', '只解析文档、不写库；智能体能直接读文档，用 reachai_http_apis_upload 上传整理好的接口'],
  'POST /api/scan-projects/{}/manual-http-apis/import/platform-preview': ['covered-elsewhere', '只读取 Dify 应用 / n8n Webhook 列成候选接口、不写库；智能体可以用 reachai_http_apis_upload 上传整理好的接口'],
  'DELETE /api/scan-projects/{}/manual-http-apis/{}': ['human-only', '删除手工来源可能让已接纳的 API 变成来源缺失、无法调用，留给人在详情页确认'],
  'GET /api/me/ai-access/capabilities': ['covered-elsewhere', '个人页按账号展示平台操作，已连接工具通过 reachai_catalog 核对当前凭据可用集合'],
  'POST /api/knowledge/external/test': ['secret-shown-once', '测试外部知识库连接要提交外部系统的 API Key，密钥只给人填写'],
  'PUT /api/knowledge/bases/{}/external': ['secret-shown-once', '修改外部知识库连接要提交外部系统的 API Key，留给人在详情页操作'],
  'GET /api/skills/{}/versions/{}/package': ['covered-elsewhere', '下载整包二进制；AI 用 reachai_skill_file_preview 逐个读取包内文件'],
  'POST /api/skills/{}/versions/{}/approve-and-publish': ['covered-elsewhere', '人在页面一键审核并发布快捷入口；AI 须经 reachai_skill_version_request_review 与 reachai_skill_version_request_lifecycle 申请本人审核'],
  'PATCH /api/ai-assist/projects/{}/ai-coding-access': ['secret-shown-once', '开关项目 AI Coding 密钥，密钥只给人'],
  'POST /api/a2a-hub/credentials/{}:revoke': A2A_FROZEN,
  'POST /api/a2a-hub/credentials/{}:rotate': A2A_FROZEN,
  'POST /api/a2a-hub/credentials/{}:rotate-outbound': A2A_FROZEN,
  'POST /api/a2a-hub/credentials/api-keys': A2A_FROZEN,
  'POST /api/a2a-hub/credentials/outbound-secrets': A2A_FROZEN,
  'POST /api/a2a-hub/principals': A2A_FROZEN,
  'POST /api/a2a-hub/principals/{}:status': A2A_FROZEN,
  'POST /api/a2a-hub/publications': A2A_FROZEN,
  'POST /api/a2a-hub/publications/{}:resume': A2A_FROZEN,
  'POST /api/a2a-hub/publications/{}:suspend': A2A_FROZEN,
  'POST /api/a2a-hub/publications/{}/revisions/{}:preflight': A2A_FROZEN,
  'POST /api/a2a-hub/publications/{}/revisions/{}:publish': A2A_FROZEN,
  'POST /api/a2a-hub/remote-agents:discover': A2A_FROZEN,
  'POST /api/a2a-hub/remote-agents/{}:disable': A2A_FROZEN,
  'POST /api/a2a-hub/remote-agents/{}:enable': A2A_FROZEN,
  'POST /api/a2a-hub/remote-agents/{}:rediscover': A2A_FROZEN,
  'POST /api/a2a-hub/remote-agents/{}/revisions/{}:approve': A2A_FROZEN,
  'POST /api/a2a-hub/remote-agents/{}/revisions/{}:reject': A2A_FROZEN,
  'POST /api/a2a-hub/tasks/{}:cancel': A2A_FROZEN,
  'POST /api/a2a-hub/trust-profiles': A2A_FROZEN,
  'POST /api/a2a-hub/trust-profiles/{}:status': A2A_FROZEN,
  'PUT /api/a2a-hub/trust-profiles/{}': A2A_FROZEN,
  'POST /api/ai-coding-console/tasks/{}/acceptance': HUMAN_DECISION,
  'PATCH /api/registry/projects/{}/retrofit-records/{}': ['human-decision', '团队人工评审备注与归档由人在页面维护；AI 用 reachai_retrofit_record 更新本人提交的改造记录'],
  'POST /api/registry/projects/{}/onboarding-checkpoint/take-over': ['human-decision', '登录的开发者核对批次后将本批接入提醒转给自己'],
  'POST /api/registry/projects/{}/onboarding-checkpoint/risk-decisions': ['human-decision', '敏感写接口是否跳过或保留审批由开发者确认，AI 不能自行放行'],
  'POST /api/registry/projects/{}/business-resources/module-suggestions/confirm': ['human-decision', '跨资源智能归类由项目维护人核对建议和目标模块后确认'],
  'POST /api/registry/projects/{}/onboarding-checkpoint/open': HUMAN_DECISION,
  'POST /api/ai-coding-console/tasks/{}/claim-codes': ['secret-shown-once', '由人签发绑定任务的一次性 MCP 领取码'],
  'POST /api/ai-coding-console/tasks/{}/managed-execution': ['human-only', '启动托管执行会在沙箱里运行编码智能体，由人启动'],
  'POST /api/ai-coding-console/tasks/{}/managed-execution/approvals/{}:resolve': HUMAN_DECISION,
  'POST /api/compliance/erasure-requests/{}/domains/{}/evidence': HUMAN_DECISION,
  'POST /api/employee-portal/assistant/token': ['secret-shown-once', '员工门户的会话令牌'],
  'POST /api/mcp/publications/{}/clients': SECRET_ONCE,
  'POST /api/mcp/publications/{}/clients/{}/rotate': SECRET_ONCE,
  'POST /api/mcp/write-approvals/{}/approve': HUMAN_DECISION,
  'POST /api/mcp/write-approvals/{}/reject': HUMAN_DECISION,
  'POST /api/me/ai-approvals/{}/approve': HUMAN_DECISION,
  'POST /api/me/ai-approvals/{}/reject': HUMAN_DECISION,
  'POST /api/me/ai-approvals/capability-additions/decide': ['human-only', '同批新增能力接纳由本人核对后集中决定。AI 可用 reachai_platform_approval_group 查看原连接各项状态'],
  'POST /api/me/ai-connections': SECRET_ONCE,
  'POST /api/me/ai-connections/{}/review-session': ['secret-shown-once', '配对码由本人在登录会话中签发，模型和连接不能代领'],
  'DELETE /api/me/ai-connections/{}/review-session': ['human-only', '本人在访问凭据中断开指定连接的审批卡片'],
  'POST /api/me/ai-connections/{}/enable': ['human-only', '重新启用已停用的 AI 连接会恢复凭据调用权限，仅限账号本人在浏览器确认'],
  'PUT /api/me/ai-connections/{}': ['human-only', '修改 AI 连接名称或延长凭据有效期仅限账号本人在页面操作，禁止 AI 自行续期'],
  'DELETE /api/me/ai-connections/{}': ['human-only', '彻底删除 AI 连接记录由账号本人在页面操作；AI 可用 reachai_my_ai_connection_revoke 吊销连接'],
  'POST /api/me/ai-connections/{}/sync-permissions': ['human-only', '同步连接权限快照会扩大已发放凭据的委托范围，仅限账号本人在浏览器确认，禁止 AI 自行提权'],
  'GET /api/me/workflow-approvals': ['human-only', '工作流人工确认的待办只给审批人本人在页面上处理'],
  'GET /api/me/conversations': PERSONAL_CONVERSATIONS,
  'GET /api/me/conversations/{}': PERSONAL_CONVERSATIONS,
  'POST /api/me/conversations/{}/resume': ['session', '续接对话还须核对当前业务连接、助手令牌和对话修订号'],
  'GET /api/me/work/summary': PERSONAL_WORK,
  'GET /api/me/work/items': PERSONAL_WORK,
  'GET /api/me/work/items/{}': PERSONAL_WORK,
  'GET /api/me/work/brief': PERSONAL_WORK,
  'GET /api/me/work/brief/models': PERSONAL_WORK,
  'POST /api/me/work/brief/generate': PERSONAL_WORK,
  'GET /api/me/work/report-preferences': PERSONAL_WORK,
  'PUT /api/me/work/report-preferences': PERSONAL_WORK,
  'POST /api/me/work/read-state': PERSONAL_WORK,
  'GET /api/me/workflow-approvals/approver-options': ['covered-elsewhere', '审批人选项只服务于 Studio 配置面板；AI 改草稿时直接写账号名或角色编码'],
  'POST /api/me/workflow-approvals/{}/decision': HUMAN_DECISION,
  'POST /api/me/memories/erase-all': ['human-only', '一次清空本人全部记忆仅限本人；AI 只能提议逐条遗忘'],
  'POST /api/platform/account-management/users': ['human-only', '新建账号会设置初始密码'],
  'POST /api/platform/account-management/users/{}/password-reset': ['human-only', '重置他人密码'],
  'POST /api/platform/auth-providers': ['human-only', '登录方式含第三方密钥，由管理员配置'],
  'POST /api/platform/auth/login': ['session', '人的登录；AI 用自己的平台连接'],
  'POST /api/platform/auth/logout': ['session', '人的登出；AI 连接在「我的 AI 连接」里撤销'],
  'GET /api/platform/auth/sso/providers': ['session', '登录页上的「用业务系统账号登录」按钮，给人登录用'],
  'GET /api/platform/sso-providers': ['human-only', '业务系统登录配置，由管理员在认证源页面维护'],
  'PUT /api/platform/sso-providers/{}': ['human-only', '业务系统登录含 Client Secret，由管理员配置'],
  'GET /api/platform/auth/im-sso/providers': ['session', '企微/飞书移动端网页免登入口与待绑定状态，给人登录用'],
  'GET /api/platform/im-sso-providers': ['human-only', '企微/飞书移动端免登配置，由管理员在认证源页面维护'],
  'PUT /api/platform/im-sso-providers/{}': ['human-only', '企微/飞书移动端免登含应用 Secret，由管理员配置'],
  'GET /api/mcp/usage/audit-export': ['human-only', '审计记录导出给管理人员下载留档，不交给 AI'],
  'PUT /api/mcp/usage/activity/insights/{}': ['human-decision', '推荐给员工的快捷操作由管理人员决定'],
  'DELETE /api/mcp/usage/activity/insights/{}': ['human-decision', '删除归纳结论由管理人员决定'],
  'PUT /api/mcp/usage/activity/settings': ['human-decision', '采集范围和隐私设置由管理人员决定'],
  'POST /api/platform/embed/page-actions/catalog/{}/debug': ['human-only', '在真实页面上调试页面动作'],
  'POST /api/platform/registry-enrollments': SECRET_ONCE,
  'POST /api/runtime/debug-sessions': ['human-only', '交互式调试会话由人在 Studio 里驱动；AI 用只读试运行'],
  'POST /api/runtime/debug-sessions/{}/submit': ['human-only', '交互式调试会话由人在 Studio 里驱动'],
  'POST /api/workflows/studio/debug-node': ['human-only', '单节点调试会真实调用节点；AI 用只读试运行'],
  'POST /api/platform/personal-memory-identity-links': HUMAN_DECISION,
  'POST /api/platform/personal-memory-identity-links/{}/revoke': HUMAN_DECISION,
  'POST /model/chat': ['human-only', '模型对话试玩；AI 工具本身就是模型，连通性测试已开放'],
  'POST /model/chat/stream/events': ['human-only', '模型对话试玩的流式版本'],
  'PUT /api/ai-coding-console/projects/{}/credential-policy': ['human-only', '决定编码智能体能用哪些凭据，由人设置'],
  'POST /api/platform/http-egress-hosts': ['human-only', '内网出站地址白名单涉及 SSRF 边界，由平台管理员在控制台维护'],
  'DELETE /api/platform/http-egress-hosts/{}': ['human-only', '内网出站地址白名单涉及 SSRF 边界，由平台管理员在控制台维护'],
  'PUT /api/platform/project-resource-grants/{}': ['human-only', '项目模型、知识库与只读执行器别名授权涉及资源访问边界，由平台管理员在控制台维护'],
  'DELETE /api/platform/project-resource-grants/{}': ['human-only', '重置项目资源别名授权涉及资源访问边界，由平台管理员在控制台维护'],
  'POST /api/flow-evolution/experience/propose': ['not-yet', '尚无平台工具按工作流版本、节点和历史样本生成待审经验'],
  'POST /api/flow-evolution/experience/{}/review': ['human-decision', '具备发布权限的审核人确认启用或撤销执行经验'],
  'POST /api/flow-evolution/sop/analyze': ['not-yet', '尚无平台工具按授权模型和建议样本分析调整原因'],
  'POST /api/flow-evolution/sop/apply': ['human-decision', '保存候选草稿前需要核对来源修订号和提案，并明确确认'],
  'POST /api/flow-evolution/crystallize': HUMAN_DECISION,
  'PUT /api/flow-evolution/projects/{}/auto-draft': HUMAN_DECISION,
  'POST /api/registry/projects/{}/page-workbench/pages/{}/actions/{}/effect-review': HUMAN_DECISION,
  'POST /api/registry/projects/{}/page-workbench/pages/{}/actions/{}/effect-review/revoke': HUMAN_DECISION,
  'POST /api/platform/auth/sso/{}/password': ['session', '业务系统账号密码登录入口，由员工本人登录使用'],
  'DELETE /api/workflows/{}': ['human-only', '永久删除 Workflow 定义及关联对外 API 配置，留给人在控制台确认'],
  'PUT /api/workflows/{}/external-api': ['secret-shown-once', '开启 Workflow 对外 API 首次会签发仅展示一次的访问密钥，不交给 AI'],
  'POST /api/workflows/{}/external-api/keys': SECRET_ONCE,
  'POST /api/automations/{}:rotate-webhook-secret': SECRET_ONCE,
  'POST /api/runops/workflow-executions/{}/state': ['human-only', '时间旅行修补运行状态与断点分叉重跑可能触发业务节点执行，由人在控制台调试确认'],
  'POST /api/runops/workflow-executions/{}/recover': ['human-only', '从检查点恢复崩溃或断点运行会继续执行工作流，由人在控制台确认'],
  'POST /api/runops/workflow-executions/{}/feedback': HUMAN_DECISION,
  'GET /api/sandbox/overview': ['human-only', '代码与 Skill 沙箱集群及镜像策略属于平台基础设施治理，由平台管理员在控制台查看'],
  'GET /api/sandbox/options': ['human-only', '沙箱运行环境与组件下拉选项，服务于平台控制台配置页'],
  'GET /api/sandbox/executor-options': ['human-only', '托管执行器可选版本与就绪状态，服务于平台控制台配置页'],
  'GET /api/sandbox/executors': ['human-only', '托管执行器可信版本目录与已安装状态，由平台管理员在控制台维护'],
  'GET /api/sandbox/image-import': ['human-only', '离线沙箱镜像导入任务状态，由平台管理员在控制台查看'],
  'POST /api/sandbox/check': ['human-only', '触发沙箱运行时健康与组件探针检测，由平台管理员在控制台执行'],
  'POST /api/sandbox/probe-image': ['human-only', '探测容器镜像 SHA256 与组件清单，由平台管理员在控制台执行'],
  'PUT /api/sandbox/policy': ['human-only', '修改沙箱并发、超时与隔离安全策略涉及宿主机边界，由平台管理员在控制台维护'],
  'POST /api/sandbox/environments': ['human-only', '创建或发布沙箱运行环境与固定镜像绑定，由平台管理员在控制台维护'],
  'DELETE /api/sandbox/environments/{}': ['human-only', '删除沙箱运行环境可能影响绑定工作流，由平台管理员在控制台确认'],
  'POST /api/sandbox/executors': ['human-only', '安装、探针验证、启用、回滚或停用托管执行器版本，由平台管理员在控制台操作'],
  'POST /api/sandbox/executors/import': ['human-only', '上传离线执行器二进制包并校验 SHA256，由平台管理员在控制台操作'],
  'POST /api/sandbox/image-import': ['human-only', '导入离线沙箱镜像包，由平台管理员在控制台操作'],
  'POST /api/automations/preview': ['covered-elsewhere', '仅在控制台预览自动化触发计划时间表、不写库；AI 通过 reachai_automation_request_change 提交本人审核'],
  'POST /api/automations/{}/occurrences/{}:review': HUMAN_DECISION,
  'GET /api/knowledge/bases/{}/import-jobs': ['covered-elsewhere', '知识库近期导入任务列表用于上传弹窗断点恢复；AI 通过 reachai_knowledge_import_job_get 按任务 ID 读取导入状态'],
  'GET /api/agents/business-systems': ['human-only', '按独立应用授权列出可挂载的系统，由应用负责人逐项核对'],
  'POST /api/agents/business-catalog': ['covered-elsewhere', 'Agent 配置页的只读业务能力目录与按员工角色预览投影；AI 通过 reachai_agent_draft_context 与能力查询工具读取'],
}

// Browser storage reviewed file by file. Only shared business state would need a server copy the AI can reach;
// a file not listed here stays unclassified in the report until someone reviews it.
export const STORAGE_CLASSES = {
  'ai-admin-front/src/views/registry/components/OnboardingEmployeeChecks.vue': ['viewer-preference', '员工接入核对进度只记在当前标签页，不代表服务端验收、审批或发布状态'],
  'ai-admin-front/src/utils/platformAuth.ts': ['login-session', '本人登录令牌与用户缓存；AI 用自己的平台连接，不读浏览器令牌'],
  'ai-admin-front/src/views/me/myWorkbench.ts': ['login-session', '工作台按平台会话隔离的标签页业务连接；置顶和最近选择仅为不含凭据的显示偏好，不作为共享业务状态'],
  'ai-admin-front/src/composables/useTheme.ts': ['viewer-preference', '主题'],
  'ai-admin-front/src/composables/useSidebarWorkspace.ts': ['viewer-preference', '按账号记住侧边栏工作台'],
  'ai-admin-front/src/views/agent/AgentDebug.vue': ['viewer-preference', '调试面板宽度'],
  'ai-admin-front/src/views/workflow/studio-canvas/studioPropertyPanel.ts': ['viewer-preference', '属性面板宽度'],
  'ai-admin-front/src/views/dashboard/dashboardLayoutLocalRepository.ts': ['viewer-preference', '本人概览布局，按账号与身份隔离；不跨设备同步'],
  'ai-admin-front/src/components/personal-work/notifications.ts': ['server-reference', '按账号保存服务端通知修订摘要与日期，在本浏览器去重。已读状态由个人工作台在服务端维护'],
  'ai-admin-front/src/composables/consoleInvocationReferences.ts': ['server-reference', '只记调用 invocationId 以便刷新后查询结果；结果在服务端，AI 按 invocationId 查询'],
  'ai-admin-front/src/views/knowledge/KnowledgeFilesTab.vue': ['server-reference', '只记本标签页的导入任务编号。AI 用 reachai_knowledge_import_job_get 按编号读取状态'],
  'ai-admin-front/src/views/workflow/composables/useWorkflowStudioDebugSession.ts': ['server-reference', '只记调试会话编号与创建键。AI 用 reachai_workflow_debug_session_get 按其中一项查询'],
}

export function normalizeRoute(route) {
  return route.replace(/\{[^}]+\}/g, '{}')
}

export function makeReport(inventory, registeredTools, links = LINKS, storageClasses = STORAGE_CLASSES, unopened = UNOPENED) {
  const registry = new Map()
  for (const [method, route, tool, limitation] of links) {
    const key = `${method} ${route}`
    if (registry.has(key)) throw new Error(`duplicate platform AI surface link: ${key}`)
    if (!registeredTools.has(tool)) throw new Error(`platform AI tool is missing: ${tool}`)
    registry.set(key, { tool, limitation })
    if (unopened[key]) throw new Error(`route has a platform AI tool but is still listed as unopened: ${key}`)
  }
  const sites = inventory.sites.filter(site => site.surface === 'admin-frontend').map(site => {
    const key = `${site.method} ${normalizeRoute(site.path)}`
    const link = site.pathResolved && site.methodResolved ? registry.get(key) : undefined
    return { ...site, relatedTool: link?.tool ?? null, limitation: link?.limitation ?? null }
  })
  const storage = inventory.storageSites.filter(site => site.surface === 'admin-frontend')
  const usedLinks = new Set(sites.filter(site => site.relatedTool).map(site => site.method + ' ' + normalizeRoute(site.path)))
  const usedStorage = new Set(storage.map(site => site.file))
  const unmapped = new Map()
  for (const site of sites) {
    if (site.relatedTool) continue
    const key = `${site.method} ${normalizeRoute(site.path)}${site.pathResolved && site.methodResolved ? '' : ' [unresolved]'}`
    unmapped.set(key, (unmapped.get(key) ?? 0) + 1)
  }
  return {
    scope: 'Frontend request sites only. A related tool is partial evidence, not task parity or runtime acceptance.',
    totalSites: sites.length,
    sitesWithRelatedTool: sites.filter(site => site.relatedTool).length,
    sitesWithoutRelatedTool: sites.filter(site => !site.relatedTool).length,
    unresolvedSites: sites.filter(site => !site.pathResolved || !site.methodResolved).length,
    browserStorageSites: storage.length,
    browserStorageByClass: Object.fromEntries([...storage.reduce((counts, site) => {
      const kind = storageClasses[site.file]?.[0] ?? 'unclassified'
      return counts.set(kind, (counts.get(kind) ?? 0) + 1)
    }, new Map())].sort(([a], [b]) => a.localeCompare(b))),
    unclassifiedStorageFiles: [...new Set(storage.filter(site => !storageClasses[site.file]).map(site => site.file))].sort(),
    staleStorageFiles: Object.keys(storageClasses).filter(file => !usedStorage.has(file)).sort(),
    staleLinkedRoutes: [...registry.keys()].filter(route => !usedLinks.has(route)).sort(),
    unmappedByReason: Object.fromEntries([...[...unmapped.keys()].reduce((counts, route) => {
      const kind = unopened[route]?.[0] ?? 'unclassified'
      return counts.set(kind, (counts.get(kind) ?? 0) + 1)
    }, new Map())].sort(([a], [b]) => a.localeCompare(b))),
    unclassifiedUnmappedRoutes: [...unmapped.keys()].filter(route => !unopened[route]).sort(),
    staleUnopenedRoutes: Object.keys(unopened).filter(route => !unmapped.has(route)).sort(),
    unmappedRoutes: [...unmapped.entries()].sort(([a], [b]) => a.localeCompare(b))
      .map(([route, count]) => ({ route, count, reason: unopened[route] ?? null })),
    sites,
  }
}

export function readPlatformToolSources(root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..')) {
  const dir = path.join(root,
    'services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/application/platform')
  const read = name => fs.readFileSync(path.join(dir, name), 'utf8')
  const protocol = read('McpPlatformProtocolService.java')
  const registered = new Set([...protocol.matchAll(/catalog\.addAll\((\w+)\.TOOLS\)/g)].map(([, name]) => name))
  const sources = [read('McpPlatformGatewayTools.java')]
  for (const file of fs.readdirSync(dir).filter(name => name.endsWith('.java')).sort()) {
    const source = read(file)
    const name = file.slice(0, -5)
    if (!registered.has(name) && !/new Tool\("reachai_/.test(source)) continue
    if (!registered.delete(name) || !protocol.includes(name + '.dispatch(')) {
      throw new Error('Unregistered platform operation provider or missing dispatcher: ' + name)
    }
    const actions = new Set([...source.matchAll(/case\s+((?:"reachai_\w+"(?:,\s*)?)+)\s*->/g)]
      .flatMap(([, labels]) => labels.match(/reachai_\w+/g)))
    for (const [, operation] of source.matchAll(/new Tool\("(reachai_\w+)"/g)) {
      if (!actions.delete(operation)) throw new Error('Missing dispatcher or repeated platform operation: ' + operation)
    }
    if (actions.size) throw new Error('Unregistered platform operations: ' + [...actions].join(', '))
    sources.push(source)
  }
  if (registered.size) throw new Error('Missing platform operation providers: ' + [...registered].join(', '))
  const transport = path.resolve(dir, '../../api/protocol')
  const card = fs.readFileSync(path.join(transport, 'McpApprovalApp.java'), 'utf8')
  const endpoint = fs.readFileSync(path.join(transport, 'McpEndpointController.java'), 'utf8')
  if (!endpoint.includes('approvalApp.descriptor()') || !endpoint.includes('approvalApp.readArguments(')
      || !card.includes('static final String TOOL = "reachai_review"')
      || !endpoint.includes('approvalApp.managedDescriptor()') || !endpoint.includes('approvalApp.managedTaskId(')
      || !card.includes('static final String MANAGED_TOOL = "reachai_managed_review"')) {
    throw new Error('Missing optional approval card descriptor or read-only dispatch')
  }
  sources.push(card)
  return sources.join('\n')
}

export function registeredPlatformTools(source = readPlatformToolSources()) {
  const names = new Set([...source.matchAll(/new Tool\("([A-Za-z0-9_]+)"/g)].map(match => match[1]))
  if (source.includes('static final String TOOL = "reachai_review"')) names.add('reachai_review')
  if (source.includes('static final String MANAGED_TOOL = "reachai_managed_review"')) names.add('reachai_managed_review')
  const gateways = new Map([...source.matchAll(/static final String (\w+) = "(reachai_\w+)";/g)]
    .map(([, key, name]) => [key, name]))
  for (const [, key] of source.matchAll(/tools\.add\(descriptor\((\w+),/g)) {
    if (!gateways.has(key)) throw new Error('Missing platform gateway descriptor name: ' + key)
    names.add(gateways.get(key))
  }
  return names
}

// Match the names the service uses to recommend operation schemas. The Python SDK
// package also uses this prefix but does not identify a platform operation.
export function staleOperationRefs(source, tools) {
  return [...new Set(source.match(/\breachai_[a-z][a-z0-9_]*[a-z0-9]\b/g))]
    .filter(name => name !== 'reachai_fastapi' && !tools.has(name))
}

export function checkPlatformGuides(root, tools) {
  const base = path.join(root, 'services/reachai-control-service/src/main/resources/ai-assist')
  const staleReferences = []
  const obsoleteEntries = []
  let checkedFiles = 0
  for (const section of ['guides', 'skills']) {
    const dir = path.join(base, section)
    for (const file of fs.readdirSync(dir, { recursive: true }).filter(f => f.endsWith('.md')).sort()) {
      const source = fs.readFileSync(path.join(dir, file), 'utf8')
      const stale = staleOperationRefs(source, tools)
      if (stale.length) staleReferences.push({ file: section + '/' + file, names: stale })
      const entries = source.match(/待办与审核|我的 AI 申请|业务页面工作台|MCP 互联中心|项目详情 → 嵌入授权与会话审计/g)
      if (entries) obsoleteEntries.push({ file: section + '/' + file, entries: [...new Set(entries)] })
      checkedFiles++
    }
  }
  return { checkedFiles, staleReferences, obsoleteEntries }
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  const root = process.cwd()
  const source = readPlatformToolSources(root)
  const tools = registeredPlatformTools(source)
  const report = makeReport(buildInventory(root), tools)
  report.platformToolsIncludingGateways = tools.size
  report.guidance = checkPlatformGuides(root, tools)
  if (process.argv.includes('--json')) {
    console.log(JSON.stringify(report, null, 2))
  } else {
    const { sites, unmappedRoutes, ...summary } = report
    console.log(JSON.stringify({ ...summary, uniqueUnmappedRoutes: unmappedRoutes.length }, null, 2))
    console.log('Use --json for mapped and unmapped request sites; browser storage is classified by STORAGE_CLASSES; unclassified files still need review.')
  }
}
