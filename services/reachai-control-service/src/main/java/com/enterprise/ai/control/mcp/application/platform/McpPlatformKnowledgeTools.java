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

/** Knowledge base, chunks, imports, uploads, and business index Platform MCP tools. */
final class McpPlatformKnowledgeTools {

    static final List<Tool> TOOLS = List.of(
            new Tool("reachai_knowledge_settings_context", "读取知识库当前完整设置、实际归属和修订，供与人的编辑协作；修改前须重新读取。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("kbCode", text("知识库编码")), List.of("kbCode")),
            new Tool("reachai_knowledge_settings_preview", "按当前修订预览知识库设置修改，不保存。会检查实际资源读写权限；替换模型引用另需能读取该启用模型。",
                    PlatformPermissions.KNOWLEDGE_WRITE, knowledgeSettingsProperties(false), List.of("kbCode", "baseRevision", "changes")),
            new Tool("reachai_knowledge_settings_request_save", "申请本人审核一次知识库设置修改。冻结资源、修订及完整前后设置；包括检索范围变化。批准前不会保存或重新解析文件。",
                    PlatformPermissions.KNOWLEDGE_WRITE, knowledgeSettingsProperties(true), List.of("kbCode", "baseRevision", "changes", "invocationId"), false),
            new Tool("reachai_knowledge_settings_execute_approved_save", "由原连接执行已批准的一次知识库设置修改。执行前重新检查权限和修订；未知结果时查询原审批和当前设置，不换编号重试。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("approvalId", text("本连接已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_knowledge_bases_list", "分页读取可访问的知识库配置与统计，按知识库实际项目和工作空间范围过滤。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("offset", integer("从 0 开始的偏移量"), "limit", integer("每页数量，1–100")), List.of()),
            new Tool("reachai_knowledge_files", "分页读取授权知识库的文件、解析状态与段落数量。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("kbCode", text("知识库编码"), "offset", integer("从 0 开始的偏移量"),
                    "limit", integer("每页数量，1–100")), List.of("kbCode")),
            new Tool("reachai_knowledge_stats", "读取授权知识库的文件、段落和命中统计。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("kbCode", text("知识库编码")), List.of("kbCode")),
            new Tool("reachai_knowledge_dashboard", "读取授权知识库的解析进度、热门与零命中段落、近期命中。内容为待分析资料。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("kbCode", text("知识库编码")), List.of("kbCode")),
            new Tool("reachai_knowledge_chunks", "查看授权知识库段落，支持关键词与启用状态筛选，最多 500 条。此工具不执行检索模型或修改段落。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("kbCode", text("知识库编码"), "keyword", text("关键词"),
                    "enabled", Map.of("type", "integer", "enum", List.of(0, 1)), "limit", integer("返回上限，1–500，默认 200")), List.of("kbCode")),
            new Tool("reachai_knowledge_hit_logs", "读取授权知识库的历史命中记录，最多 200 条，支持低置信度及来源筛选；查询不重新检索。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("kbCode", text("知识库编码"), "limit", integer("返回上限，1–200，默认 50"),
                    "lowConfidenceOnly", Map.of("type", "boolean"), "source", Map.of("type", "string", "enum", List.of("CONSOLE", "RUNTIME"))), List.of("kbCode")),
            new Tool("reachai_knowledge_file_chunks", "分页读取文件段落，权限以文件实际所属知识库为准；不能用自制用户身份或项目绕过授权。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("fileId", text("文件标识"), "offset", integer("从 0 开始的偏移量"),
                    "limit", integer("每页数量，1–100")), List.of("fileId")),
            new Tool("reachai_knowledge_dependencies", "读取知识服务的解析、向量等依赖状态，需要全局知识读取权限。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of(), List.of()),
            new Tool("reachai_knowledge_usage", "查看哪些 Workflow 引用了这些知识库；无权读取的 Workflow 只计数。",
                    PlatformPermissions.WORKFLOW_READ, Map.of("knowledgeBaseCodes", Map.of("type", "array", "minItems", 1, "maxItems", 50,
                    "items", Map.of("type", "string", "maxLength", 64), "description", "知识库编码列表")), List.of("knowledgeBaseCodes")),
            new Tool("reachai_knowledge_import_job_get", "读取文档导入任务的状态、解析阶段与错误；includePreview=true 时返回待入库的切片预览。与知识库页面使用同一入口和资源授权。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("jobId", text("导入任务标识"),
                    "includePreview", Map.of("type", "boolean", "description", "是否返回切片预览")), List.of("jobId")),
            new Tool("reachai_knowledge_import_job_retry", "重试本人有写权限的失败导入任务，按原提交参数重新处理。必须提交刚读到的状态；状态已变化时拒绝。结果未知时重新读取任务，不直接再次重试。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("jobId", text("导入任务标识"),
                    "expectedStatus", Map.of("type", "string", "enum", List.of("FAILED", "RETRY_WAIT"), "description", "刚读到的任务状态")),
                    List.of("jobId", "expectedStatus"), false),
            new Tool("reachai_knowledge_import_job_request_commit", "申请本人审核把已解析的导入任务正式入库。冻结任务、文件和切片预览摘要；申请不会入库。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("jobId", text("PARSED 状态的导入任务标识"), "invocationId", text("本次申请的小写 UUID")),
                    List.of("jobId", "invocationId"), false),
            new Tool("reachai_knowledge_import_job_execute_approved_commit", "执行本人已批准的一次正式入库；任务或预览变化时拒绝。结果未知时查询原审批并重新读取任务，不新建申请重试。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("approvalId", text("已批准的入库审批标识")), List.of("approvalId"), false),
            new Tool("reachai_knowledge_import_job_request_cancel", "申请本人审核取消一个未完成的导入任务；取消会丢弃已上传的原件。申请不会取消。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("jobId", text("导入任务标识"), "invocationId", text("本次申请的小写 UUID")),
                    List.of("jobId", "invocationId"), false),
            new Tool("reachai_knowledge_import_job_execute_approved_cancel", "执行本人已批准的一次取消；任务已进入索引或已结束时拒绝。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("approvalId", text("已批准的取消审批标识")), List.of("approvalId"), false),
            new Tool("reachai_knowledge_chunk_reembed", "重新向量化一个知识切片（例如修改内容后），与文件详情页上的「重新向量化」相同；需要对该知识库有写权限，可以安全地再次执行。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("fileId", text("文件标识"), "chunkId", integer("切片编号")), List.of("fileId", "chunkId"), false),
            new Tool("reachai_knowledge_chunk_request_change", "申请本人审核一次知识切片修改：改写内容（UPDATE，可同时改标题）或启用/停用（TOGGLE）。冻结当前切片与新内容；申请不会改变切片。改写正文时同步更新向量。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("operation", Map.of("type", "string", "enum", List.of("UPDATE", "TOGGLE"), "description", "操作"),
                    "fileId", text("文件标识"), "chunkId", integer("切片编号"), "title", text("新标题，可选"),
                    "content", Map.of("type", "string", "maxLength", 8000, "description", "新内容，最多 8000 字"), "enabled", Map.of("type", "boolean", "description", "启用或停用"),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "fileId", "chunkId", "invocationId"), false),
            new Tool("reachai_knowledge_chunk_execute_approved_change", "执行本人已批准的一次知识切片修改；切片已被他人改动时拒绝。结果未知时查询原审批并重新读取文件切片，不新建申请重试。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_knowledge_base_create", "新建知识库，与知识库页面上的「新建」相同；只能建在你有知识写权限的范围内（不填时为默认工作空间）。编码唯一；结果未知时先按编码查找，不要直接重试。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("code", text("知识库编码，字母数字开头，可含 . _ : -"), "name", text("名称"), "description", text("说明"),
                    "embeddingModelInstanceId", text("向量模型实例"), "rerankModelInstanceId", text("重排模型实例，可选"),
                    "scope", Map.of("type", "string", "enum", List.of("SHARED", "WORKSPACE", "PROJECT"), "description", "可见范围，默认 WORKSPACE"),
                    "workspaceId", text("工作空间，默认 default"), "projectCode", text("项目编码，范围为 PROJECT 时必填")),
                    List.of("code", "name", "embeddingModelInstanceId"), false),
            new Tool("reachai_knowledge_retrieval_test", "在可读的知识库里做一次检索测试，返回命中的切片与得分；默认不记入命中统计。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("query", Map.of("type", "string", "maxLength", 2000, "description", "检索问题"), "knowledgeBaseCodes", Map.of("type", "array", "minItems", 1, "maxItems", 20,
                            "items", Map.of("type", "string"), "description", "知识库编码"), "topK", integer("返回条数，1–50"),
                    "recordHit", Map.of("type", "boolean", "description", "是否记入命中统计，默认否")), List.of("query", "knowledgeBaseCodes")),
            new Tool("reachai_knowledge_request_delete", "申请本人审核删除一个知识库（连同其中所有文件和切片）或其中一个文件。冻结知识库与文件清单；删除无法撤销，所以要本人批准。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("operation", Map.of("type", "string", "enum", List.of("DELETE_BASE", "DELETE_FILE"), "description", "操作"),
                    "kbCode", text("知识库编码"), "fileId", text("文件标识，删除文件时必填"), "invocationId", text("本次申请的小写 UUID")),
                    List.of("operation", "kbCode", "invocationId"), false),
            new Tool("reachai_knowledge_execute_approved_delete", "执行本人已批准的一次知识库或文件删除；知识库或文件清单已变化时拒绝。结果未知时查询原审批并重新读取，不新建申请重试。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false),
            new Tool("reachai_upload_get", "查看本连接上传的一个文件（名称、大小、SHA-256、过期时间）。上传方法：用本连接的令牌向 /mcp/platform/uploads?fileName=<文件名> 发送 POST，请求体为文件原始内容（application/octet-stream，最大 20MB），返回 uploadId；上传一小时后过期，被导入工具使用后即删除。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("uploadId", text("上传标识")), List.of("uploadId")),
            new Tool("reachai_knowledge_import_job_submit", "把已上传的文件提交为知识库导入任务，与知识库页面上传相同；任务解析后停在待入库，须再用 reachai_knowledge_import_job_request_commit 申请入库。上传在提交时即被使用；结果未知时先查看知识库文件，不要直接重新提交。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("uploadId", text("上传标识"), "knowledgeBaseCode", text("知识库编码"),
                    "chunkStrategy", Map.of("type", "string", "enum", List.of("fixed_length", "paragraph", "semantic"), "description", "切分方式，默认 fixed_length"),
                    "chunkSize", integer("切片长度，默认 500"), "chunkOverlap", integer("切片重叠，默认 50")),
                    List.of("uploadId", "knowledgeBaseCode"), false),
            new Tool("reachai_knowledge_import_file_reparse", "重新解析未提交导入任务里的一个文件，只更新预览；写入知识库仍要经过提交审核。结果未知时先读取导入任务。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("fileId", text("导入文件标识")), List.of("fileId"), false),
            new Tool("reachai_business_indexes_list", "列出业务数据索引；需要全局知识读取权限。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of(), List.of()),
            new Tool("reachai_business_index_get", "读取业务数据索引定义；需要全局知识读取权限。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("indexCode", text("业务数据索引编码")), List.of("indexCode")),
            new Tool("reachai_business_index_stats", "读取业务数据索引统计；需要全局知识读取权限。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("indexCode", text("业务数据索引编码")), List.of("indexCode")),
            new Tool("reachai_business_index_failures", "读取业务数据索引最多 100 条失败记录的标识、修订和原因。需要全局知识读取权限。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("indexCode", text("业务数据索引编码")), List.of("indexCode")),
            new Tool("reachai_business_index_retry", "重新排队选定的失败记录。先核对失败原因，结果未知时重新读取统计与失败记录。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("indexCode", text("业务数据索引编码"),
                    "bizIds", Map.of("type", "array", "items", Map.of("type", "string", "maxLength", 128),
                            "minItems", 1, "maxItems", 100, "uniqueItems", true)), List.of("indexCode", "bizIds"), false),
            new Tool("reachai_business_index_search", "在业务数据索引内检索；需要全局知识读取权限。",
                    PlatformPermissions.KNOWLEDGE_READ, Map.of("indexCode", text("业务数据索引编码"), "query", text("搜索内容"),
                    "topK", integer("返回数量，1–50"), "mode", Map.of("type", "string", "enum", List.of("EXACT", "KEYWORD", "VECTOR", "HYBRID")), "scoreThreshold", Map.of("type", "number", "minimum", 0, "maximum", 1),
                    "filters", McpPlatformInputSchemas.dynamic("按索引定义将字段映射到字符串数组，按 IN 匹配")), List.of("indexCode", "query")),
            new Tool("reachai_business_index_create", "新建业务数据索引（空索引，记录由业务系统推送），与页面上的「新建」相同；需要全局知识写入权限。结果未知时先读取业务数据索引列表，不要直接再次创建。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("index", McpPlatformInputSchemas.index(true)),
                    List.of("index"), false),
            new Tool("reachai_business_index_rebuild", "按当前定义重建业务数据索引的向量，与页面上的「重建」相同；需要全局知识写入权限。结果未知时先读取统计。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("indexCode", text("业务数据索引编码")), List.of("indexCode"), false),
            new Tool("reachai_business_index_request_change", "申请本人审核一次业务数据索引修改或删除：修改会改变检索它的 Agent 看到的内容，删除会移除全部记录且不能恢复，所以要本人批准。修改时 fields 只传要改的字段。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("operation", Map.of("type", "string", "enum", List.of("UPDATE", "DELETE"), "description", "操作"),
                    "indexCode", text("业务数据索引编码"),
                    "fields", McpPlatformInputSchemas.index(false),
                    "invocationId", text("本次申请的小写 UUID")), List.of("operation", "indexCode", "invocationId"), false),
            new Tool("reachai_business_index_execute_approved_change", "执行本人已批准的一次业务数据索引修改或删除；索引定义已被改动时拒绝。结果未知时查询原审批并重新读取业务数据索引，不新建申请重试。",
                    PlatformPermissions.KNOWLEDGE_WRITE, Map.of("approvalId", text("已批准的审批标识")), List.of("approvalId"), false)
    );

    private static final Set<String> TOOL_NAMES = TOOLS.stream()
            .map(Tool::name)
            .collect(Collectors.toUnmodifiableSet());

    private McpPlatformKnowledgeTools() {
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
            case "reachai_knowledge_import_file_reparse" -> ctx.knowledgeImports.reparse(identity, requiredText(arguments, "fileId"));
            case "reachai_knowledge_settings_context" -> ctx.knowledgeSettings.context(actor, knowledgeBaseCode(arguments));
            case "reachai_knowledge_settings_preview" -> ctx.knowledgeSettings.preview(actor, knowledgeBaseCode(arguments),
                        knowledgeSettingsRevision(arguments), knowledgeSettingsChanges(arguments));
            case "reachai_knowledge_settings_request_save" -> ctx.knowledgeSettingsApprovals.request(identity, knowledgeBaseCode(arguments),
                        knowledgeSettingsRevision(arguments), knowledgeSettingsChanges(arguments), invocationId(arguments));
            case "reachai_knowledge_settings_execute_approved_save" -> ctx.knowledgeSettingsApprovals.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_knowledge_bases_list", "reachai_knowledge_files", "reachai_knowledge_file_chunks" -> {
                    var operation = "reachai_knowledge_bases_list".equals(name) ? McpPlatformKnowledgeCatalogPort.Operation.BASES
                            : "reachai_knowledge_files".equals(name) ? McpPlatformKnowledgeCatalogPort.Operation.FILES
                            : McpPlatformKnowledgeCatalogPort.Operation.FILE_CHUNKS;
                    var parameters = operation == McpPlatformKnowledgeCatalogPort.Operation.BASES ? Map.<String, Object>of()
                            : Map.<String, Object>of(operation == McpPlatformKnowledgeCatalogPort.Operation.FILES ? "kbCode" : "fileId",
                            requiredText(arguments, operation == McpPlatformKnowledgeCatalogPort.Operation.FILES ? "kbCode" : "fileId"));
                    int offset = nonNegativeInt(arguments, "offset", 0), limit = boundedInt(arguments, "limit", 50, 100);
                    yield catalogPage(ctx.objectMapper, ctx.knowledgeCatalog.read(actor, operation, parameters), offset, limit);
                }
            case "reachai_knowledge_stats", "reachai_knowledge_dashboard" -> ctx.knowledgeCatalog.read(actor,
                        "reachai_knowledge_stats".equals(name) ? McpPlatformKnowledgeCatalogPort.Operation.STATS : McpPlatformKnowledgeCatalogPort.Operation.DASHBOARD,
                        Map.of("kbCode", requiredText(arguments, "kbCode")));
            case "reachai_knowledge_chunks", "reachai_knowledge_hit_logs" -> ctx.knowledgeCatalog.read(actor,
                        "reachai_knowledge_chunks".equals(name) ? McpPlatformKnowledgeCatalogPort.Operation.CHUNKS : McpPlatformKnowledgeCatalogPort.Operation.HIT_LOGS,
                        knowledgeQuery(arguments, "reachai_knowledge_chunks".equals(name)));
            case "reachai_upload_get" -> ctx.uploadTools.describe(identity, requiredText(arguments, "uploadId"));
            case "reachai_knowledge_import_job_submit" -> ctx.uploadTools.submitKnowledgeImport(identity, requiredText(arguments, "uploadId"),
                        requiredText(arguments, "knowledgeBaseCode"), optionalText(arguments, "chunkStrategy"),
                        boundedInt(arguments, "chunkSize", 500, 4000), nonNegativeInt(arguments, "chunkOverlap", 50));
            case "reachai_knowledge_base_create" -> {
                    Map<String, Object> fields = new LinkedHashMap<>();
                    for (String field : List.of("code", "name", "description", "embeddingModelInstanceId",
                            "rerankModelInstanceId", "workspaceId", "projectCode")) {
                        String value = optionalText(arguments, field);
                        if (value != null) fields.put(field, value);
                    }
                    if (arguments.containsKey("scope")) fields.put("scope", enumText(arguments, "scope", Set.of("SHARED", "WORKSPACE", "PROJECT")));
                    yield ctx.knowledgeBases.create(identity, fields);
                }
            case "reachai_knowledge_retrieval_test" -> ctx.knowledgeBases.retrievalTest(identity, requiredText(arguments, "query", 2000),
                        stringList(arguments, "knowledgeBaseCodes", 20), arguments.containsKey("topK") ? boundedInt(arguments, "topK", 5, 50) : null,
                        Boolean.TRUE.equals(optionalBoolean(arguments, "recordHit")));
            case "reachai_knowledge_request_delete" -> {
                    var deletion = McpPlatformKnowledgeBaseService.Deletion.valueOf(enumText(arguments, "operation", Set.of("DELETE_BASE", "DELETE_FILE")));
                    yield ctx.knowledgeBases.requestDelete(identity, deletion, requiredText(arguments, "kbCode"),
                            deletion == McpPlatformKnowledgeBaseService.Deletion.DELETE_FILE ? requiredText(arguments, "fileId") : null, invocationId(arguments));
                }
            case "reachai_knowledge_execute_approved_delete" -> ctx.knowledgeBases.executeDelete(identity, requiredText(arguments, "approvalId"));
            case "reachai_knowledge_chunk_reembed" -> ctx.knowledgeChunks.reembed(identity, requiredText(arguments, "fileId"), requiredLong(arguments, "chunkId"));
            case "reachai_knowledge_chunk_request_change" -> {
                    var operation = McpPlatformKnowledgeChunkPort.Operation.valueOf(enumText(arguments, "operation", Set.of("UPDATE", "TOGGLE")));
                    Map<String, Object> change = new LinkedHashMap<>();
                    if (operation == McpPlatformKnowledgeChunkPort.Operation.UPDATE) {
                        change.put("content", requiredText(arguments, "content", 8000));
                        if (optionalText(arguments, "title") != null) change.put("title", optionalText(arguments, "title"));
                    } else {
                        change.put("enabled", optionalBoolean(arguments, "enabled"));
                    }
                    yield ctx.knowledgeChunks.request(identity, operation, requiredText(arguments, "fileId"), requiredLong(arguments, "chunkId"),
                            change, invocationId(arguments));
                }
            case "reachai_knowledge_chunk_execute_approved_change" -> ctx.knowledgeChunks.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_knowledge_usage" -> ctx.reads.workflowKnowledgeUsage(actor, knowledgeBaseCodes(arguments));
            case "reachai_knowledge_import_job_get" -> ctx.knowledgeImports.job(identity, requiredText(arguments, "jobId"),
                        Boolean.TRUE.equals(optionalBoolean(arguments, "includePreview")));
            case "reachai_knowledge_import_job_retry" -> ctx.knowledgeImports.retry(identity, requiredText(arguments, "jobId"),
                        requiredText(arguments, "expectedStatus"));
            case "reachai_knowledge_import_job_request_commit" -> ctx.knowledgeImports.request(identity,
                        McpPlatformKnowledgeImportPort.Operation.COMMIT, requiredText(arguments, "jobId"), invocationId(arguments));
            case "reachai_knowledge_import_job_execute_approved_commit" -> ctx.knowledgeImports.execute(identity,
                        McpPlatformKnowledgeImportPort.Operation.COMMIT, requiredText(arguments, "approvalId"));
            case "reachai_knowledge_import_job_request_cancel" -> ctx.knowledgeImports.request(identity,
                        McpPlatformKnowledgeImportPort.Operation.CANCEL, requiredText(arguments, "jobId"), invocationId(arguments));
            case "reachai_knowledge_import_job_execute_approved_cancel" -> ctx.knowledgeImports.execute(identity,
                        McpPlatformKnowledgeImportPort.Operation.CANCEL, requiredText(arguments, "approvalId"));
            case "reachai_knowledge_dependencies" -> ctx.knowledgeCatalog.read(actor, McpPlatformKnowledgeCatalogPort.Operation.DEPENDENCIES, Map.of());
            case "reachai_business_indexes_list" -> ctx.knowledge.listBusinessIndexes(actor);
            case "reachai_business_index_create" -> ctx.businessIndexes.create(identity, objectArgument(arguments, "index"));
            case "reachai_business_index_rebuild" -> ctx.businessIndexes.rebuild(identity, requiredText(arguments, "indexCode"));
            case "reachai_business_index_request_change" -> ctx.businessIndexes.request(identity,
                        McpPlatformBusinessIndexService.Change.valueOf(enumText(arguments, "operation", Set.of("UPDATE", "DELETE"))),
                        requiredText(arguments, "indexCode"), objectArgument(arguments, "fields"), invocationId(arguments));
            case "reachai_business_index_execute_approved_change" -> ctx.businessIndexes.execute(identity, requiredText(arguments, "approvalId"));
            case "reachai_business_index_get" -> ctx.knowledge.getBusinessIndex(actor, requiredText(arguments, "indexCode"));
            case "reachai_business_index_stats" -> ctx.knowledge.businessIndexStats(actor, requiredText(arguments, "indexCode"));
            case "reachai_business_index_failures" -> ctx.knowledge.businessIndexFailures(actor, requiredText(arguments, "indexCode"));
            case "reachai_business_index_retry" -> ctx.businessIndexes.retry(identity, requiredText(arguments, "indexCode"),
                    failedIds(arguments.get("bizIds")));
            case "reachai_business_index_search" -> ctx.knowledge.searchBusinessIndex(actor,
                        requiredText(arguments, "indexCode"), indexSearchBody(arguments));
            default -> throw new McpDomainException("MCP_TOOL_NOT_VISIBLE", "unknown platform tool");
        };
    }

    private static List<String> knowledgeBaseCodes(Map<String, Object> args) {
        if (!(args.get("knowledgeBaseCodes") instanceof List<?> values) || values.isEmpty() || values.size() > 50) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "knowledgeBaseCodes must list 1 to 50 codes");
        }
        List<String> codes = new ArrayList<>();
        for (Object value : values) {
            if (!(value instanceof String code) || !code.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}")) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "knowledgeBaseCodes contains an invalid code");
            }
            codes.add(code);
        }
        return codes;
    }

    private static String knowledgeBaseCode(Map<String, Object> args) {
        String code = requiredText(args, "kbCode");
        if (!code.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}")) throw new McpDomainException("MCP_PARAMS_INVALID", "invalid knowledge base code");
        return code;
    }

    private static String knowledgeSettingsRevision(Map<String, Object> args) {
        String revision = requiredText(args, "baseRevision");
        if (!revision.matches("[a-f0-9]{64}")) throw new McpDomainException("MCP_PARAMS_INVALID", "invalid knowledge settings revision");
        return revision;
    }

    private static Map<String, Object> knowledgeSettingsChanges(Map<String, Object> args) {
        if (!(args.get("changes") instanceof Map<?, ?> raw) || raw.isEmpty()) throw new McpDomainException("MCP_PARAMS_INVALID", "settings changes are required");
        var changes = new LinkedHashMap<String, Object>();
        var fields = knowledgeSettingsFields();
        for (var entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String field) || !fields.containsKey(field)) throw new McpDomainException("MCP_PARAMS_INVALID", "unknown settings field");
            @SuppressWarnings("unchecked") var schema = (Map<String, Object>) fields.get(field);
            Object value = entry.getValue(), type = schema.get("type");
            boolean valid = value == null ? type instanceof List<?> types && types.contains("null")
                    : type instanceof List<?> || "string".equals(type) ? value instanceof String text && text.length() <= ((Number) schema.getOrDefault("maxLength", 256)).intValue()
                    && text.length() >= ((Number) schema.getOrDefault("minLength", 0)).intValue() && (!schema.containsKey("enum") || ((List<?>) schema.get("enum")).contains(text))
                    : "boolean".equals(type) ? value instanceof Boolean
                    : value instanceof Number number && Double.isFinite(number.doubleValue())
                    && number.doubleValue() >= ((Number) schema.get("minimum")).doubleValue() && number.doubleValue() <= ((Number) schema.get("maximum")).doubleValue()
                    && (!"integer".equals(type) || number.toString().matches("[0-9]+"));
            if (!valid) throw new McpDomainException("MCP_PARAMS_INVALID", "invalid settings value");
            changes.put(field, value);
        }
        return changes;
    }

    private static Map<String, Object> knowledgeQuery(Map<String, Object> args, boolean chunks) {
        var parameters = new LinkedHashMap<String, Object>();
        parameters.put("kbCode", requiredText(args, "kbCode"));
        parameters.put("limit", boundedInt(args, "limit", chunks ? 200 : 50, chunks ? 500 : 200));
        if (chunks) {
            String keyword = optionalText(args, "keyword");
            if (keyword != null) parameters.put("keyword", keyword);
            if (args.containsKey("enabled")) {
                Object enabled = args.get("enabled");
                if (!(enabled instanceof Number) || !Set.of("0", "1").contains(enabled.toString())) {
                    throw new McpDomainException("MCP_PARAMS_INVALID", "enabled must be 0 or 1");
                }
                parameters.put("enabled", Integer.parseInt(enabled.toString()));
            }
        } else {
            Boolean low = optionalBoolean(args, "lowConfidenceOnly");
            if (low != null) parameters.put("lowConfidenceOnly", low);
            String source = optionalText(args, "source");
            if (source != null) {
                if (!Set.of("CONSOLE", "RUNTIME").contains(source)) throw new McpDomainException("MCP_PARAMS_INVALID", "invalid hit log source");
                parameters.put("source", source);
            }
        }
        return parameters;
    }

    private static List<String> failedIds(Object raw) {
        if (!(raw instanceof List<?> ids) || ids.isEmpty() || ids.size() > 100) {
            throw new McpDomainException("MCP_PARAMS_INVALID", "Select 1 to 100 failed records");
        }
        List<String> selected = new ArrayList<>();
        for (Object id : ids) {
            if (!(id instanceof String s) || s.isBlank() || s.length() > 128 || selected.contains(s)) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "Select valid, distinct record IDs");
            }
            selected.add(s);
        }
        return selected;
    }

    private static Map<String, Object> indexSearchBody(Map<String, Object> args) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", requiredText(args, "query"));
        body.put("topK", boundedInt(args, "topK", 10, 50));
        if (args.containsKey("mode")) body.put("mode", enumText(args, "mode", Set.of("EXACT", "KEYWORD", "VECTOR", "HYBRID")));
        Object threshold = args.get("scoreThreshold");
        if (threshold != null) {
            if (!(threshold instanceof Number value) || !Double.isFinite(value.doubleValue())
                    || value.doubleValue() < 0 || value.doubleValue() > 1) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "scoreThreshold must be between 0 and 1");
            }
            body.put("scoreThreshold", value.doubleValue());
        }
        Object rawFilters = args.get("filters");
        if (rawFilters != null) {
            if (!(rawFilters instanceof Map<?, ?> filters) || filters.size() > 16) {
                throw new McpDomainException("MCP_PARAMS_INVALID", "filters must be an object with at most 16 fields");
            }
            Map<String, List<String>> safeFilters = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : filters.entrySet()) {
                if (!(entry.getKey() instanceof String key) || !key.matches("[A-Za-z_][A-Za-z0-9_]{0,127}")
                        || !(entry.getValue() instanceof List<?> values) || values.isEmpty() || values.size() > 100) {
                    throw new McpDomainException("MCP_PARAMS_INVALID", "invalid filter field or values");
                }
                List<String> safeValues = new ArrayList<>();
                for (Object value : values) {
                    if (!(value instanceof String text) || text.length() > 256) {
                        throw new McpDomainException("MCP_PARAMS_INVALID", "filter values must be strings");
                    }
                    safeValues.add(text);
                }
                safeFilters.put(key, safeValues);
            }
            body.put("conditions", safeFilters.entrySet().stream().map(entry ->
                    Map.of("field", entry.getKey(), "op", "IN", "value", entry.getValue())).toList());
        }

        return body;
    }
}
