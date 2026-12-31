package com.enterprise.ai.control.mcp.application.platform;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Search hints for common tasks. These only affect discovery, never select an executor or authorize a call.
 * Prefer explicit action + subject pairs. Ambiguous requests fall back to the ordinary catalog.
 */
final class McpPlatformTaskSearch {
    private McpPlatformTaskSearch() {}

    record Hint(String topic, List<String> names) {
        int priority(String name) {
            int index = names.indexOf(name);
            return index < 0 ? 0 : names.size() - index;
        }
    }

    private record Rule(Pattern subject, Pattern intent, Hint hint) {
        boolean matches(String query) {
            return subject.matcher(query).find() && intent.matcher(query).find();
        }
    }

    private static Rule rule(String subject, String intent, String topic, String... names) {
        return new Rule(Pattern.compile(subject), Pattern.compile(intent), new Hint(topic, List.of(names)));
    }

    private static final String WORKFLOW = "工作流|workflow";
    private static final String AGENT = "智能体|agent";
    private static final String CREATE = "创建|新建|建一|新增|搭建|create";
    private static final String CHANGE = "编辑|修改|调整|更改|保存|edit|update";
    private static final String CHECK = "校验|能不能发布|能否发布|可否发布|发布检查|发布前检查|validate";
    private static final String PUBLISH = "^(?!.*(?:" + CHECK + ")).*(发布|上线|publish)";
    private static final String DIAGNOSE = "失败|排查|诊断|报错|异常|错误|为什么|原因|diagnos";
    // A project is often just the scope. "有哪些权限" elsewhere in a task is not a project lookup.
    private static final String PROJECT_LIST = "项目列表|(?:有哪些|列出|查看|查一下)(?:所有|可见|我的|已接入)?项目(?:$|[？?。])|list projects|projects? list";
    private static final String SCHEDULE = "自动化|定时|每天|每日|每周|每月|周期执行|automation";

    private static final String APPROVAL_QUERY = "进度|状态|查询|列表|到哪";
    private static final String CODING_TASK = "编码任务|编程任务|ai *coding *任务";
    private static final String LEGACY = "老系统|旧系统|无源码|(?:无法|不能|不方便|不)(?:修改|改)(?:源码|源代码|代码)";

