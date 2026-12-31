package com.enterprise.ai.control.mcp.application.platform;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Fixed object shapes are discoverable. Dynamic values come from the referenced resource, never the console UI. */
final class McpPlatformInputSchemas {
    private McpPlatformInputSchemas() {}

    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final Map<String, Object> INTEGER = Map.of("type", "integer");
    private static final Map<String, Object> BOOLEAN = Map.of("type", "boolean");
    private static final Map<String, Object> OBJECT = Map.of("type", "object");
    private static final Map<String, Object> STRINGS = array(STRING);

    private static Map<String, Object> array(Map<String, Object> items) {
        return Map.of("type", "array", "items", items);
    }

    private static Map<String, Object> strings(String... keys) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : keys) result.put(key, STRING);
        return result;
    }

    private static Map<String, Object> shape(String description, Map<String, Object> fields, String... required) {
        return Map.of("type", "object", "description", description, "properties", Map.copyOf(fields),
                "required", List.of(required));
    }

    static Map<String, Object> dynamic(String description) {
        return Map.of("type", "object", "additionalProperties", true, "description", description);
    }

    static Map<String, Object> secrets() {
        return Map.of("type", "object", "additionalProperties", Map.of("type", "string", "writeOnly", true),
                "writeOnly", true, "description", "仅填申请时新增的密钥，字段名及值必须完全一致。无新密钥时省略，禁止在对话输出。");
    }

    static Map<String, Object> credential() {
        var secret = strings("token", "username", "password", "name", "value");
        secret.put("headers", Map.of("type", "object", "additionalProperties", STRING));
        return Map.of("type", "object", "writeOnly", true, "properties", secret, "description",
                "按类型填写。BEARER 用 token，BASIC 用 username/password，API_KEY_HEADER 或 API_KEY_QUERY 用 name/value，CUSTOM_HEADERS 用 headers。禁止回显。");
    }

    static Map<String, Object> connection() {
        return shape("按提供商连接契约提供，不要回显认证信息", Map.of("baseUrl", STRING,
                "apiKey", Map.of("type", "string", "writeOnly", true)));
    }

    static Map<String, Object> modelDraft() {
        var fields = strings("name", "provider", "modelType", "modelName", "protocol", "projectCode");
        fields.put("connection", connection());
        fields.put("defaultOptions", OBJECT);
        return shape("临时连接测试或发现。projectCode 用于核对项目权限，不能引用已有实例 ID", fields, "connection");
    }

    static Map<String, Object> publication() {
        var fields = strings("projectCode", "displayName", "expiresAt");
        fields.put("projectId", INTEGER);
        fields.put("roles", STRINGS);
        fields.put("toolScope", STRINGS);
        for (var key : List.of("enabled", "writeApprovalRequired", "irreversibleAcknowledged")) fields.put(key, BOOLEAN);
        return shape("PUBLISH 仅用 irreversibleAcknowledged。EMPLOYEE_ACCESS 可改项目、显示名、启用和写审批开关。CLIENT_UPDATE 可改 roles、toolScope、enabled、expiresAt。其他操作省略。", fields);
    }

    static Map<String, Object> account() {
        var fields = strings("displayName", "email", "mobile", "status", "roleCode", "roleName", "description");
        fields.put("permissionIds", array(INTEGER));
        fields.put("acknowledgeAssignedUsers", BOOLEAN);
        fields.put("grants", array(shape("角色授权。GLOBAL 和 INDEPENDENT 的 scopeValue 必须为 *。", Map.of(
                "roleId", INTEGER,
                "scopeType", Map.of("type", "string", "enum", List.of("GLOBAL", "PROJECT", "INDEPENDENT")),
                "scopeValue", Map.of("type", "string", "minLength", 1)), "roleId", "scopeType", "scopeValue")));
        return shape("UPDATE_USER 只改用户资料。REPLACE_GRANTS 整组替换 grants。CREATE_ROLE 需要 roleCode 和 roleName。UPDATE_ROLE 不改编码。REVOKE_SESSIONS 不传。", fields);
    }

    static Map<String, Object> identity() {
        var fields = strings("appId", "externalUserId", "externalUserName", "deptName", "status");
        fields.put("id", INTEGER);
        fields.put("deptId", Map.of("type", "string", "description", "业务系统部门标识"));
        fields.put("roles", STRINGS);
        return shape("BUSINESS_IDENTITY_SAVE 需要 appId、externalUserId，修改时带 id。", fields, "appId", "externalUserId");
    }

    static Map<String, Object> businessUser() {
        return shape("至少提供一项需要修改的资料，每项最多 256 字符",
                strings("globalUserId", "displayName", "email", "mobile", "status", "wecomUserId", "feishuUserId"));
    }

    static Map<String, Object> index(boolean create) {
        var fields = strings("indexName", "textTemplate", "embeddingModelInstanceId", "remark");
        fields.put("fieldSchema", Map.of("type", "string", "description", "序列化的 JSON 字段定义"));
        fields.put("dimension", INTEGER);
        fields.put("sdkWriteEnabled", BOOLEAN);
        fields.put("sdkSearchEnabled", BOOLEAN);
        fields.put("rerankModelInstanceId", Map.of("type", "string"));
        if (!create) return shape("仅提供要改的字段。删除时省略", fields);
        fields.putAll(strings("tenantId", "projectCode"));
        fields.put("indexCode", Map.of("type", "string", "pattern", "^[a-zA-Z][a-zA-Z0-9_]{1,62}$"));
        return shape("来源系统使用所属项目编码，索引记录由业务系统推送", fields, "projectCode", "indexCode", "indexName", "fieldSchema", "embeddingModelInstanceId");
    }

    static Map<String, Object> contract() {
        return shape("从已领取任务的上下文原样读取", strings("key", "version"), "key", "version");
    }

    static Map<String, Object> prompt() {
        var fields = strings("name", "description", "systemTemplate", "userTemplate", "modelAlias", "commitMessage");
        fields.put("messagesTemplate", array(OBJECT));
        fields.put("labels", STRINGS);
        for (String field : List.of("variablesSchema", "modelOptions", "outputSchema")) fields.put(field, OBJECT);
        return shape("仅 PUBLISH_VERSION 传入提示词内容和版本信息", fields);
    }

    private static Map<String, Object> evalItem() {
        var item = strings("itemKey", "message");
        item.put("input", OBJECT);
        item.put("expected", OBJECT);
        item.put("tags", STRINGS);
        return item;
    }

    static Map<String, Object> dataset(boolean create) {
        var item = evalItem();
        item.put("enabled", BOOLEAN);
        item.put("metadata", OBJECT);
        var fields = strings("changeNote");
        fields.put("items", Map.of("type", "array", "minItems", 1, "maxItems", 2000,
                "items", shape("itemKey 在同一版本内唯一", item)));
        if (!create) return shape("新版本至少要有一条启用的用例", fields, "items");
        fields.putAll(strings("name", "description", "targetId", "targetType", "source"));
        return shape("目标类型 AGENT 或 WORKFLOW，首次创建同时保存用例版本", fields, "name", "targetId", "items");
    }

    static Map<String, Object> evalSource(boolean feedback) {
        var fields = evalItem();
        fields.put("changeNote", STRING);
        if (!feedback) {
            fields.put("traceId", STRING);
            return shape("指定一条已核实的运行记录", fields, "traceId");
        }
        fields.putAll(strings("projectCode", "executionId", "feedbackId"));
        fields.put("feedbackIds", STRINGS);
        fields.put("maxScore", Map.of("type", "number"));
        return shape("从目标 Workflow 执行和反馈生成用例", fields, "executionId");
    }

    static Map<String, Object> experiment() {
        var fields = strings("name", "targetType", "targetId", "idempotencyKey");
        for (String key : List.of("datasetId", "datasetVersionId", "evaluatorSuiteVersionId", "repeatCount",
                "baselineWorkflowVersionId", "candidateWorkflowVersionId", "baselineConfigVersionId", "candidateConfigVersionId")) {
            fields.put(key, INTEGER);
        }
        fields.put("variants", array(OBJECT));
        fields.put("singleVariant", BOOLEAN);
        fields.put("gateConfig", OBJECT);
        return shape("指定目标及 datasetVersionId 或 datasetId。启动实验会消耗模型额度", fields, "targetId");
    }

    static Map<String, Object> evaluator() {
        return shape("组合运行成功、确定性断言、延迟预算或模型裁判", Map.of(
                "passThreshold", Map.of("type", "number", "minimum", 0, "maximum", 1), "evaluators", array(OBJECT)));
    }
}
