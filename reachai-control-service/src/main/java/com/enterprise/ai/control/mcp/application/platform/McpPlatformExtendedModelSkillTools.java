package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.enterprise.ai.control.mcp.application.platform.McpPlatformToolSupport.*;

/**
 * Extended Platform MCP domain tools for external Knowledge providers, Skill agent-binding inspection,
 * owner-approved Skill metadata/online authoring/version editing, and Model pricing/connection-reuse/template creation.
 */
final class McpPlatformExtendedModelSkillTools {

    static final List<Tool> TOOLS = List.of(
            new Tool("reachai_knowledge_external_providers",
                    "读取平台支持的外部知识库供应商类型目录（如 Dify、百炼、RagFlow 等连接字段说明），只读。",
                    PlatformPermissions.KNOWLEDGE_READ,
                    Map.of(),
                    List.of()),
            new Tool("reachai_skill_agent_bindings",
                    "读取指定标准 Skill 当前已绑定的活跃 Agent 列表（仅返回当前账号具有对应项目 Agent 读权限的绑定记录）。",
                    PlatformPermissions.SKILL_READ,
                    Map.of("skillId", integer("Skill 编号")),
                    List.of("skillId")),
            new Tool("reachai_skill_request_metadata_update",
                    "申请本人审核修改指定标准 Skill 的显示名称与简介元数据。冻结当前 Skill 元数据快照；审核期间被他人改动时拒绝执行。",
                    PlatformPermissions.SKILL_PUBLISH,
                    Map.of("skillId", integer("Skill 编号"),
                            "displayName", Map.of("type", "string", "minLength", 1, "maxLength", 128, "description", "新的显示名称"),
                            "description", Map.of("type", "string", "maxLength", 1024, "description", "可选，新的简介说明（传空字符串可清空）"),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("skillId", "displayName", "invocationId"),
                    false),
            new Tool("reachai_skill_execute_approved_metadata_update",
                    "执行本人已批准的一次标准 Skill 元数据更新；审核期间 Skill 被改动时拒绝执行。结果未知时先读取 Skill 详情，不要直接新建申请重试。",
                    PlatformPermissions.SKILL_PUBLISH,
                    Map.of("approvalId", text("已批准的审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_skill_request_author",
                    "申请本人审核在线编写并创建新的标准 Skill（自动补充规范 Frontmatter 并打包校验）。冻结完整名称、可见范围、目标项目与 SKILL.md 内容摘要；批准后单次执行。",
                    PlatformPermissions.SKILL_IMPORT,
                    Map.ofEntries(
                            Map.entry("publisher", text("可选，发布者标识（小写字母/数字/._-，禁止使用官方保留名 reachai）")),
                            Map.entry("name", text("标准 Skill 英文标识（小写字母、数字与单个连字符，最长 64 位）")),
                            Map.entry("displayName", Map.of("type", "string", "minLength", 1, "maxLength", 128, "description", "显示名称")),
                            Map.entry("description", Map.of("type", "string", "maxLength", 1024, "description", "可选，Skill 简介")),
                            Map.entry("visibility", Map.of("type", "string", "enum", List.of("PRIVATE", "PROJECT", "SHARED", "PUBLIC"), "description", "可见范围，默认 PRIVATE")),
                            Map.entry("projectCode", text("可见范围为 PROJECT 时必填的目标项目编码")),
                            Map.entry("version", text("可选，初始版本号，默认 1.0.0")),
                            Map.entry("skillMd", Map.of("type", "string", "minLength", 1, "description", "SKILL.md 完整 Markdown 正文（最长 48KB）")),
                            Map.entry("publishImmediately", Map.of("type", "boolean", "description", "可选，具备评审与发布权限且无脚本时是否直接发布并设为默认版本，默认 false")),
                            Map.entry("invocationId", text("本次申请的小写 UUID"))),
                    List.of("name", "displayName", "skillMd", "invocationId"),
                    false),
            new Tool("reachai_skill_execute_approved_author",
                    "执行本人已批准的一次在线编写新 Skill；同名同范围版本已在审核期间变化时拒绝执行。结果未知时先查询 Skill 列表，不要直接新建申请重试。",
                    PlatformPermissions.SKILL_IMPORT,
                    Map.of("approvalId", text("已批准的审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_skill_version_request_edit",
                    "申请本人审核基于指定 Skill 版本在线编辑或新增包内文本文件并生成不可变新版本。冻结基线 skillId、基线版本摘要与待写入文件内容摘要；官方内置 Skill 内容只读。",
                    PlatformPermissions.SKILL_IMPORT,
                    Map.of("skillId", integer("Skill 编号"),
                            "versionId", integer("作为编辑基线的现有版本编号"),
                            "path", text("包内相对文件路径（如 SKILL.md 或 references/guide.md，最长 240 字符）"),
                            "content", Map.of("type", "string", "description", "完整文件新内容（UTF-8 文本，最长 48KB）"),
                            "version", text("可选，新版本号；省略时自动递增补丁版本号"),
                            "releaseNote", Map.of("type", "string", "maxLength", 400, "description", "可选，本次变更说明"),
                            "publishImmediately", Map.of("type", "boolean", "description", "可选，具备评审与发布权限且无脚本时是否直接发布并设为默认版本，默认 false"),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("skillId", "versionId", "path", "content", "invocationId"),
                    false),
            new Tool("reachai_skill_version_execute_approved_edit",
                    "执行本人已批准的一次 Skill 版本文件编辑并生成新版本；基线版本或版本目录在审核期间变化时拒绝执行。结果未知时先用 reachai_skill_get 查看版本列表。",
                    PlatformPermissions.SKILL_IMPORT,
                    Map.of("approvalId", text("已批准的审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_model_price_request_update",
                    "申请本人审核修改模型实例的计费单价（每百万输入/输出 Token 价格与币种 CNY/USD）。校验实例所属项目模型管理权限，冻结当前价格与脱敏实例状态；改动后拒绝执行。",
                    PlatformPermissions.MODEL_MANAGE,
                    Map.of("modelId", text("模型实例标识"),
                            "inputPricePerMillion", Map.of("type", List.of("number", "null"), "minimum", 0, "maximum", 100000, "description", "每百万输入 Token 单价（传 null 清空；省略则保持原值）"),
                            "outputPricePerMillion", Map.of("type", List.of("number", "null"), "minimum", 0, "maximum", 100000, "description", "每百万输出 Token 单价（传 null 清空；省略则保持原值）"),
                            "currency", Map.of("type", "string", "enum", List.of("CNY", "USD"), "description", "计费币种：CNY 或 USD"),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("modelId", "invocationId"),
                    false),
            new Tool("reachai_model_price_execute_approved_update",
                    "执行本人已批准的一次模型实例单价更新；实例或原单价在审核期间被改动时拒绝执行。结果未知时先用 reachai_model_price_get 核对。",
                    PlatformPermissions.MODEL_MANAGE,
                    Map.of("approvalId", text("已批准的审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_model_connection_request_create",
                    "申请本人审核复用独立模型实例已保存的连接凭据（密钥不离开服务端）在同一项目范围新建另一个模型实例。冻结源实例脱敏快照与待创建模型参数；批准后单次执行。",
                    PlatformPermissions.MODEL_MANAGE,
                    Map.of("modelId", text("提供已保存连接的源模型实例标识"),
                            "name", Map.of("type", "string", "minLength", 1, "maxLength", 128, "description", "新模型实例显示名称"),
                            "modelType", Map.of("type", "string", "enum", List.of("LLM", "EMBEDDING", "RERANKER"), "description", "新模型类型"),
                            "modelName", text("供应商模型标识（如 gpt-4o-mini、text-embedding-3-small）"),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("modelId", "name", "modelType", "modelName", "invocationId"),
                    false),
            new Tool("reachai_model_connection_execute_approved_create",
                    "执行本人已批准的一次复用连接新建模型实例；源实例在审核期间变化或已归档时拒绝执行。结果未知时先读取模型列表，不直接新建申请重试。",
                    PlatformPermissions.MODEL_MANAGE,
                    Map.of("approvalId", text("已批准的审批单标识")),
                    List.of("approvalId"),
                    false),
            new Tool("reachai_model_test_connection_model",
                    "复用已保存模型实例的连接凭据试测同一供应商下的其他模型连通性，不返回密钥、不保存新实例；需要源实例所属项目的模型管理权限。",
                    PlatformPermissions.MODEL_MANAGE,
                    Map.of("modelId", text("提供已保存连接的源模型实例标识"),
                            "modelType", Map.of("type", "string", "enum", List.of("LLM", "EMBEDDING", "RERANKER"), "description", "待探测的模型类型"),
                            "modelName", text("待探测的供应商模型标识")),
                    List.of("modelId", "modelType", "modelName"),
                    false),
            new Tool("reachai_model_template_request_create",
                    "申请本人审核从提供商模型模板新建模型实例。按目标项目校验模型管理权限；connection 中的 apiKey 等密钥绝不明文落库，仅保存加盐 SHA-256 指纹，执行时须再次提供同一密钥。",
                    PlatformPermissions.MODEL_MANAGE,
                    Map.of("templateId", text("模型模板标识（可从 reachai_model_templates_list 获取）"),
                            "fields", Map.of("type", "object",
                                    "additionalProperties", false,
                                    "description", "模板实例化字段",
                                    "properties", Map.of(
                                            "name", text("新模型实例名称，必填"),
                                            "modelName", text("可选，覆盖模板默认供应商模型名"),
                                            "projectCode", text("可选，归属项目编码；省略表示全局模型（需全局模型管理权限）"),
                                            "connection", Map.of("type", "object", "description", "可选，覆盖连接配置（如 baseUrl、apiKey）；密钥仅冻结加盐指纹"),
                                            "defaultOptions", Map.of("type", "object", "description", "可选，覆盖默认模型参数"),
                                            "paramsSchema", Map.of("description", "可选，参数定义对象或数组"),
                                            "status", Map.of("type", "string", "enum", List.of("ACTIVE", "DISABLED"), "description", "可选，初始状态，默认 ACTIVE"),
                                            "remark", text("可选，备注说明")),
                                    "required", List.of("name")),
                            "invocationId", text("本次申请的小写 UUID")),
                    List.of("templateId", "fields", "invocationId"),
                    false),
            new Tool("reachai_model_template_execute_approved_create",
                    "执行本人已批准的一次从模板创建模型实例；申请中填写过的 connection 密钥（如 apiKey）必须在 secrets 中按相同字段名再次传入核对指纹。结果未知时先查询模型列表。",
                    PlatformPermissions.MODEL_MANAGE,
                    Map.of("approvalId", text("已批准的审批单标识"),
                            "secrets", Map.of("type", "object", "description", "申请时 connection 中包含的新密钥键值对（如 apiKey），无新密钥时可省略")),
                    List.of("approvalId"),
                    false)
    );

    private static final Set<String> TOOL_NAMES = TOOLS.stream()
            .map(Tool::name)
            .collect(Collectors.toUnmodifiableSet());

    private McpPlatformExtendedModelSkillTools() {
    }

    static boolean supports(String name) {
        return TOOL_NAMES.contains(name);
    }

    static ResponseEntity<?> dispatch(McpPlatformExtendedModelSkillService service,
                                      ConnectionIdentity identity,
                                      String name,
                                      Map<String, Object> arguments) {
        return switch (name) {
            case "reachai_knowledge_external_providers" -> service.externalKnowledgeProviders(identity);
            case "reachai_skill_agent_bindings" -> service.skillAgentBindings(
                    identity, requiredLong(arguments, "skillId"));
            case "reachai_skill_request_metadata_update" -> service.requestSkillMetadataUpdate(
                    identity,
                    requiredLong(arguments, "skillId"),
                    boundedString(arguments, "displayName", 128, true, false),
                    boundedString(arguments, "description", 1024, false, true),
                    arguments.containsKey("description"),
                    invocationId(arguments));
            case "reachai_skill_execute_approved_metadata_update" -> service.executeApprovedSkillMetadataUpdate(
                    identity, requiredText(arguments, "approvalId"));
            case "reachai_skill_request_author" -> service.requestSkillAuthor(
                    identity,
                    optionalText(arguments, "publisher"),
                    requiredText(arguments, "name"),
                    boundedString(arguments, "displayName", 128, true, false),
                    boundedString(arguments, "description", 1024, false, true),
                    arguments.get("visibility") == null
                            ? "PRIVATE"
                            : enumText(arguments, "visibility", Set.of("PRIVATE", "PROJECT", "SHARED", "PUBLIC")),
                    optionalText(arguments, "projectCode"),
                    optionalText(arguments, "version"),
                    utf8Text(arguments, "skillMd", 48 * 1024, false),
                    optionalBoolean(arguments, "publishImmediately"),
                    invocationId(arguments));
            case "reachai_skill_execute_approved_author" -> service.executeApprovedSkillAuthor(
                    identity, requiredText(arguments, "approvalId"));
            case "reachai_skill_version_request_edit" -> service.requestSkillVersionEdit(
                    identity,
                    requiredLong(arguments, "skillId"),
                    requiredLong(arguments, "versionId"),
                    boundedString(arguments, "path", 240, true, false),
                    utf8Text(arguments, "content", 48 * 1024, true),
                    optionalText(arguments, "version"),
                    boundedString(arguments, "releaseNote", 400, false, false),
                    optionalBoolean(arguments, "publishImmediately"),
                    invocationId(arguments));
            case "reachai_skill_version_execute_approved_edit" -> service.executeApprovedSkillVersionEdit(
                    identity, requiredText(arguments, "approvalId"));
            case "reachai_model_price_request_update" -> {
                Map<String, Object> priceFields = extractPriceFields(arguments);
                yield service.requestModelPriceUpdate(
                        identity,
                        requiredText(arguments, "modelId"),
                        priceFields,
                        invocationId(arguments));
            }
            case "reachai_model_price_execute_approved_update" -> service.executeApprovedModelPriceUpdate(
                    identity, requiredText(arguments, "approvalId"));
            case "reachai_model_connection_request_create" -> service.requestModelConnectionCreate(
                    identity,
                    requiredText(arguments, "modelId"),
                    boundedString(arguments, "name", 128, true, false),
                    enumText(arguments, "modelType", Set.of("LLM", "EMBEDDING", "RERANKER")),
                    boundedString(arguments, "modelName", 256, true, false),
                    invocationId(arguments));
            case "reachai_model_connection_execute_approved_create" -> service.executeApprovedModelConnectionCreate(
                    identity, requiredText(arguments, "approvalId"));
            case "reachai_model_test_connection_model" -> service.testConnectionModel(
                    identity,
                    requiredText(arguments, "modelId"),
                    enumText(arguments, "modelType", Set.of("LLM", "EMBEDDING", "RERANKER")),
                    boundedString(arguments, "modelName", 256, true, false));
            case "reachai_model_template_request_create" -> service.requestModelFromTemplateCreate(
                    identity,
                    requiredText(arguments, "templateId"),
                    requiredObject(arguments, "fields"),
                    invocationId(arguments));
            case "reachai_model_template_execute_approved_create" -> service.executeApprovedModelFromTemplateCreate(
                    identity,
                    requiredText(arguments, "approvalId"),
                    objectArgument(arguments, "secrets"));
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        };
    }

    private static String boundedString(Map<String, Object> args,
                                        String name,
                                        int maxChars,
                                        boolean required,
                                        boolean allowEmpty) {
        Object raw = args.get(name);
        if (raw == null) {
            if (required) {
                throw new McpDomainException("MCP_PARAMS_INVALID", name + " is required");
            }
            return null;
        }
        if (!(raw instanceof String value)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", name + " must be a string");
        }
        String trimmed = value.trim();
        if (!allowEmpty && trimmed.isEmpty()) {
            throw new McpDomainException("MCP_PARAMS_INVALID", name + " must not be blank");
        }
        if (trimmed.length() > maxChars) {
            throw new McpDomainException("MCP_PARAMS_INVALID", name + " exceeds maximum length");
        }
        return trimmed;
    }

    private static String utf8Text(Map<String, Object> args,
                                   String name,
                                   int maxBytes,
                                   boolean allowEmpty) {
        Object raw = args.get(name);
        if (!(raw instanceof String value)) {
            throw new McpDomainException("MCP_PARAMS_INVALID", name + " is required");
        }
        if (!allowEmpty && value.isBlank()) {
            throw new McpDomainException("MCP_PARAMS_INVALID", name + " must not be blank");
        }
        if (value.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new McpDomainException("MCP_PARAMS_INVALID", name + " exceeds maximum UTF-8 byte size");
        }
        return value;
    }

    private static Map<String, Object> extractPriceFields(Map<String, Object> args) {
        Map<String, Object> price = new LinkedHashMap<>();
        for (String key : List.of("inputPricePerMillion", "outputPricePerMillion", "currency")) {
            if (args.containsKey(key)) {
                price.put(key, args.get(key));
            }
        }
        if (price.isEmpty()) {
            throw new McpDomainException("MCP_PARAMS_INVALID",
                    "at least one of inputPricePerMillion, outputPricePerMillion or currency is required");
        }
        return price;
    }
}
