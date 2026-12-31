package com.enterprise.ai.capability.catalog.httpapi;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Discovery hints can withhold an operation. They cannot override a declared write. */
public final class HttpApiImportRisk {
    public static final String REVIEW = "REVIEW_REQUIRED";
    private static final Set<String> DECLARATIONS = Set.of("READ_ONLY", "WRITE", "IDEMPOTENT_WRITE", "IRREVERSIBLE");
    private static final Pattern CAMEL = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])");
    private static final Pattern MUTATION = Pattern.compile(
            "(?i)(新增|创建|修改|更新|删除|保存|提交|审核|审批|导入|取消|重置|发布|发送|领取|绑定|解绑|停用|启用|同步|支付|扣减|核销|退款|撤销|作废|清空|执行|触发|注销|签收|"
                    + "(?<![a-z])(?:create|add|insert|update|modify|edit|delete|remove|save|submit|approve|reject|import|cancel|reset|publish|send|trigger|revoke|disable|enable|claim|pay|refund|sync|bind|unbind|purge|clear|execute|run|logout|dispatch|assign|drop|truncate)(?![a-z]))");
    private static final Pattern QUERY = Pattern.compile(
            "(?i)查询|查找|读取|列表|详情|分页|统计|获取|明细|(?<![a-z])(?:get|read|find|search|query|detail|list|page|count|lookup|fetch|summary)(?![a-z])");

    private HttpApiImportRisk() {}

    public static String classify(String method, String path, String declaration, String... hints) {
        String declared = declaration == null ? "" : declaration.trim().toUpperCase(Locale.ROOT);
        if (!declared.isEmpty()) {
            if (!DECLARATIONS.contains(declared)) return REVIEW;
            if (!"READ_ONLY".equals(declared)) return declared;
        }
        String verb = method.toUpperCase(Locale.ROOT);
        if (!"GET".equals(verb) && declared.isEmpty()) {
            return switch (verb) {
                case "HEAD", "OPTIONS", "TRACE" -> "READ_ONLY";
                case "DELETE" -> "IRREVERSIBLE";
                case "PUT" -> "IDEMPOTENT_WRITE";
                default -> "WRITE";
            };
        }
        StringBuilder source = new StringBuilder(path);
        for (String hint : hints) if (hint != null) source.append(' ').append(hint);
        String words = CAMEL.matcher(source).replaceAll(" ");
        if (MUTATION.matcher(words).find() || Set.of("DELETE", "PUT", "PATCH").contains(verb)) return REVIEW;
        if ("READ_ONLY".equals(declared) || QUERY.matcher(words).find()) return "READ_ONLY";
        return REVIEW;
    }
}