    private static final List<Rule> RULES = List.of(
            rule("流程改进|流程进化|执行经验|流程经验|sop", "经验", "flow-evolution",
                    "reachai_flow_evolution_experience_list", "reachai_flow_evolution_overview"),
            rule("流程改进|流程进化|sop", "效果|比较|对比", "flow-evolution",
                    "reachai_flow_evolution_sop_effects", "reachai_flow_evolution_overview"),
            rule("流程改进|流程进化|sop", "预览|历史样本|节点改动", "flow-evolution",
                    "reachai_flow_evolution_sop_preview", "reachai_flow_evolution_overview"),
            rule("流程改进|流程进化", "总览|热点|统计", "flow-evolution", "reachai_flow_evolution_overview"),
            rule(WORKFLOW, "列表|搜索|查找|有哪些工作流|列出|list|search", "workflow-draft", "reachai_workflows_search"),
            rule("知识库", "统计|命中|看板|使用情况|解析进度", "knowledge-usage",
                    "reachai_knowledge_stats", "reachai_knowledge_dashboard", "reachai_knowledge_bases_list"),
            rule("知识库", "引用|依赖|被哪些", "knowledge-usage", "reachai_knowledge_usage", "reachai_knowledge_bases_list"),
            rule("模型|token|ai 用量|mcp", "用量(?!明细|证据)|费用|成本|消耗|开销", "usage-analysis",
                    "reachai_mcp_usage_cost", "reachai_mcp_usage_routes"),
            rule("员工|mcp", "使用情况|调用统计|使用统计|多少人在用", "usage-analysis",
                    "reachai_mcp_usage", "reachai_mcp_overview"),
            rule("员工|页面|操作", "重复操作|高频|操作习惯", "usage-analysis",
                    "reachai_mcp_usage_activity_insights", "reachai_mcp_usage_activity"),
            rule("用户操作|员工操作|主动感知", "采集设置|采集范围|保留天数|隐藏姓名|隐私设置", "usage-analysis",
                    "reachai_mcp_usage_activity_settings"),
            rule("用量明细|用量证据|使用明细|使用证据", "查看|查询|核对|排查", "usage-analysis",
                    "reachai_mcp_usage", "reachai_mcp_usage_evidence"),
            rule("mcp", "改名|重命名|修改名称", "mcp-publication", "reachai_mcp_publications_list", "reachai_mcp_publication_rename"),
            rule("mcp", "增删|添加条目|移除条目|编辑草稿|调整范围", "mcp-publication",
                    "reachai_mcp_publication_get", "reachai_mcp_publication_add_item", "reachai_mcp_publication_add_items_batch",
                    "reachai_mcp_publication_remove_item", "reachai_mcp_publication_precheck"),
            rule(LEGACY, "接入|对接|导入接口", "http-api-import",
                    "reachai_projects_list", "reachai_http_apis_list", "reachai_http_api_get", "reachai_http_apis_upload",
                    "reachai_http_apis_batch_accept"),
            rule("合同|文档|单据", "(?:填|回写|录入).{0,10}(?:表单|字段)|表单.{0,6}(?:填|回写)", "document-form",
                    "reachai_embed_pages", "reachai_embed_page_actions", "reachai_page_workbench_read", "reachai_embed_readiness"),
            rule("^(?!.*(?:" + LEGACY + "|继续接入|恢复接入|接入进度|接入批次|业务资源|资源接入|业务模块|改造记录|体检|接入情况|是否接入|接入状态|接入检查|接入失败|模型|model|员工接入|市场 *api|api *市场|数据索引|业务索引)).*(?:接入|erp|业务系统)",
                    "接入 *reachai|支持.{0,5}对话|接入(?:当前|这个|新)?(?:仓库|项目|业务系统)|(?:当前仓库|当前项目|这个项目|新项目|业务系统).{0,8}接入|首次接入|sdk *接入", "project-onboarding",
                    "reachai_projects_list", "reachai_onboarding_resources", "reachai_project_onboarding_start"),
            rule("^(?!.*(?:改造记录)).*(?:接入|改造|盘点|扫描)",
                    "选择.{0,8}模块|勾选.{0,8}模块|确认.{0,8}范围|模块全选|全部模块|接入断点|接入批次|业务资源|资源接入|盘点.{0,6}(?:业务资源|业务模块)|候选模块", "business-resources",
                    "reachai_onboarding_checkpoint", "reachai_onboarding_modules_select", "reachai_onboarding_await_decision"),
            rule("^(?!.*(?:接入批次|业务资源|资源接入|接入断点)).*(?:改造记录|ai *改造)",
                    "汇报|留存|评估|更新|继续完善|对账|列表|查看|查询", "capability-retrofit",
                    "reachai_retrofit_records", "reachai_retrofit_record", "reachai_projects_list"),
            rule("^(?!.*(?:批次|模块|资源|断点)).*接入", "接入进度|继续接入|恢复接入", "project-workbench-onboarding",
                    "reachai_ai_coding_tasks", "reachai_ai_coding_task_context"),
            rule(CODING_TASK + "|领取码", "继续|续接|领取|恢复", "ai-coding-task",
                    "reachai_ai_coding_task_context", "reachai_ai_coding_task_claim", "reachai_ai_coding_task_events",
                    "reachai_ai_coding_task_questions"),
            rule(CODING_TASK, "查看|进度|状态|列表|查询|列出|有哪些|找回", "ai-coding-task",
                    "reachai_ai_coding_tasks", "reachai_ai_coding_task_get", "reachai_ai_coding_task_questions"),
            rule(CODING_TASK, "回答|答复|回复", "ai-coding-task",
                    "reachai_ai_coding_task_questions", "reachai_ai_coding_question_answer", "reachai_ai_coding_task_event"),
            rule(WORKFLOW, CHECK, "workflow-draft",
                    "reachai_workflow_validate_release", "reachai_workflows_search", "reachai_workflow_working_copy"),
            rule(WORKFLOW + "|固化成流程", CREATE + "|固化成|整理成", "workflow-draft",
                    "reachai_workflow_create_draft", "reachai_workflows_search", "reachai_workflow_node_types"),
            rule(WORKFLOW, CHANGE, "workflow-draft",
                    "reachai_workflow_working_copy", "reachai_workflows_search", "reachai_workflow_preview_patch",
                    "reachai_workflow_save_patch"),
            rule(WORKFLOW, PUBLISH, "workflow-draft",
                    "reachai_workflow_request_publish", "reachai_workflow_validate_release", "reachai_workflow_working_copy"),
            rule("业务模块", CREATE, "business-resources",
                    "reachai_project_business_resources_get", "reachai_project_business_module_create"),
            rule("业务模块", "重命名|改名|修改名称", "business-resources",
                    "reachai_project_business_resources_get", "reachai_project_business_module_update"),
            rule("主归属|模块归属|资源归属|跨模块引用|业务分类|能力分类", "调整|变更|修改|归类|整理|设置", "business-resources",
                    "reachai_project_business_resources_get", "reachai_project_business_resources_assign"),
            rule("业务模块|主归属|模块归属|资源归属|跨模块引用|业务分类|能力分类", "查询|查看|核对|列出|有哪些", "business-resources",
                    "reachai_project_business_resources_get"),
            rule("业务语义|语义卡|业务词典", "查看|查询|核对|列出", "business-semantics",
                    "reachai_project_semantics_get", "reachai_project_business_resources_get"),
            rule("业务语义|语义卡|业务词典", "提取|补齐|上报|登记|补充", "business-semantics",
                    "reachai_project_semantics_get", "reachai_project_business_resources_get", "reachai_project_semantics_upsert"),
            rule("查询默认值|默认值字段|字段默认值|默认值策略", "查看|查询|检查|哪些|核对", "input-defaults",
                    "reachai_project_input_default_policy_get", "reachai_business_methods_list", "reachai_http_apis_list"),
            rule("调用权限|工具权限|角色权限|权限规则", "查看|查询|核对|检查|解释|为什么|能否|哪些", "tool-acl",
                    "reachai_tool_acl_explain", "reachai_tool_acl_list", "reachai_tool_acl_roles", "reachai_mcp_publication_resolve_preview"),
            rule("调用权限|工具权限|角色权限|角色.{0,8}批量|权限规则", "批量授权|授予|开通|批量赋权|批量允许|批量拒绝", "tool-acl",
                    "reachai_tool_acl_explain", "reachai_tool_acl_list", "reachai_mcp_publication_resolve_preview",
                    "reachai_tool_acl_request_batch_grant"),
            rule("业务方法|能力变更|方法变更", "接纳|采纳|评审|忽略|回滚", "capability-review",
                    "reachai_capability_changes", "reachai_capability_references", "reachai_capability_change_request_review",
                    "reachai_platform_approval_group", "reachai_platform_approval_status"),
            rule("能力变更|方法变更|批量接纳申请", "查询|查看|列出|核对", "capability-review",
                    "reachai_capability_changes", "reachai_capability_references", "reachai_platform_approval_group"),
            rule("页面动作|页面操作", "效果审核|审核记录|影响面|核对|查看", "page-workbench",
                    "reachai_page_workbench_read", "reachai_page_action_effect_review_get"),
            rule("项目提示词|项目.{0,12}提示词模板", "查看|版本|渲染|查询|对比", "prompt-registry",
                    "reachai_prompts_list", "reachai_prompt_get", "reachai_prompt_versions", "reachai_prompt_diff", "reachai_prompt_render"),
            rule(AGENT, "历史版本|版本详情|查看.{0,12}版本|对比.{0,12}版本|比较.{0,12}版本", "agent-config",
                    "reachai_agent_config_versions", "reachai_agent_config_version_get", "reachai_agents_list"),
            rule(AGENT, CREATE, "agent-config",
                    "reachai_agent_create", "reachai_agents_list", "reachai_agent_draft_context", "reachai_agent_save_draft"),
            rule(AGENT, CHANGE, "agent-config",
                    "reachai_agent_draft_context", "reachai_agents_list", "reachai_agent_save_draft"),
            rule(AGENT, PUBLISH, "agent-config",
                    "reachai_agent_request_publish", "reachai_agent_draft_context", "reachai_agents_list"),
            rule("运行|执行记录|trace", DIAGNOSE, "run-diagnose",
                    "reachai_run_diagnostics", "reachai_runs_list", "reachai_run_get", "reachai_trace_get", "reachai_run_overview"),
            rule("接入|项目|业务系统|sdk", "体检|接入情况|是否接入|接入状态|接入检查|接入失败", "doctor-project",
                    "reachai_doctor", "reachai_projects_list", "reachai_registry_instances"),
            rule("项目|project", PROJECT_LIST, "project-overview", "reachai_projects_list"),
            rule("知识库|企业.{0,4}知识|知识资料", "导入|入库|上传|交给|import", "knowledge-import",
                    "reachai_knowledge_bases_list", "reachai_upload_get", "reachai_knowledge_import_job_submit",
                    "reachai_knowledge_import_job_get", "reachai_knowledge_import_job_request_commit"),
            rule("^(?!.*(?:" + WORKFLOW + "|固化|" + AGENT + ")).*(?:skill|技能)",
                    "列表|可见|搜索|查找|探查|导入|评审|市场", "skill-manage",
                    "reachai_skills_list", "reachai_skill_market_search", "reachai_skill_package_discover", "reachai_skill_version_request_review"),
            rule("^(?!.*(?:" + WORKFLOW + "|固化|" + AGENT + ")).*(?:api *市场|市场.{0,6}(?:api|外部接口))",
                    "查看|浏览|可用|评估|核对|绑定|挂载", "api-market-integrate",
                    "reachai_api_market_entries", "reachai_api_market_entry", "reachai_api_market_overview"),
            rule("业务数据索引|业务索引",
                    "查看|查询|状态|失败|创建|新建|重建|同步|检索", "biz-index-manage",
                    "reachai_business_indexes_list", "reachai_business_index_get", "reachai_business_index_stats", "reachai_business_index_failures"),
            rule("模型|model", "连通|连接测试|测试连接|测试模型|可用性", "model-manage",
                    "reachai_model_test", "reachai_models_list", "reachai_model_get"),
            rule("模型|model", "接入|配置|创建|新增|添加", "model-manage",
                    "reachai_models_list", "reachai_model_templates_list", "reachai_model_request_change"),
            rule("mcp|员工.*自己的.{0,16}(codex|claude|ai)", "^(?!.*(?:改名|重命名|修改名称|添加条目|移除条目|增删|调整范围|编辑草稿)).*(发布|开放|员工接入|办理?业务)", "mcp-publication",
                    "reachai_mcp_publications_list", "reachai_mcp_publication_create", "reachai_mcp_publication_employee_access",
                    "reachai_mcp_publication_precheck", "reachai_mcp_publication_request_change"),
            rule(SCHEDULE, "暂停|停用|pause", "automation-manage",
                    "reachai_automation_pause", "reachai_automation_get", "reachai_automations_list"),
            rule(SCHEDULE, "生成|发送|调度|汇报|报告|创建|新建|运行|执行", "automation-manage",
                    "reachai_automations_list", "reachai_automation_readiness", "reachai_automation_request_change"),
            rule("员工.*(审批|审核)|(审批|审核).*员工", APPROVAL_QUERY, "mcp-publication",
                    "reachai_mcp_employee_write_approvals", "reachai_mcp_employee_write_approval_get"),
            rule("^(?!.*员工).*(审批|审核)", APPROVAL_QUERY, "platform-basics",
                    "reachai_platform_approval_status", "reachai_platform_approvals_list")
    );

