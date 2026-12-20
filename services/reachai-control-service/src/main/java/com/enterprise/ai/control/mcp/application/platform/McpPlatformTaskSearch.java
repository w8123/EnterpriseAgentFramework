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
    private static final String LEGACY = "老系统|旧系统|无源码|(?:无法|不能|不方便|不)(?:修改|改)(?:源码|源代码|代码)";

    private static final List<Rule> RULES = List.of(
            rule(WORKFLOW, "列表|搜索|查找|有哪些工作流|列出|list|search", "workflow-draft", "reachai_workflows_search"),
            rule("知识库", "统计|命中|看板|使用情况|解析进度", "knowledge-usage",
                    "reachai_knowledge_stats", "reachai_knowledge_dashboard", "reachai_knowledge_bases_list"),
            rule("知识库", "引用|依赖|被哪些", "knowledge-usage", "reachai_knowledge_usage", "reachai_knowledge_bases_list"),
            rule("模型|token|ai 用量|mcp", "用量|费用|成本|消耗|开销", "usage-analysis",
                    "reachai_mcp_usage_cost", "reachai_mcp_usage_routes"),
            rule("员工|mcp", "使用情况|调用统计|使用统计|多少人在用", "usage-analysis",
                    "reachai_mcp_usage", "reachai_mcp_overview"),
            rule("员工|页面|操作", "重复操作|高频|操作习惯", "usage-analysis",
                    "reachai_mcp_usage_activity_insights", "reachai_mcp_usage_activity"),
            rule("mcp", "改名|重命名|修改名称", "mcp-publication", "reachai_mcp_publications_list", "reachai_mcp_publication_rename"),
            rule("mcp", "增删|添加条目|移除条目|编辑草稿|调整范围", "mcp-publication",
                    "reachai_mcp_publication_get", "reachai_mcp_publication_add_item", "reachai_mcp_publication_remove_item", "reachai_mcp_publication_precheck"),
            rule(LEGACY, "接入|对接|导入接口", "http-api-import",
                    "reachai_projects_list", "reachai_http_apis_list", "reachai_http_api_get", "reachai_http_apis_upload"),
            rule("合同|文档|单据", "(?:填|回写|录入).{0,10}(?:表单|字段)|表单.{0,6}(?:填|回写)", "document-form",
                    "reachai_embed_pages", "reachai_embed_page_actions", "reachai_page_workbench_read", "reachai_embed_readiness"),
            rule("^(?!.*(?:" + LEGACY + ")).*(?:接入|erp|业务系统)", "接入 reachai|接入reachai|支持.{0,5}对话|接入当前仓库", "project-onboarding",
                    "reachai_projects_list", "reachai_onboarding_resources", "reachai_project_onboarding_start"),
            rule("编码任务|编程任务|领取码", "继续|续接|领取|恢复", "ai-coding-task",
                    "reachai_ai_coding_task_context", "reachai_ai_coding_task_claim", "reachai_ai_coding_task_events"),
            rule(WORKFLOW, CHECK, "workflow-draft",
                    "reachai_workflow_validate_release", "reachai_workflows_search", "reachai_workflow_working_copy"),
            rule(WORKFLOW + "|固化成流程", CREATE + "|固化成|整理成", "workflow-draft",
                    "reachai_workflow_create_draft", "reachai_workflows_search", "reachai_workflow_node_types"),
            rule(WORKFLOW, CHANGE, "workflow-draft",
                    "reachai_workflow_working_copy", "reachai_workflows_search", "reachai_workflow_preview_patch",
                    "reachai_workflow_save_patch"),
            rule(WORKFLOW, PUBLISH, "workflow-draft",
                    "reachai_workflow_request_publish", "reachai_workflow_validate_release", "reachai_workflow_working_copy"),
            rule(AGENT, CREATE, "agent-config",
                    "reachai_agent_create", "reachai_agents_list", "reachai_agent_draft_context", "reachai_agent_save_draft"),
            rule(AGENT, CHANGE, "agent-config",
                    "reachai_agent_draft_context", "reachai_agents_list", "reachai_agent_save_draft"),
            rule(AGENT, PUBLISH, "agent-config",
                    "reachai_agent_request_publish", "reachai_agent_draft_context", "reachai_agents_list"),
            rule("运行|执行记录|trace", DIAGNOSE, "run-diagnose",
                    "reachai_run_diagnostics", "reachai_runs_list", "reachai_run_get", "reachai_trace_get"),
            rule("接入|项目|业务系统|sdk", "体检|接入情况|是否接入|接入状态|接入检查|接入失败", "doctor-project",
                    "reachai_doctor", "reachai_projects_list", "reachai_registry_instances"),
            rule("项目|project", PROJECT_LIST, "project-overview", "reachai_projects_list"),
            rule("知识库|企业.{0,4}知识|知识资料", "导入|入库|上传|交给|import", "knowledge-import",
                    "reachai_knowledge_bases_list", "reachai_upload_get", "reachai_knowledge_import_job_submit",
                    "reachai_knowledge_import_job_get", "reachai_knowledge_import_job_request_commit"),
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
