package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.common.capability.ConsoleCapabilityInvocationContracts;
import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy;
import com.enterprise.ai.control.governance.ControlToolAclPlatformOperations;
import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.*;
import com.enterprise.ai.control.mcp.application.port.McpPlatformCatalogResourcePort.Area;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.*;

/** Project catalog, business systems, business methods, HTTP APIs, API market, and API graph Platform MCP tools. */
final class McpPlatformCapabilityTools {

    static final List<Tool> TOOLS = List.of(
            new Tool("reachai_business_system_get", "读取一个业务系统（扫描项目）的配置与接入状态；不返回已保存的密钥。与业务系统页面使用同一入口和权限。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("业务系统编号")), List.of("projectId")),
            new Tool("reachai_business_system_operation_blockers", "查看删除或重新扫描一个业务系统前会被哪些引用阻止。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("业务系统编号"),
                    "operation", Map.of("type", "string", "enum", List.of("DELETE", "RESCAN"), "description", "准备进行的操作")),
                    List.of("projectId", "operation")),
            new Tool("reachai_business_system_tools", "列出业务系统扫描出的接口与工具；默认摘要视图。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("业务系统编号"),
                    "view", Map.of("type", "string", "enum", List.of("summary", "full"), "description", "视图")), List.of("projectId")),
            new Tool("reachai_business_system_tool_get", "读取业务系统中一个扫描接口的来源详情。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("业务系统编号"), "scanToolId", integer("扫描接口编号")),
                    List.of("projectId", "scanToolId")),
            new Tool("reachai_business_system_sources", "分页查看业务系统的扫描来源，可按关键词或模块筛选。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("业务系统编号"), "current", integer("页码，从 1 开始"),
                    "size", integer("每页数量，1–100"), "keyword", text("搜索词"), "moduleId", integer("模块编号"),
                    "ungrouped", Map.of("type", "boolean", "description", "只看未分组来源")), List.of("projectId")),
            new Tool("reachai_business_system_sensitive_status", "查看业务系统敏感数据扫描的进度与结果摘要。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("业务系统编号"), "taskId", text("可选的扫描任务标识")),
                    List.of("projectId")),
            new Tool("reachai_business_system_rescan", "重新扫描一个业务系统，刷新扫描出的接口。先用 reachai_business_system_operation_blockers 查看阻塞项；被引用阻塞时返回 BUSINESS_SYSTEM_OPERATION_BLOCKED。结果未知时重新读取业务系统，不直接再次扫描。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("业务系统编号")), List.of("projectId"), false),
            new Tool("reachai_business_system_reconcile_tools", "按最新扫描结果对齐业务系统的工具清单，与页面上的「对齐工具」相同。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("业务系统编号")), List.of("projectId"), false),
            new Tool("reachai_business_system_sdk_access_check", "检查业务系统的 SDK 接入是否就绪，并记录检查结果。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("业务系统编号")), List.of("projectId"), false),
            new Tool("reachai_business_system_sdk_sync_scan", "让业务系统里的 SDK 重新上报接口，与页面上的「SDK 扫描」相同。结果未知时重新读取业务系统，不直接再次触发。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("业务系统编号")), List.of("projectId"), false),
            new Tool("reachai_business_system_tool_rescan_from_source", "按来源重新扫描业务系统中的单个接口；扫描结果已过期时返回 BUSINESS_SYSTEM_OPERATION_BLOCKED，先重新读取接口。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("业务系统编号"), "scanToolId", integer("扫描接口编号")),
                    List.of("projectId", "scanToolId"), false),
            new Tool("reachai_http_apis_upload", "把你在业务系统代码里找到的 HTTP 接口上传到 ReachAI 项目（一次最多 200 个）。"
                    + "先用 reachai_projects_list 找到项目编号；只传结构，不要传域名、Token、密码或示例值。"
                    + "同一方法加路径再次上传会覆盖，不会重复。上传后是「待接纳」，人在业务能力页面接纳后才能调用。返回每一项的成功或失败原因。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("业务系统编号"),
                    "apis", Map.of("type", "array", "minItems", 1, "maxItems", 200, "description", "要上传的接口",
                            "items", Map.of("type", "object", "additionalProperties", false, "required", List.of("httpMethod", "path"),
                                    "properties", Map.ofEntries(
                                            Map.entry("httpMethod", Map.of("type", "string", "enum", List.of("GET", "POST", "PUT", "PATCH", "DELETE"))),
                                            Map.entry("path", text("以 / 开头的路径，不含域名、项目 context-path 和查询串；路径参数写成 {id}")),
                                            Map.entry("sideEffect", Map.of("type", "string", "enum", List.of("READ_ONLY", "IDEMPOTENT_WRITE", "WRITE", "IRREVERSIBLE"),
                                                    "description", "操作性质；不传时 GET 视为只读，其他视为写入")),
                                            Map.entry("parameters", Map.of("type", "array", "maxItems", 50, "description", "路径参数和查询参数",
                                                    "items", Map.of("type", "object", "additionalProperties", false, "required", List.of("name", "location"),
                                                            "properties", Map.of("name", text("参数名"),
                                                                    "location", Map.of("type", "string", "enum", List.of("PATH", "QUERY")),
                                                                    "type", Map.of("type", "string", "enum", List.of("string", "integer", "number", "boolean")),
                                                                    "required", Map.of("type", "boolean"),
                                                                    "description", text("参数说明"))))),
                                            Map.entry("requestBody", Map.of("type", "object", "additionalProperties", false, "description", "请求体；GET 不传",
                                                    "properties", Map.of("contentType", Map.of("type", "string", "enum", List.of("application/json", "text/plain")),
                                                            "required", Map.of("type", "boolean"),
                                                            "schema", Map.of("type", "object", "description", "请求体的 JSON Schema（type/properties/items/required/description）")))),
                                            Map.entry("responseType", Map.of("type", "string", "enum", List.of("object", "array"), "description", "JSON 响应是对象还是数组，默认对象")),
                                            Map.entry("authentication", Map.of("type", "object", "additionalProperties", false, "description", "接口鉴权方式，不传表示未知",
                                                    "properties", Map.of("mode", Map.of("type", "string", "enum", List.of("UNKNOWN", "NONE", "BEARER", "API_KEY_HEADER")),
                                                            "headerName", text("API_KEY_HEADER 时的请求头名称")))),
                                            Map.entry("businessGroups", Map.of("type", "array", "maxItems", 30, "items", Map.of("type", "string", "maxLength", 64),
                                                    "description", "业务分类，比如 Controller 所属模块")))))),
                    List.of("projectId", "apis"), false),
            new Tool("reachai_business_system_sensitive_scan", "用指定模型启动业务系统的敏感数据扫描（会消耗模型调用）；已有扫描在运行时返回 BUSINESS_SYSTEM_OPERATION_BLOCKED。用 reachai_business_system_sensitive_status 查看进度。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("业务系统编号"), "modelInstanceId", text("模型实例标识")),
                    List.of("projectId", "modelInstanceId"), false),
            new Tool("reachai_business_system_request_change", "申请本人审核一次业务系统配置修改：新建、修改基本信息、修改扫描设置或删除。冻结当前配置与要写入的内容；申请不会改变业务系统。修改时未传的字段保持原值；OpenAPI 文档上传暂不开放。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("operation", Map.of("type", "string", "enum", List.of("CREATE", "UPDATE", "SCAN_SETTINGS", "DELETE"), "description", "操作"),
                    "projectId", integer("业务系统编号；新建时不传"),
                    "fields", Map.of("type", "object", "additionalProperties", false, "description", "新建或修改的基本信息",
                            "properties", Map.of("name", text("名称"), "projectCode", text("项目编码"), "projectKind", text("类型"),
                                    "environment", text("环境"), "owner", text("负责人"), "visibility", text("可见范围"),
                                    "baseUrl", text("服务地址"), "contextPath", text("上下文路径"))),
                    "scanSettings", Map.of("type", "object", "description", "完整的扫描设置，先用 reachai_business_system_get 读取当前值再修改"),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "invocationId"), false),
            new Tool("reachai_business_system_request_credential", "申请本人审核一次业务系统注册凭据（AppKey/AppSecret）替换。审核单只显示 AppKey 和密钥指纹，不保存密钥；执行时须由同一连接再次提供同一个 AppSecret。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("业务系统编号"), "appKey", text("AppKey"),
                    "appSecret", text("AppSecret，只用于计算指纹，不会保存"), "invocationId", text("本次申请的小写 UUID")),
                    List.of("projectId", "appKey", "appSecret", "invocationId"), false),
            new Tool("reachai_business_system_execute_approved_change", "执行本人已批准的一次业务系统修改；业务系统已被他人改动时拒绝。凭据替换须再次提供同一个 appSecret。结果未知时查询原审批并重新读取业务系统，不新建申请重试。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("approvalId", text("已批准的审批标识"), "appSecret", text("仅凭据替换需要")),
                    List.of("approvalId"), false),
            new Tool("reachai_api_market_entries", "分页浏览 API 市场的已发布外部 API 目录，可按关键词、分类、认证方式、验证状态等筛选。",
                    PlatformPermissions.PLATFORM_READ, Map.of("current", integer("页码，从 1 开始"), "size", integer("每页数量，1–100"), "keyword", text("搜索词"),
                    "category", text("分类"), "authType", text("认证方式"), "verificationStatus", text("验证状态"), "specStatus", text("规格状态"),
                    "source", text("来源"), "specAvailable", Map.of("type", "boolean", "description", "只看有接口规格的")), List.of()),
            new Tool("reachai_api_market_entry", "读取 API 市场中一个外部 API 的详情、版本与操作。",
                    PlatformPermissions.PLATFORM_READ, Map.of("entryKey", text("目录标识")), List.of("entryKey")),
            new Tool("reachai_api_market_overview", "查看 API 市场的统计、分类或来源。",
                    PlatformPermissions.PLATFORM_READ, Map.of("kind", Map.of("type", "string", "enum", List.of("STATS", "CATEGORIES", "SOURCES"), "description", "要看什么")),
                    List.of("kind")),
            new Tool("reachai_api_market_integrations", "查看一个项目从 API 市场选择接入的外部 API 及其状态。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("项目编号"), "status", text("状态")), List.of("projectId")),
            new Tool("reachai_api_market_integration_get", "读取一个 API 市场接入的详情。",
                    PlatformPermissions.PLATFORM_READ, Map.of("integrationId", integer("接入编号")), List.of("integrationId")),
            new Tool("reachai_api_market_select", "为项目选择接入 API 市场中的一个外部 API（固定版本和操作），记为配置中；要真正可用还需在 Workflow 运行时配置并验证凭据。结果未知时先查看项目的接入，不要直接重试。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("entryKey", text("目录标识"), "projectId", integer("项目编号"), "projectCode", text("项目编码"),
                    "versionId", integer("版本编号"), "operationIds", Map.of("type", "array", "items", Map.of("type", "string"), "maxItems", 100, "description", "要接入的操作"),
                    "environment", Map.of("type", "string", "enum", List.of("DEVELOPMENT", "TEST", "STAGING", "PRODUCTION"), "description", "环境"),
                    "note", text("说明")), List.of("entryKey", "projectId", "projectCode"), false),
            new Tool("reachai_api_market_integration_disable", "把一个 API 市场接入标记为故障（BROKEN）或停用（DISABLED）；重新启用要重新选择。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("integrationId", integer("接入编号"),
                    "status", Map.of("type", "string", "enum", List.of("BROKEN", "DISABLED"), "description", "新状态"), "note", text("说明")),
                    List.of("integrationId", "status"), false),
            new Tool("reachai_business_capability_groups", "列出项目的业务能力分组。", PlatformPermissions.PLATFORM_READ,
                    Map.of("projectId", integer("项目编号")), List.of("projectId")),
            new Tool("reachai_business_capability_classification", "读取业务方法或 HTTP API 的分组分类；传 subjectIds 时返回这些能力当前所属分组和修订号（修改分类时要带上修订号）。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("项目编号"),
                    "subjectType", Map.of("type", "string", "enum", List.of("BUSINESS_METHOD", "HTTP_API"), "description", "能力类型"),
                    "subjectIds", Map.of("type", "array", "items", Map.of("type", "integer"), "maxItems", 200, "description", "能力编号")),
                    List.of("projectId", "subjectType")),
            new Tool("reachai_business_capability_subject", "读取一个能力（项目、分组、业务方法、HTTP API 或源码观察）的补充信息或语义文档；语义文档带 updateTime，修改时作为 expectedUpdatedAt。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("项目编号"),
                    "subjectType", Map.of("type", "string", "enum", List.of("PROJECT", "GROUP", "BUSINESS_METHOD", "HTTP_API", "SOURCE_OBSERVATION"), "description", "能力类型"),
                    "subjectId", integer("能力编号"),
                    "view", Map.of("type", "string", "enum", List.of("ENRICHMENT", "SEMANTIC"), "description", "补充信息或语义文档")),
                    List.of("projectId", "subjectType", "subjectId", "view")),
            new Tool("reachai_business_capability_semantic_docs", "列出项目已有的语义文档。", PlatformPermissions.PLATFORM_READ,
                    Map.of("projectId", integer("项目编号")), List.of("projectId")),
            new Tool("reachai_business_capability_semantic_status", "查看项目批量生成语义文档的任务进度。", PlatformPermissions.PLATFORM_READ,
                    Map.of("projectId", integer("项目编号"), "taskId", text("任务标识，不填为最近一次")), List.of("projectId")),
            new Tool("reachai_business_capability_group_save", "新建或重命名一个业务能力分组。新建结果未知时先列出分组，不要直接重试。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("项目编号"), "groupId", integer("要重命名的分组编号，新建时不填"),
                    "displayName", text("分组名称")), List.of("projectId", "displayName"), false),
            new Tool("reachai_business_capability_classification_replace", "把一批业务方法或 HTTP API 的分组整体替换为给定分组（可同时新建分组）；每个能力要带读取到的修订号，期间被别人改过则整批拒绝。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("项目编号"),
                    "subjectType", Map.of("type", "string", "enum", List.of("BUSINESS_METHOD", "HTTP_API"), "description", "能力类型"),
                    "subjects", Map.of("type", "array", "maxItems", 200, "description", "要改的能力及读取到的修订号",
                            "items", Map.of("type", "object", "additionalProperties", false, "required", List.of("subjectId", "expectedRevision"),
                                    "properties", Map.of("subjectId", integer("能力编号"), "expectedRevision", integer("读取到的修订号")))),
                    "groupIds", Map.of("type", "array", "items", Map.of("type", "integer"), "maxItems", 50, "description", "已有分组编号"),
                    "newNames", Map.of("type", "array", "items", Map.of("type", "string"), "maxItems", 20, "description", "要新建的分组名称")),
                    List.of("projectId", "subjectType", "subjects"), false),
            new Tool("reachai_business_capability_semantic_generate", "用指定模型生成语义文档：传 subjectType 和 subjectId 只生成这一个，否则为整个项目启动批量任务。只填补还没有内容的文档，不覆盖已有文档；要改已有文档用 reachai_business_capability_semantic_edit。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("项目编号"), "modelInstanceId", text("模型实例标识"),
                    "subjectType", Map.of("type", "string", "enum", List.of("PROJECT", "GROUP", "BUSINESS_METHOD", "HTTP_API", "SOURCE_OBSERVATION"), "description", "能力类型"),
                    "subjectId", integer("能力编号")), List.of("projectId", "modelInstanceId"), false),
            new Tool("reachai_business_capability_semantic_edit", "改写一个能力的语义文档；必须带读取时的 updateTime，期间被别人改过则拒绝。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("项目编号"),
                    "subjectType", Map.of("type", "string", "enum", List.of("PROJECT", "GROUP", "BUSINESS_METHOD", "HTTP_API", "SOURCE_OBSERVATION"), "description", "能力类型"),
                    "subjectId", integer("能力编号"), "contentMd", text("新的 Markdown 内容"), "expectedUpdatedAt", text("读取到的 updateTime")),
                    List.of("projectId", "subjectType", "subjectId", "contentMd", "expectedUpdatedAt"), false),
            new Tool("reachai_api_graph_read", "读取项目的 API 关系图：完整快照、待确认或其他状态的关系候选，或某个能力的参数来源提示。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("项目编号"),
                    "view", Map.of("type", "string", "enum", List.of("SNAPSHOT", "CANDIDATES", "PARAM_HINTS"), "description", "要看什么"),
                    "status", text("CANDIDATES 时的关系状态，默认 CANDIDATE"), "minConfidence", Map.of("type", "number", "description", "CANDIDATES 时的最低置信度"),
                    "subjectType", Map.of("type", "string", "enum", List.of("BUSINESS_METHOD", "HTTP_API", "SOURCE_OBSERVATION"), "description", "PARAM_HINTS 时的能力类型"),
                    "subjectId", integer("PARAM_HINTS 时的能力编号")), List.of("projectId", "view")),
            new Tool("reachai_api_graph_infer", "推断或同步关系图：MODEL_REF 按模型引用推断候选，REQUEST_RESPONSE 按请求响应字段推断候选，REBUILD 按最新能力同步节点（保留已有关系，失效的标为失效证据）。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("项目编号"),
                    "mode", Map.of("type", "string", "enum", List.of("MODEL_REF", "REQUEST_RESPONSE", "REBUILD"), "description", "方式")),
                    List.of("projectId", "mode"), false),
            new Tool("reachai_api_graph_candidate_review", "确认或拒绝一条关系候选，确认人记为当前账号。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("项目编号"), "edgeId", integer("关系编号"),
                    "decision", Map.of("type", "string", "enum", List.of("CONFIRM", "REJECT"), "description", "决定"),
                    "reason", text("拒绝原因")), List.of("projectId", "edgeId", "decision"), false),
            new Tool("reachai_api_graph_edge_save", "手工新增或更新两个节点之间的一条关系。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("项目编号"), "sourceNodeId", integer("起点节点编号"),
                    "targetNodeId", integer("终点节点编号"), "kind", text("关系类型"), "note", text("说明")),
                    List.of("projectId", "sourceNodeId", "targetNodeId", "kind"), false),
            new Tool("reachai_api_graph_layout_save", "保存关系图节点位置。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("项目编号"),
                    "positions", Map.of("type", "array", "maxItems", 500, "description", "节点位置",
                            "items", Map.of("type", "object", "additionalProperties", false, "required", List.of("nodeId", "x", "y"),
                                    "properties", Map.of("nodeId", integer("节点编号"), "x", Map.of("type", "number"), "y", Map.of("type", "number"))))),
                    List.of("projectId", "positions"), false),
            new Tool("reachai_api_graph_request_change", "申请本人审核一次关系图修改：REGENERATE 清空并重新生成整个关系图（会丢掉人工确认的关系和布局），DELETE_EDGE 永久删除一条关系。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectId", integer("项目编号"),
                    "operation", Map.of("type", "string", "enum", List.of("REGENERATE", "DELETE_EDGE"), "description", "操作"),
                    "edgeId", integer("DELETE_EDGE 时的关系编号"), "invocationId", text("本次申请的小写 UUID")),
                    List.of("projectId", "operation", "invocationId"), false),
            new Tool("reachai_api_graph_execute_approved_change", "执行本人已批准的一次关系图修改；关系图已变化时拒绝。结果未知时查询原审批并重新读取，不新建申请重试。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_http_api_accept", "把一个观察到的 HTTP API 接纳进能力目录；必须带 reachai_http_api_get 读到的来源修订，期间来源变化则拒绝。接纳后调用仍需各自确认和工具权限。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("apiId", integer("HTTP API 编号"), "expectedSourceSetRevision", text("读取到的来源修订（64 位十六进制）")),
                    List.of("apiId", "expectedSourceSetRevision"), false),
            new Tool("reachai_projects_list", "分页查询当前账号有权访问的项目，供选择后续操作目标。sdkRegistrationStatus 为 PENDING 表示待接入，REGISTERED 表示已注册。",
                    null, Map.of("offset", integer("从 0 开始的偏移量"), "limit", integer("每页数量，1–100")), List.of()),
            new Tool("reachai_business_methods_list", "按项目分页查询已接入的业务方法及其状态。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("项目编号"),
                    "page", integer("页码，从 1 开始"), "size", integer("每页数量，1–100"),
                    "keyword", text("搜索词"), "enabled", Map.of("type", "boolean")), List.of("projectId")),
            new Tool("reachai_tools_list", "分页查询工具目录（业务方法、HTTP API 等可被 Agent 调用的能力）及启用状态；按项目授权。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("项目编号，不填为全部可见项目"),
                    "page", integer("页码，从 1 开始"), "size", integer("每页数量，1–100"), "keyword", text("搜索词"),
                    "source", text("来源"), "enabled", Map.of("type", "boolean")), List.of()),
            new Tool("reachai_business_method_get", "读取一个业务方法的来源、调用契约及状态。",
                    PlatformPermissions.PLATFORM_READ, Map.of("qualifiedName", text("业务方法完整标识")), List.of("qualifiedName")),
            new Tool("reachai_business_method_invocation_context", "读取业务方法的试调用参数、当前契约、连接修订和副作用。试调用使用项目测试身份，不冒充业务用户。",
                    PlatformPermissions.CAPABILITY_INVOKE, Map.of("qualifiedName", text("业务方法完整标识")), List.of("qualifiedName")),
            new Tool("reachai_business_method_invoke_read_only", "以项目测试身份试调用声明为 READ、READ_ONLY 或 NONE 的业务方法。先读取调用上下文并固定契约与连接修订；结果未知时只用同一 invocationId 查询，不要重新提交。",
                    PlatformPermissions.CAPABILITY_INVOKE, Map.of(
                    "qualifiedName", text("业务方法完整标识"), "invocationId", text("本次调用的 UUID"),
                    "expectedContractHash", text("上下文中的 currentContractHash"),
                    "expectedExecutionRevision", text("上下文中的 executionRevision"),
                    "input", Map.of("type", "object", "description", "按上下文参数契约提供的输入")),
                    List.of("qualifiedName", "invocationId", "expectedContractHash", "expectedExecutionRevision", "input"), false),
            new Tool("reachai_business_method_invocation_get", "按 invocationId 查询已有试调用结果；查询不会重新执行。",
                    PlatformPermissions.CAPABILITY_INVOKE, Map.of("invocationId", text("原调用 UUID")), List.of("invocationId")),
            new Tool("reachai_business_method_request_write", "为业务方法写入创建个人审批。先读取调用上下文；参数、身份和来源修订会被冻结，由连接所属用户在平台审核。",
                    PlatformPermissions.CAPABILITY_INVOKE, businessInvocationProperties(),
                    List.of("qualifiedName", "invocationId", "expectedContractHash", "expectedExecutionRevision", "input"), false),
            new Tool("reachai_business_method_execute_approved", "执行已由连接所属用户批准的一次业务方法写入。每张审批只能消费一次；结果未知时查询原 invocationId。",
                    PlatformPermissions.CAPABILITY_INVOKE, Map.of("approvalId", text("审批标识")), List.of("approvalId"), false),
            new Tool("reachai_http_apis_list", "按项目分页查询已接入的 HTTP API 及其来源状态。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectId", integer("项目编号"),
                    "page", integer("页码，从 1 开始"), "size", integer("每页数量，1–100"),
                    "keyword", text("搜索词"), "method", text("HTTP 方法"), "sourceStatus", text("来源状态")),
                    List.of("projectId")),
            new Tool("reachai_http_api_get", "读取一个 HTTP API 的来源和调用契约。",
                    PlatformPermissions.PLATFORM_READ, Map.of("apiId", integer("API 编号")), List.of("apiId")),
            new Tool("reachai_http_api_references", "查看一个 HTTP API 被哪些 Agent、Workflow、Skill 引用，改动或停用前先看影响面。",
                    PlatformPermissions.PLATFORM_READ, Map.of("apiId", integer("API 编号")), List.of("apiId")),
            new Tool("reachai_capability_references", "查看项目中一个能力（业务方法或工具）被哪些 Agent、Workflow、Skill 引用。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码"), "name", text("能力名称或完整标识")), List.of("projectCode", "name")),
            new Tool("reachai_capability_changes", "分页查看项目的能力变更（扫描发现的新增、修改、删除）及其影响面，默认只看待评审的。",
                    PlatformPermissions.PLATFORM_READ, Map.of("projectCode", text("项目编码"), "state", text("状态，默认 PENDING"), "keyword", text("搜索词"),
                    "page", integer("页码，从 1 开始"), "size", integer("每页数量，1–100")), List.of("projectCode")),
            new Tool("reachai_capability_change_request_review", "申请本人审核一次能力变更评审：采纳扫描发现的变更（APPLY）、忽略（IGNORE），或回滚已采纳的变更（ROLLBACK）。这会改变 Agent 和 Workflow 调用的契约，所以要本人批准；冻结变更内容与影响面。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("projectCode", text("项目编码"), "diffItemId", integer("变更编号"),
                    "action", Map.of("type", "string", "enum", List.of("APPLY", "IGNORE", "ROLLBACK"), "description", "操作"),
                    "note", text("评审说明，最多 500 字"), "invocationId", text("本次申请的小写 UUID")),
                    List.of("projectCode", "diffItemId", "action", "invocationId"), false),
            new Tool("reachai_capability_change_execute_approved_review", "执行本人已批准的一次能力变更评审；变更状态或影响面已变化时拒绝。结果未知时查询原审批并重新读取变更列表，不新建申请重试。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_http_api_connection_get", "读取 API 的有效连接及其修订，响应不包含凭据明文。",
                    PlatformPermissions.PLATFORM_READ, Map.of("apiId", integer("API 编号")), List.of("apiId")),
            new Tool("reachai_http_api_invoke_read_only", "以 API 已配置的连接身份试调用只读 HTTP API。先读取 API 和有效连接，固定已接纳契约、来源、连接和凭据修订；结果未知时只查询原 invocationId。",
                    PlatformPermissions.CAPABILITY_INVOKE, httpInvocationProperties(),
                    List.of("apiId", "invocationId", "expectedContractHash", "expectedSourceSetRevision", "connectionRevision"), false),
            new Tool("reachai_http_api_request_write", "为 HTTP API 写入申请个人审核。先读取 API 契约与连接并固定其修订；完整路径、查询参数和请求体将由连接所属用户审核。",
                    PlatformPermissions.CAPABILITY_INVOKE, httpInvocationProperties(),
                    List.of("apiId", "invocationId", "expectedContractHash", "expectedSourceSetRevision", "connectionRevision"), false),
            new Tool("reachai_http_api_execute_approved", "执行已由连接所属用户批准的一次 HTTP API 写入；结果未知时查询原 invocationId。",
                    PlatformPermissions.CAPABILITY_INVOKE, Map.of("approvalId", text("审批标识")), List.of("approvalId"), false),
            new Tool("reachai_http_api_connection_request_change", "申请本人审核一次 API 连接修改：保存这个 API 自己的连接、保存项目默认连接，或移除这个 API 的覆盖改回项目默认。连接决定调用发往哪个地址、带哪个已保存凭据，所以要本人批准；执行时按审核时的修订提交。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("operation", Map.of("type", "string", "enum", List.of("SAVE_OVERRIDE", "SAVE_PROJECT_DEFAULT", "REMOVE_OVERRIDE"), "description", "操作"),
                    "apiId", integer("API 编号"), "fields", Map.of("type", "object", "additionalProperties", false, "description", "要改的字段，未传的沿用当前值；移除覆盖时不传",
                            "properties", Map.of("origin", text("服务地址，如 https://erp.example.com"), "authMode", text("认证方式"), "credentialRef", text("已保存凭据的引用"))),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "apiId", "invocationId"), false),
            new Tool("reachai_http_api_connection_execute_approved_change", "执行本人已批准的一次 API 连接修改；连接已被改动时拒绝。结果未知时查询原审批并重新读取连接，不新建申请重试。",
                    PlatformPermissions.PLATFORM_WRITE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_http_api_invocation_get", "按项目编码和 invocationId 查询已有 API 试调用结果，不重新执行。",
                    PlatformPermissions.CAPABILITY_INVOKE, Map.of("invocationId", text("原调用 UUID"),
                    "projectCode", text("API 所属项目编码")), List.of("invocationId", "projectCode"))
    );

    private static final Set<String> TOOL_NAMES = TOOLS.stream()
            .map(Tool::name)
            .collect(Collectors.toUnmodifiableSet());

    private McpPlatformCapabilityTools() {
    }

    static boolean supports(String name) {
        return TOOL_NAMES.contains(name);
    }

    static ResponseEntity<?> dispatch(McpPlatformProtocolService ctx,
                                      ConnectionIdentity identity,
                                      String name,
                                      Map<String, Object> arguments) {
        PlatformAuthenticatedSession actor = identity.session();
        return switch (name) {
            case "reachai_api_market_entries" -> {
                    Map<String, String> query = new LinkedHashMap<>();
                    query.put("current", String.valueOf(boundedInt(arguments, "current", 1, 1_000_000)));
                    query.put("size", String.valueOf(boundedInt(arguments, "size", 20, 100)));
                    for (String field : List.of("keyword", "category", "authType", "verificationStatus", "specStatus", "source")) {
                        String value = optionalText(arguments, field);
                        if (value != null) query.put(field, value);
                    }
                    Boolean specAvailable = optionalBoolean(arguments, "specAvailable");
                    if (specAvailable != null) query.put("specAvailable", String.valueOf(specAvailable));
                    yield ctx.apiMarket.read(identity, McpPlatformApiMarketPort.Read.ENTRIES, null, query);
                }
            case "reachai_api_market_entry" -> ctx.apiMarket.read(identity, McpPlatformApiMarketPort.Read.ENTRY, requiredText(arguments, "entryKey"), Map.of());
            case "reachai_api_market_overview" -> ctx.apiMarket.read(identity,
                        McpPlatformApiMarketPort.Read.valueOf(enumText(arguments, "kind", Set.of("STATS", "CATEGORIES", "SOURCES"))), null, Map.of());
            case "reachai_api_market_integrations" -> {
                    Map<String, String> query = new LinkedHashMap<>();
                    query.put("projectId", String.valueOf(requiredLong(arguments, "projectId")));
                    String status = optionalText(arguments, "status");
                    if (status != null) query.put("status", status);
                    yield ctx.apiMarket.read(identity, McpPlatformApiMarketPort.Read.INTEGRATIONS, null, query);
                }
            case "reachai_api_market_integration_get" -> ctx.apiMarket.read(identity, McpPlatformApiMarketPort.Read.INTEGRATION,
                        String.valueOf(requiredLong(arguments, "integrationId")), Map.of());
            case "reachai_api_market_select" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("projectId", requiredLong(arguments, "projectId"));
                    body.put("projectCode", requiredText(arguments, "projectCode"));
                    Long versionId = optionalLong(arguments, "versionId");
                    if (versionId != null) body.put("versionId", versionId);
                    if (arguments.containsKey("operationIds")) body.put("operationIds", stringList(arguments, "operationIds", 100));
                    if (arguments.containsKey("environment")) body.put("environment", enumText(arguments, "environment", Set.of("DEVELOPMENT", "TEST", "STAGING", "PRODUCTION")));
                    String note = optionalText(arguments, "note");
                    if (note != null) body.put("note", note);
                    yield ctx.apiMarket.select(identity, requiredText(arguments, "entryKey"), body);
                }
            case "reachai_api_market_integration_disable" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("status", enumText(arguments, "status", Set.of("BROKEN", "DISABLED")));
                    String note = optionalText(arguments, "note");
                    if (note != null) body.put("note", note);
                    yield ctx.apiMarket.updateStatus(identity, requiredLong(arguments, "integrationId"), body);
                }
            case "reachai_business_capability_groups" -> ctx.catalogResources.read(identity, Area.BUSINESS_CAPABILITIES,
                        requiredLong(arguments, "projectId"), "/groups", Map.of());
            case "reachai_business_capability_classification" -> {
                    String type = enumText(arguments, "subjectType", Set.of("BUSINESS_METHOD", "HTTP_API"));
                    List<Long> ids = longList(arguments, "subjectIds", 200);
                    yield ids.isEmpty()
                            ? ctx.catalogResources.read(identity, Area.BUSINESS_CAPABILITIES, requiredLong(arguments, "projectId"), "/classification/" + type, Map.of())
                            : ctx.catalogResources.read(identity, Area.BUSINESS_CAPABILITIES, requiredLong(arguments, "projectId"), "/classification/" + type + "/assignments",
                                    Map.of("subjectIds", ids.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","))));
                }
            case "reachai_business_capability_subject" -> ctx.catalogResources.read(identity, Area.BUSINESS_CAPABILITIES, requiredLong(arguments, "projectId"),
                        catalogSubject(arguments) + ("SEMANTIC".equals(enumText(arguments, "view", Set.of("ENRICHMENT", "SEMANTIC"))) ? "/semantic" : "/enrichment"), Map.of());
            case "reachai_business_capability_semantic_docs" -> ctx.catalogResources.read(identity, Area.BUSINESS_CAPABILITIES,
                        requiredLong(arguments, "projectId"), "/semantic-docs", Map.of());
            case "reachai_business_capability_semantic_status" -> {
                    String taskId = optionalText(arguments, "taskId");
                    yield ctx.catalogResources.read(identity, Area.BUSINESS_CAPABILITIES, requiredLong(arguments, "projectId"), "/semantic/status",
                            taskId == null ? Map.of() : Map.of("taskId", taskId));
                }
            case "reachai_business_capability_group_save" -> {
                    Long groupId = optionalLong(arguments, "groupId");
                    if (groupId != null && groupId <= 0) throw new IllegalArgumentException("groupId is invalid");
                    yield ctx.catalogResources.write(identity, Area.BUSINESS_CAPABILITIES, groupId == null ? "POST" : "PUT", requiredLong(arguments, "projectId"),
                            groupId == null ? "/groups" : "/groups/" + groupId, Map.of(), Map.of("displayName", requiredText(arguments, "displayName")));
                }
            case "reachai_business_capability_classification_replace" -> {
                    String type = enumText(arguments, "subjectType", Set.of("BUSINESS_METHOD", "HTTP_API"));
                    if (!(arguments.get("subjects") instanceof List<?> rows) || rows.isEmpty() || rows.size() > 200) {
                        throw new IllegalArgumentException("subjects is invalid");
                    }
                    List<Map<String, Object>> subjects = new ArrayList<>();
                    for (Object row : rows) {
                        if (!(row instanceof Map<?, ?> item) || !Set.of("subjectId", "expectedRevision").equals(item.keySet())
                                || !(item.get("subjectId") instanceof Number id) || !(item.get("expectedRevision") instanceof Number revision)) {
                            throw new IllegalArgumentException("subjects is invalid");
                        }
                        subjects.add(Map.of("subjectId", id.longValue(), "expectedRevision", revision.longValue()));
                    }
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("subjects", subjects);
                    body.put("groupIds", longList(arguments, "groupIds", 50));
                    body.put("newNames", arguments.containsKey("newNames") ? stringList(arguments, "newNames", 20) : List.of());
                    yield ctx.catalogResources.write(identity, Area.BUSINESS_CAPABILITIES, "PUT", requiredLong(arguments, "projectId"),
                            "/classification/" + type, Map.of(), body);
                }
            case "reachai_business_capability_semantic_generate" -> {
                    Map<String, String> query = Map.of("force", "false", "modelInstanceId", requiredText(arguments, "modelInstanceId"));
                    boolean single = arguments.containsKey("subjectType") || arguments.containsKey("subjectId");
                    yield ctx.catalogResources.write(identity, Area.BUSINESS_CAPABILITIES, "POST", requiredLong(arguments, "projectId"),
                            single ? catalogSubject(arguments) + "/semantic/generate" : "/semantic/generate", query, null);
                }
            case "reachai_business_capability_semantic_edit" -> ctx.catalogResources.write(identity, Area.BUSINESS_CAPABILITIES, "PUT",
                        requiredLong(arguments, "projectId"), catalogSubject(arguments) + "/semantic", Map.of(),
                        Map.of("contentMd", requiredText(arguments, "contentMd"), "expectedUpdatedAt", requiredText(arguments, "expectedUpdatedAt")));
            case "reachai_api_graph_read" -> {
                    long projectId = requiredLong(arguments, "projectId");
                    yield switch (enumText(arguments, "view", Set.of("SNAPSHOT", "CANDIDATES", "PARAM_HINTS"))) {
                        case "SNAPSHOT" -> ctx.catalogResources.read(identity, Area.API_GRAPH, projectId, "/snapshot", Map.of());
                        case "CANDIDATES" -> {
                            Map<String, String> query = new LinkedHashMap<>();
                            String status = optionalText(arguments, "status");
                            if (status != null) query.put("status", status);
                            if (arguments.get("minConfidence") instanceof Number confidence) query.put("minConfidence", String.valueOf(confidence.doubleValue()));
                            else if (arguments.get("minConfidence") != null) throw new IllegalArgumentException("minConfidence is invalid");
                            yield ctx.catalogResources.read(identity, Area.API_GRAPH, projectId, "/candidates", query);
                        }
                        default -> {
                            String type = enumText(arguments, "subjectType", Set.of("BUSINESS_METHOD", "HTTP_API", "SOURCE_OBSERVATION"));
                            yield ctx.catalogResources.read(identity, Area.API_GRAPH, projectId,
                                    "/subjects/" + type + "/" + positiveLong(arguments, "subjectId") + "/param-hints", Map.of());
                        }
                    };
                }
            case "reachai_api_graph_infer" -> ctx.catalogResources.write(identity, Area.API_GRAPH, "POST", requiredLong(arguments, "projectId"),
                        switch (enumText(arguments, "mode", Set.of("MODEL_REF", "REQUEST_RESPONSE", "REBUILD"))) {
                            case "MODEL_REF" -> "/infer";
                            case "REQUEST_RESPONSE" -> "/infer/request-response";
                            default -> "/rebuild";
                        }, Map.of(), null);
            case "reachai_api_graph_candidate_review" -> {
                    boolean confirm = "CONFIRM".equals(enumText(arguments, "decision", Set.of("CONFIRM", "REJECT")));
                    Map<String, Object> body = new LinkedHashMap<>();
                    if (confirm) body.put("confirmedBy", actor.user().getUsername());
                    else {
                        String reason = optionalText(arguments, "reason");
                        if (reason != null) body.put("rejectReason", reason);
                    }
                    yield ctx.catalogResources.write(identity, Area.API_GRAPH, "POST", requiredLong(arguments, "projectId"),
                            "/candidates/" + positiveLong(arguments, "edgeId") + (confirm ? "/confirm" : "/reject"), Map.of(), body);
                }
            case "reachai_api_graph_edge_save" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("sourceNodeId", positiveLong(arguments, "sourceNodeId"));
                    body.put("targetNodeId", positiveLong(arguments, "targetNodeId"));
                    body.put("kind", requiredText(arguments, "kind"));
                    String note = optionalText(arguments, "note");
                    if (note != null) body.put("note", note);
                    yield ctx.catalogResources.write(identity, Area.API_GRAPH, "POST", requiredLong(arguments, "projectId"), "/edges", Map.of(), body);
                }
            case "reachai_api_graph_layout_save" -> {
                    if (!(arguments.get("positions") instanceof List<?> rows) || rows.isEmpty() || rows.size() > 500) {
                        throw new IllegalArgumentException("positions is invalid");
                    }
                    List<Map<String, Object>> positions = new ArrayList<>();
                    for (Object row : rows) {
                        if (!(row instanceof Map<?, ?> item) || !Set.of("nodeId", "x", "y").equals(item.keySet()) || !(item.get("nodeId") instanceof Number node)
                                || node.longValue() <= 0 || !(item.get("x") instanceof Number x) || !(item.get("y") instanceof Number y)
                                || !Double.isFinite(x.doubleValue()) || !Double.isFinite(y.doubleValue())) {
                            throw new IllegalArgumentException("positions is invalid");
                        }
                        positions.add(Map.of("nodeId", node.longValue(), "x", x.doubleValue(), "y", y.doubleValue()));
                    }
                    yield ctx.catalogResources.write(identity, Area.API_GRAPH, "PUT", requiredLong(arguments, "projectId"), "/layout", Map.of(),
                            Map.of("positions", positions));
                }
            case "reachai_api_graph_request_change" -> ctx.catalogResources.request(identity,
                        McpPlatformCatalogResourceService.GraphChange.valueOf(enumText(arguments, "operation", Set.of("REGENERATE", "DELETE_EDGE"))),
                        requiredLong(arguments, "projectId"), optionalLong(arguments, "edgeId"), invocationId(arguments));
            case "reachai_api_graph_execute_approved_change" -> ctx.catalogResources.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_http_api_accept" -> ctx.httpApiAccept.accept(identity, positiveLong(arguments, "apiId"), requiredText(arguments, "expectedSourceSetRevision"));
            case "reachai_projects_list" -> ctx.projects.listProjects(actor,
                        nonNegativeInt(arguments, "offset", 0), boundedInt(arguments, "limit", 50, 100));
            case "reachai_business_methods_list" -> ctx.capabilities.listBusinessMethods(actor,
                        requiredLong(arguments, "projectId"), boundedInt(arguments, "page", 1, 1_000_000),
                        boundedInt(arguments, "size", 20, 100), optionalText(arguments, "keyword"),
                        optionalBoolean(arguments, "enabled"));
            case "reachai_tools_list" -> ctx.capabilities.listTools(actor, optionalLong(arguments, "projectId"),
                        boundedInt(arguments, "page", 1, 1_000_000), boundedInt(arguments, "size", 20, 100), optionalText(arguments, "keyword"),
                        optionalText(arguments, "source"), optionalBoolean(arguments, "enabled"));
            case "reachai_business_method_get" -> ctx.capabilities.getBusinessMethod(actor,
                        requiredText(arguments, "qualifiedName"));
            case "reachai_business_method_invocation_context" -> ctx.invocations.context(actor,
                        requiredText(arguments, "qualifiedName"));
            case "reachai_business_method_invoke_read_only" -> ctx.invocations.invokeReadOnly(actor,
                        requiredText(arguments, "qualifiedName"), invocationBody(arguments));
            case "reachai_business_method_invocation_get" -> ctx.invocations.get(actor,
                        requiredText(arguments, "invocationId"));
            case "reachai_business_method_request_write" -> requestBusinessWrite(ctx, identity, arguments);
            case "reachai_business_method_execute_approved" -> executeBusinessWrite(ctx, identity,
                        requiredText(arguments, "approvalId"));
            case "reachai_http_apis_list" -> ctx.capabilities.listHttpApis(actor,
                        requiredLong(arguments, "projectId"), boundedInt(arguments, "page", 1, 1_000_000),
                        boundedInt(arguments, "size", 20, 100), optionalText(arguments, "keyword"),
                        optionalText(arguments, "method"), optionalText(arguments, "sourceStatus"));
            case "reachai_http_api_get" -> ctx.capabilities.getHttpApi(actor, requiredLong(arguments, "apiId"));
            case "reachai_http_api_references" -> ctx.capabilities.httpApiReferences(actor, requiredLong(arguments, "apiId"));
            case "reachai_capability_references" -> ctx.capabilities.capabilityReferences(actor, requiredText(arguments, "projectCode"),
                        requiredText(arguments, "name"));
            case "reachai_capability_changes" -> ctx.capabilities.capabilityChanges(actor, requiredText(arguments, "projectCode"),
                        Objects.requireNonNullElse(optionalText(arguments, "state"), "PENDING"), Objects.requireNonNullElse(optionalText(arguments, "keyword"), ""),
                        boundedInt(arguments, "page", 1, 1_000_000), boundedInt(arguments, "size", 20, 100));
            case "reachai_capability_change_request_review" -> ctx.capabilityReviews.request(identity, requiredText(arguments, "projectCode"),
                        requiredLong(arguments, "diffItemId"), McpPlatformCapabilityReviewPort.Action.valueOf(enumText(arguments, "action", Set.of("APPLY", "IGNORE", "ROLLBACK"))),
                        optionalText(arguments, "note"), invocationId(arguments));
            case "reachai_capability_change_execute_approved_review" -> ctx.capabilityReviews.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_http_api_connection_get" -> ctx.invocations.httpConnection(actor, requiredLong(arguments, "apiId"));
            case "reachai_http_api_connection_request_change" -> ctx.httpConnections.request(identity,
                        McpPlatformHttpConnectionPort.Change.valueOf(enumText(arguments, "operation", Set.of("SAVE_OVERRIDE", "SAVE_PROJECT_DEFAULT", "REMOVE_OVERRIDE"))),
                        requiredLong(arguments, "apiId"), objectArgument(arguments, "fields"), invocationId(arguments));
            case "reachai_http_api_connection_execute_approved_change" -> ctx.httpConnections.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_http_api_invoke_read_only" -> ctx.invocations.invokeHttpReadOnly(actor,
                        requiredLong(arguments, "apiId"), httpInvocationBody(arguments));
            case "reachai_http_api_request_write" -> requestHttpWrite(ctx, identity, arguments);
            case "reachai_http_api_execute_approved" -> executeHttpWrite(ctx, identity, requiredText(arguments, "approvalId"));
            case "reachai_http_api_invocation_get" -> ctx.invocations.getHttpInvocation(actor,
                        requiredText(arguments, "invocationId"), requiredText(arguments, "projectCode"));
            case "reachai_business_system_get" -> ctx.businessSystems.read(actor, McpPlatformBusinessSystemReadPort.Operation.PROJECT,
                        requiredLong(arguments, "projectId"), null, Map.of());
            case "reachai_business_system_operation_blockers" -> ctx.businessSystems.read(actor, McpPlatformBusinessSystemReadPort.Operation.OPERATION_BLOCKERS,
                        requiredLong(arguments, "projectId"), null, Map.of("operation", enumText(arguments, "operation", Set.of("DELETE", "RESCAN"))));
            case "reachai_business_system_tools" -> ctx.businessSystems.read(actor, McpPlatformBusinessSystemReadPort.Operation.TOOLS,
                        requiredLong(arguments, "projectId"), null, Map.of("view", optionalText(arguments, "view") == null ? "summary"
                                : enumText(arguments, "view", Set.of("summary", "full"))));
            case "reachai_business_system_tool_get" -> ctx.businessSystems.read(actor, McpPlatformBusinessSystemReadPort.Operation.TOOL,
                        requiredLong(arguments, "projectId"), requiredLong(arguments, "scanToolId"), Map.of());
            case "reachai_business_system_sources" -> {
                    var query = new LinkedHashMap<String, String>();
                    query.put("current", String.valueOf(Math.max(1, nonNegativeInt(arguments, "current", 1))));
                    query.put("size", String.valueOf(Math.max(1, boundedInt(arguments, "size", 20, 100))));
                    if (optionalText(arguments, "keyword") != null) query.put("keyword", optionalText(arguments, "keyword"));
                    if (optionalLong(arguments, "moduleId") != null) query.put("moduleId", String.valueOf(optionalLong(arguments, "moduleId")));
                    if (optionalBoolean(arguments, "ungrouped") != null) query.put("ungrouped", String.valueOf(optionalBoolean(arguments, "ungrouped")));
                    yield ctx.businessSystems.read(actor, McpPlatformBusinessSystemReadPort.Operation.SOURCES, requiredLong(arguments, "projectId"), null, query);
                }
            case "reachai_business_system_sensitive_status" -> ctx.businessSystems.read(actor, McpPlatformBusinessSystemReadPort.Operation.SENSITIVE_DATA_STATUS,
                        requiredLong(arguments, "projectId"), null, optionalText(arguments, "taskId") == null ? Map.of()
                                : Map.of("taskId", optionalText(arguments, "taskId")));
            case "reachai_business_system_rescan", "reachai_business_system_reconcile_tools", "reachai_business_system_sdk_access_check",
                     "reachai_business_system_sdk_sync_scan" -> ctx.businessSystems.act(actor, switch (name) {
                            case "reachai_business_system_rescan" -> McpPlatformBusinessSystemReadPort.Action.RESCAN;
                            case "reachai_business_system_reconcile_tools" -> McpPlatformBusinessSystemReadPort.Action.RECONCILE_TOOLS;
                            case "reachai_business_system_sdk_sync_scan" -> McpPlatformBusinessSystemReadPort.Action.SDK_SYNC_SCAN;
                            default -> McpPlatformBusinessSystemReadPort.Action.SDK_ACCESS_CHECK;
                        }, requiredLong(arguments, "projectId"), null, Map.of());
            case "reachai_business_system_tool_rescan_from_source" -> ctx.businessSystems.act(actor,
                        McpPlatformBusinessSystemReadPort.Action.TOOL_RESCAN_FROM_SOURCE, requiredLong(arguments, "projectId"),
                        requiredLong(arguments, "scanToolId"), Map.of());
            case "reachai_http_apis_upload" -> {
                    Object apis = arguments.get("apis");
                    if (!(apis instanceof List<?> list) || list.isEmpty() || list.size() > 200) {
                        throw new IllegalArgumentException("apis 需要 1 到 200 个接口");
                    }
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (Object raw : list) {
                        if (!(raw instanceof Map<?, ?> item)) throw new IllegalArgumentException("apis 的每一项必须是对象");
                        Map<String, Object> copy = new LinkedHashMap<>();
                        for (String key : List.of("httpMethod", "path", "sideEffect", "parameters", "requestBody", "responseType",
                                "authentication", "businessGroups")) {
                            if (item.containsKey(key)) copy.put(key, item.get(key));
                        }
                        if (!item.keySet().stream().allMatch(copy::containsKey)) throw new IllegalArgumentException("apis 含有不支持的字段");
                        copy.put("origin", "mcp");
                        items.add(copy);
                    }
                    yield ctx.businessSystems.uploadHttpApis(actor, requiredLong(arguments, "projectId"), items);
                }
            case "reachai_business_system_sensitive_scan" -> ctx.businessSystems.act(actor,
                        McpPlatformBusinessSystemReadPort.Action.SENSITIVE_DATA_SCAN, requiredLong(arguments, "projectId"), null,
                        Map.of("modelInstanceId", requiredText(arguments, "modelInstanceId")));
            case "reachai_business_system_request_change" -> {
                    var change = McpPlatformBusinessSystemReadPort.Change.valueOf(enumText(arguments, "operation", Set.of("CREATE", "UPDATE", "SCAN_SETTINGS", "DELETE")));
                    Map<String, Object> input = switch (change) {
                        case CREATE, UPDATE -> objectArgument(arguments, "fields");
                        case SCAN_SETTINGS -> objectArgument(arguments, "scanSettings") == null ? null : Map.of("scanSettings", objectArgument(arguments, "scanSettings"));
                        default -> objectArgument(arguments, "fields");
                    };
                    yield ctx.businessSystemChanges.request(identity, change, optionalLong(arguments, "projectId"), input, invocationId(arguments));
                }
            case "reachai_business_system_request_credential" -> ctx.businessSystemChanges.requestCredential(identity,
                        requiredLong(arguments, "projectId"), requiredText(arguments, "appKey"), requiredText(arguments, "appSecret"), invocationId(arguments));
            case "reachai_business_system_execute_approved_change" -> ctx.businessSystemChanges.execute(identity,
                        requiredText(arguments, "approvalId"), optionalText(arguments, "appSecret"));
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        };
    }

    private static String catalogSubject(Map<String, Object> arguments) {
        return "/subjects/" + enumText(arguments, "subjectType", Set.of("PROJECT", "GROUP", "BUSINESS_METHOD", "HTTP_API", "SOURCE_OBSERVATION"))
                + "/" + positiveLong(arguments, "subjectId");
    }

    private static Map<String, Object> invocationBody(Map<String, Object> args) {
        if (!(args.get("input") instanceof Map<?, ?> raw)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "input must be an object");
        }
        Map<String, Object> input = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "input keys must be strings");
            }
            input.put(key, entry.getValue());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("invocationId", requiredText(args, "invocationId"));
        body.put("expectedContractHash", requiredText(args, "expectedContractHash"));
        body.put("expectedExecutionRevision", requiredText(args, "expectedExecutionRevision"));
        body.put("input", input);
        body.put("confirmedSideEffect", false);
        ConsoleCapabilityInvocationContracts.PublicInvocationRequest.fromWire(body);
        return body;
    }

    private static Map<String, Object> httpInvocationBody(Map<String, Object> args) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("invocationId", requiredText(args, "invocationId"));
        body.put("expectedContractHash", requiredText(args, "expectedContractHash"));
        body.put("expectedSourceSetRevision", requiredText(args, "expectedSourceSetRevision"));
        body.put("connectionRevision", requiredLong(args, "connectionRevision"));
        String credentialRevision = optionalText(args, "expectedCredentialRevision");
        if (credentialRevision != null) body.put("expectedCredentialRevision", credentialRevision);
        for (String field : List.of("pathParams", "queryParams")) {
            Object value = args.get(field);
            if (value != null && !(value instanceof Map<?, ?>)) {
                throw new McpDomainException("MCP_PARAMS_INVALID", field + " must be an object");
            }
            if (value != null) body.put(field, value);
        }
        if (args.containsKey("body")) body.put("body", args.get("body"));
        body.put("confirmedSideEffect", false);
        HttpApiConsoleContracts.PublicInvocationRequest.fromWire(body);
        return body;
    }

    private static ResponseEntity<?> requestBusinessWrite(McpPlatformProtocolService ctx, ConnectionIdentity identity, Map<String, Object> args) {
        String name = requiredText(args, "qualifiedName");
        Map<String, Object> body = invocationBody(args);
        body.remove("confirmedSideEffect");
        ResponseEntity<?> response = ctx.invocations.context(identity.session(), name);
        if (response == null || !response.getStatusCode().is2xxSuccessful()) return response;
        var context = invocationContext(ctx.objectMapper, response.getBody(), name, body);
        String sideEffect = normalizedSideEffect(context.sideEffect());
        if (Set.of("NONE", "READ", "READ_ONLY").contains(sideEffect)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "use the read-only invocation tool");
        }
        body.put("declaredSideEffect", sideEffect);
        body.put("projectId", context.projectId());
        body.put("projectCode", context.projectCode());
        if (context.targetDescription() != null) body.put("targetDescription", context.targetDescription());
        return ResponseEntity.ok(ctx.approvals.prepare(identity, PlatformAiApprovalService.BUSINESS_METHOD_WRITE,
                context.qualifiedName(), body));
    }

    private static ResponseEntity<?> executeBusinessWrite(McpPlatformProtocolService ctx, ConnectionIdentity identity, String approvalId) {
        var claim = ctx.approvals.claim(identity, approvalId, PlatformAiApprovalService.BUSINESS_METHOD_WRITE);
        Map<String, Object> frozen = claim.arguments();
        ResponseEntity<?> preDispatchFailure = null;
        try {
            ResponseEntity<?> contextResponse = ctx.invocations.context(identity.session(), claim.subject());
            if (contextResponse == null || !contextResponse.getStatusCode().is2xxSuccessful()) {
                preDispatchFailure = contextResponse == null ? ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build() : contextResponse;
            } else {
                var context = invocationContext(ctx.objectMapper, contextResponse.getBody(), claim.subject(), frozen);
                if (!Objects.equals(context.projectId(), asLong(frozen.get("projectId")))
                        || !Objects.equals(context.projectCode(), frozen.get("projectCode"))
                        || !Objects.equals(context.targetDescription(), frozen.get("targetDescription"))
                        || !normalizedSideEffect(context.sideEffect()).equals(frozen.get("declaredSideEffect"))) {
                    preDispatchFailure = ResponseEntity.status(HttpStatus.CONFLICT)
                            .body(Map.of("code", "BUSINESS_METHOD_EXECUTION_BINDING_CHANGED"));
                }
            }
        } catch (RuntimeException failure) {
            preDispatchFailure = failure instanceof ResponseStatusException status
                    ? ResponseEntity.status(status.getStatusCode()).build()
                    : ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        if (preDispatchFailure != null) {
            ctx.approvals.finish(identity, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return preDispatchFailure;
        }
        Map<String, Object> invocation = new LinkedHashMap<>();
        for (String key : List.of("invocationId", "expectedContractHash", "expectedExecutionRevision", "input")) {
            invocation.put(key, frozen.get(key));
        }
        ResponseEntity<?> response;
        try {
            response = ctx.invocations.invokeApproved(identity.session(), claim.subject(), invocation);
        } catch (RuntimeException uncertain) {
            ctx.approvals.finish(identity, approvalId, "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");
            return ResponseEntity.accepted().body(Map.of("status", "UNKNOWN", "queryable", true,
                    "invocationId", String.valueOf(frozen.get("invocationId")), "approvalId", approvalId));
        }
        String outcome = approvalOutcome(ctx.objectMapper, response);
        ctx.approvals.finish(identity, approvalId, outcome, outcome.equals("UNKNOWN") ? "PLATFORM_APPROVAL_EXECUTION_UNKNOWN" : null);
        return response;
    }

    private static ConsoleCapabilityInvocationContracts.InvocationContext invocationContext(
            ObjectMapper objectMapper, Object body, String requestedName, Map<String, Object> expected) {
        final ConsoleCapabilityInvocationContracts.InvocationContext context;
        try {
            context = objectMapper.convertValue(body, ConsoleCapabilityInvocationContracts.InvocationContext.class);
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "business method context is invalid");
        }
        if (context == null || context.contractVersion() != ConsoleCapabilityInvocationContracts.CONTRACT_VERSION
                || !"BUSINESS_METHOD".equals(context.assetType())
                || (!requestedName.equals(context.name()) && !requestedName.equals(context.qualifiedName()))
                || context.qualifiedName() == null || context.qualifiedName().isBlank()
                || context.projectId() == null || context.projectId() <= 0 || context.projectCode() == null || context.projectCode().isBlank()
                || !context.executable() || !context.enabled() || !context.credentialAvailable() || context.businessIdentityRequired()
                || !"READY".equals(context.sourceAvailability())
                || !Objects.equals(context.currentContractHash(), context.acceptedContractHash())
                || !Objects.equals(context.currentContractHash(), context.sourceContractHash())
                || !Objects.equals(context.currentContractHash(), expected.get("expectedContractHash"))
                || !Objects.equals(context.executionRevision(), expected.get("expectedExecutionRevision"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "business method context changed or is not executable");
        }
        return context;
    }

    private static ResponseEntity<?> requestHttpWrite(McpPlatformProtocolService ctx, ConnectionIdentity identity, Map<String, Object> args) {
        long apiId = requiredLong(args, "apiId");
        Map<String, Object> body = httpInvocationBody(args);
        body.remove("confirmedSideEffect");
        ResponseEntity<?> response = ctx.invocations.httpWriteContext(identity.session(), apiId);
        if (response == null || !response.getStatusCode().is2xxSuccessful()) return response;
        Map<String, Object> context = httpWriteContext(ctx.objectMapper, response.getBody(), apiId, body);
        body.put("apiId", apiId);
        for (String field : List.of("qualifiedName", "projectId", "projectCode", "environment", "sideEffect",
                "httpMethod", "routeTemplate", "targetDescription", "authMode", "credentialRequired")) {
            if (context.containsKey(field)) body.put(field, context.get(field));
        }
        return ResponseEntity.ok(ctx.approvals.prepare(identity, PlatformAiApprovalService.HTTP_API_WRITE, "HTTP_API:" + apiId, body));
    }

    private static ResponseEntity<?> executeHttpWrite(McpPlatformProtocolService ctx, ConnectionIdentity identity, String approvalId) {
        var claim = ctx.approvals.claim(identity, approvalId, PlatformAiApprovalService.HTTP_API_WRITE);
        Map<String, Object> frozen = claim.arguments();
        Long apiId = asLong(frozen.get("apiId"));
        ResponseEntity<?> preDispatchFailure = null;
        try {
            if (apiId == null || apiId <= 0 || !("HTTP_API:" + apiId).equals(claim.subject())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "API approval target is invalid");
            }
            ResponseEntity<?> response = ctx.invocations.httpWriteContext(identity.session(), apiId);
            if (response == null || !response.getStatusCode().is2xxSuccessful()) {
                preDispatchFailure = response == null ? ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build() : response;
            } else {
                Map<String, Object> context = httpWriteContext(ctx.objectMapper, response.getBody(), apiId, frozen);
                for (String field : List.of("qualifiedName", "projectId", "projectCode", "environment", "sideEffect",
                        "httpMethod", "routeTemplate", "targetDescription", "authMode", "credentialRequired")) {
                    Object current = context.get(field);
                    Object expected = frozen.get(field);
                    if (current instanceof Number && expected instanceof Number) {
                        if (!Objects.equals(asLong(current), asLong(expected))) {
                            preDispatchFailure = ResponseEntity.status(HttpStatus.CONFLICT).build();
                            break;
                        }
                    } else if (!Objects.equals(current, expected)) {
                        preDispatchFailure = ResponseEntity.status(HttpStatus.CONFLICT).build();
                        break;
                    }
                }
            }
        } catch (RuntimeException failure) {
            preDispatchFailure = failure instanceof ResponseStatusException status
                    ? ResponseEntity.status(status.getStatusCode()).build()
                    : ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        if (preDispatchFailure != null) {
            ctx.approvals.finish(identity, approvalId, "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
            return preDispatchFailure;
        }
        Map<String, Object> invocation = new LinkedHashMap<>();
        for (String field : List.of("invocationId", "expectedContractHash", "expectedSourceSetRevision",
                "connectionRevision", "expectedCredentialRevision", "pathParams", "queryParams", "body")) {
            if (frozen.containsKey(field)) invocation.put(field, frozen.get(field));
        }
        ResponseEntity<?> response;
        try {
            response = ctx.invocations.invokeHttpApproved(identity.session(), apiId, invocation);
        } catch (RuntimeException uncertain) {
            ctx.approvals.finish(identity, approvalId, "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");
            return ResponseEntity.accepted().body(Map.of("status", "UNKNOWN", "queryable", true,
                    "invocationId", String.valueOf(frozen.get("invocationId")), "projectCode", String.valueOf(frozen.get("projectCode")),
                    "approvalId", approvalId));
        }
        String outcome = approvalOutcome(ctx.objectMapper, response);
        ctx.approvals.finish(identity, approvalId, outcome, outcome.equals("UNKNOWN") ? "PLATFORM_APPROVAL_EXECUTION_UNKNOWN" : null);
        return response;
    }

    private static Map<String, Object> httpWriteContext(ObjectMapper objectMapper, Object body, long apiId, Map<String, Object> expected) {
        final Map<String, Object> context;
        try {
            context = objectMapper.convertValue(body, new com.fasterxml.jackson.core.type.TypeReference<>() { });
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "API context is invalid");
        }
        if (context == null || !Objects.equals(asLong(context.get("apiId")), apiId)
                || asLong(context.get("projectId")) == null || asLong(context.get("projectId")) <= 0
                || !(context.get("projectCode") instanceof String project) || project.isBlank()
                || !(context.get("qualifiedName") instanceof String name) || name.isBlank()
                || !(context.get("environment") instanceof String environment) || environment.isBlank()
                || !(context.get("authMode") instanceof String mode) || mode.isBlank()
                || !(context.get("credentialRequired") instanceof Boolean)
                || !(context.get("targetDescription") instanceof String target) || target.isBlank()
                || !(context.get("sideEffect") instanceof String sideEffect)
                || !Set.of("WRITE", "IDEMPOTENT_WRITE", "IRREVERSIBLE").contains(sideEffect)
                || asLong(context.get("connectionRevision")) == null || asLong(context.get("connectionRevision")) <= 0
                || Boolean.TRUE.equals(context.get("credentialRequired")) && !(context.get("credentialRevision") instanceof String)
                || !Objects.equals(context.get("acceptedContractHash"), expected.get("expectedContractHash"))
                || !Objects.equals(context.get("sourceSetRevision"), expected.get("expectedSourceSetRevision"))
                || !Objects.equals(asLong(context.get("connectionRevision")), asLong(expected.get("connectionRevision")))
                || !Objects.equals(context.get("credentialRevision"), expected.get("expectedCredentialRevision"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "API context changed or is not executable");
        }
        return context;
    }

    private static String normalizedSideEffect(String value) {
        return value == null || value.isBlank() ? "WRITE" : value.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private static Long asLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static String approvalOutcome(ObjectMapper objectMapper, ResponseEntity<?> response) {
        if (response == null || response.getStatusCode().is5xxServerError()) return "UNKNOWN";
        if (!response.getStatusCode().is2xxSuccessful()) return "FAILED";
        final Map<?, ?> body;
        try {
            body = objectMapper.convertValue(response.getBody(), Map.class);
        } catch (IllegalArgumentException invalid) {
            return "UNKNOWN";
        }
        if (body == null || !(body.get("status") instanceof String status)) return "UNKNOWN";
        return switch (status) {
            case "SUCCEEDED" -> "SUCCEEDED";
            case "BUSINESS_FAILED", "NOT_DISPATCHED" -> "FAILED";
            default -> "UNKNOWN";
        };
    }
}