    private static final Pattern NEGATED = Pattern.compile("不要|不用|(?<!能)不能|暂不|不允许|禁止|别再|先别|不想|无需|不发布|不执行|不保存|不修改|不创建");
    private static final Pattern NO_RELEASE = Pattern.compile("(?:不要|不用|暂不|先别|无需|不想|不)(?:发布|上线)");
    private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z0-9]+(?:_[a-zA-Z0-9]+)+");
    private static final Pattern CREATION = Pattern.compile(CREATE);
    private static final Hint AGENT_INSPECT = new Hint("agent-config",
            List.of("reachai_agents_list", "reachai_agent_draft_context"));
    private static final Hint WORKFLOW_INSPECT = new Hint("workflow-draft",
            List.of("reachai_workflows_search", "reachai_workflow_working_copy"));

    static Hint find(String raw) {
        if (raw == null || raw.isBlank() || IDENTIFIER.matcher(raw.trim()).matches()) return null;
        String original = raw.toLowerCase(Locale.ROOT);
        // A draft-only boundary can accompany a positive task. Never turn it into a publish hint.
        String query = NO_RELEASE.matcher(original).replaceAll("");
        boolean noRelease = !original.equals(query);
        if (NEGATED.matcher(query).find() || (noRelease && query.matches(".*(?:发布|上线|publish).*"))) return null;
        if (CREATION.matcher(query).find()) query = query.replace("只保存草稿", "");
        Hint match = null;
        for (Rule rule : RULES) {
            if (!rule.matches(query)) continue;
            if (match != null) return null;
            match = rule.hint();
        }
        if (noRelease && match == null) {
            boolean agent = query.matches(".*(?:" + AGENT + ").*");
            boolean workflow = query.matches(".*(?:" + WORKFLOW + ").*");
            if (agent != workflow) return agent ? AGENT_INSPECT : WORKFLOW_INSPECT;
        }
        return match;
    }

    static List<Hint> hints() {
        return java.util.stream.Stream.concat(RULES.stream().map(Rule::hint),
                java.util.stream.Stream.of(AGENT_INSPECT, WORKFLOW_INSPECT)).toList();
    }
}
