package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPlatformEmbedPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformModelCatalogPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformProjectPagesPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformOpsReadPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformSystemStatusPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Read-only help for connected AI tools: discoverable operation and framework guides filled with this project's real
 * values ({@code reachai_guide}) and a one-call check-up of what ReachAI sees for the project
 * ({@code reachai_doctor}). Every check goes through the same owner ports and permissions as the console pages, and a
 * failing check never stops the others.
 */
@Service
@RequiredArgsConstructor
public class McpPlatformIntegrationService {

    private static final String GUIDE_SEPARATOR = "\n\n---\n\n";
    private static final String TASK_GUIDE_END = "<!-- task-guide-end -->";

    static String topicBody(String topic, String markdown) {
        int index = markdown.indexOf(GUIDE_SEPARATOR);
        return index < 0 || "platform-basics".equals(topic.trim()) ? markdown : markdown.substring(index + GUIDE_SEPARATOR.length());
    }

    /** Guide topics and the files under {@code ai-assist/guides/}. */
    public static final Map<String, String> GUIDE_TOPICS = Map.ofEntries(
            Map.entry("platform-basics", "平台操作通用规则"),
            Map.entry("automation-manage", "管理自动化任务与定时运行"),
            Map.entry("model-manage", "配置模型与测试连接"),
            Map.entry("skill-manage", "查找、导入与评审 Skill"),
            Map.entry("api-market-integrate", "为智能体或独立工作流选择已授权的市场 API"),
            Map.entry("biz-index-manage", "管理业务数据索引与重建向量"),
            Map.entry("project-onboarding", "从当前仓库接入 ReachAI"),
            Map.entry("project-workbench-onboarding", "接入业务系统（项目接入工作台）"),
            Map.entry("project-overview", "查看项目接入情况"),
            Map.entry("page-workbench", "业务页面接入任务"),
            Map.entry("document-form", "从合同或文档提取字段并填写业务表单"),
            Map.entry("workflow-draft", "创建或修改 Workflow"),
            Map.entry("agent-config", "调整智能体配置"),
            Map.entry("mcp-publication", "开放能力给员工 AI 工具"),
            Map.entry("tool-acl", "核对调用权限与申请角色批量授权"),
            Map.entry("capability-review", "核对业务方法变更与申请接纳"),
            Map.entry("input-defaults", "检查业务查询可设默认值的字段"),
            Map.entry("prompt-registry", "核对项目提示词版本、试渲染和申请变更"),
            Map.entry("usage-analysis", "分析调用、消耗和员工使用情况"),
            Map.entry("flow-evolution", "核对流程执行经验、预览 SOP 调整与比较版本效果"),
            Map.entry("knowledge-usage", "核对知识库统计、命中与引用"),
            Map.entry("knowledge-import", "导入知识库文档"),
            Map.entry("http-api-import", "整理和导入 HTTP 接口"),
            Map.entry("business-method-try", "检查并试用业务方法"),
            Map.entry("business-resources", "接入业务资源，管理模块、资源归属与跨模块引用"),
            Map.entry("business-semantics", "提取项目业务语义"),
            Map.entry("capability-retrofit", "AI 改造业务能力与汇报改造记录"),
            Map.entry("doctor-project", "业务系统接入体检"),
            Map.entry("run-diagnose", "分析失败运行"),
            Map.entry("ai-coding-task", "编程任务交接与状态恢复"),
            Map.entry("embed-vue", "Vue 3 页面接入嵌入对话"),
            Map.entry("embed-react", "React 页面接入嵌入对话"),
            Map.entry("embed-angular", "Angular 页面接入嵌入对话"),
            Map.entry("embed-script", "script 标签 / Web Component 接入嵌入对话"),
            Map.entry("sdk-java", "Java（Spring Boot 2.7 / 3）后端接入"),
            Map.entry("sdk-csharp", "C#（ASP.NET Core）后端接入"),
            Map.entry("sdk-python", "Python（FastAPI）后端接入"),
            Map.entry("sdk-node", "Node.js（Express）后端接入"),
            Map.entry("sdk-go", "Go（net/http）后端接入"),
            Map.entry("sdk-php", "PHP（原生 PHP / Laravel / ThinkPHP）后端接入"));


    private final McpPlatformProjectPagesPort projectPages;
    private final McpPlatformEmbedPort embed;
    private final McpPlatformModelCatalogPort models;
    private final McpPlatformOpsReadPort ops;
    private final McpPlatformSystemStatusPort systemStatus;
    private final ObjectMapper json;

    public ResponseEntity<?> guide(String topic, String projectCode) {
        return renderGuide(topic, projectCode, true);
    }

    // Task context already includes the gateway rules. Do not prepend them to each short checklist.
    String taskGuide(String topic, String projectCode) {
        if ("platform-basics".equals(topic)) return null;
        var guide = renderGuide(topic, projectCode, false);
        if (guide.getStatusCode().is2xxSuccessful() && guide.getBody() instanceof Map<?, ?> data
                && data.get("markdown") instanceof String text && text.length() <= 900) return text;
        return null;
    }

    private ResponseEntity<?> renderGuide(String topic, String projectCode, boolean includeBasics) {
        String key = topic == null ? "" : topic.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) {
            return ResponseEntity.ok(Map.of(
                    "topics", new java.util.TreeMap<>(GUIDE_TOPICS),
                    "nextStep", "按用户目标选择 topic，再调用本工具读取对应操作指引；不需要用户挑选或复制技术模板。"));
        }
        if (!GUIDE_TOPICS.containsKey(key)) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("message", "未知的教程，可选：" + String.join("、", GUIDE_TOPICS.keySet().stream().sorted().toList()));
            body.put("topics", GUIDE_TOPICS);
            return ResponseEntity.badRequest().body(body);
        }
        // This value is interpolated into Markdown and SDK code examples.
        if (projectCode != null && !projectCode.isBlank() && !projectCode.trim().matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")) {
            return ResponseEntity.badRequest().body(Map.of("message", "请传入有效项目编码，未指定项目时省略 projectCode。"));
        }
        String template = readGuide(key);
        if ("project-onboarding".equals(key) || "project-workbench-onboarding".equals(key)) {
            template += "\n\n" + readGuide("shared/onboarding");
        }
        // Only an explicitly authored short checklist can be embedded in a task. Never cut a safety rule mid-text.
        int boundary = template.indexOf(TASK_GUIDE_END);
        if (boundary >= 0) template = includeBasics ? template.replace(TASK_GUIDE_END, "")
                : template.substring(0, boundary).stripTrailing();
        if (includeBasics && !"platform-basics".equals(key)) template = readGuide("platform-basics") + GUIDE_SEPARATOR + template;
        String baseUrl = publicBaseUrl();
        String text = template
                .replace("{{reachaiUrl}}", baseUrl == null ? "（你连接 MCP 用的 ReachAI 地址）" : baseUrl)
                .replace("{{projectCode}}", projectCode == null || projectCode.isBlank() ? "（你的项目编码）" : projectCode.trim());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("topic", key);
        body.put("title", GUIDE_TOPICS.get(key));
        body.put("markdown", text);
        return ResponseEntity.ok(body);
    }

    public ResponseEntity<?> doctor(ConnectionIdentity identity, String projectCode) {
        var actor = identity.session();
        List<Map<String, Object>> checks = new ArrayList<>();

        JsonNode access = check(checks, "PROJECT", "项目和权限",
                () -> projectPages.read(actor, projectCode, McpPlatformProjectPagesPort.Read.ACCESS_CENTER, Map.of()),
                node -> pass("能读取项目「" + projectCode + "」的接入总览"),
                "确认项目编码正确，并且你的账号有这个项目的读取权限");

        check(checks, "SDK_INSTANCES", "业务系统 SDK 实例",
                () -> projectPages.read(actor, projectCode, McpPlatformProjectPagesPort.Read.INSTANCES, Map.of()),
                node -> {
                    List<JsonNode> rows = rows(node);
                    long online = rows.stream().filter(row -> "ONLINE".equals(row.path("status").textValue())).count();
                    if (rows.isEmpty()) return fail("还没有业务系统实例注册上来", "启动业务系统，检查 SDK 的 RegistryUrl / ProjectCode 和注册凭据（环境变量），看业务系统日志里的注册结果");
                    if (online == 0) return warn("有 " + rows.size() + " 个实例，但都不在线", "检查业务系统是否在运行，心跳地址能否从业务系统访问到 ReachAI");
                    return pass(online + " / " + rows.size() + " 个实例在线");
                }, "检查 ReachAI 注册中心服务是否正常");

        if (access != null) {
            Map<String, Object> pages = new LinkedHashMap<>();
            JsonNode summary = access.path("summary");
            pages.put("key", "PAGES");
            pages.put("label", "业务页面接入");
            if (!access.path("runtimeAvailable").asBoolean(true)) {
                pages.putAll(warn("运行服务暂不可用：" + access.path("runtimeMessage").asText(""), "检查 Runtime 服务状态"));
            } else if (summary.isMissingNode() || summary.path("discoveredCount").asInt(0) == 0) {
                pages.putAll(warn("还没有登记业务页面", "用 reachai_guide 读取 page-workbench 指南，或在「业务资源管理 → 页面管理」核对页面"));
            } else {
                pages.putAll(pass("已登记 " + summary.path("discoveredCount").asInt() + " 个页面。单页任务已完成 "
                        + summary.path("completedCount").asInt() + " 个，进行中 " + summary.path("activeCount").asInt()
                        + " 个。按模块接入的页面请用 reachai_onboarding_checkpoint 核对。"));
            }
            checks.add(pages);
        }

        check(checks, "EMBED_POLICY", "嵌入对话接入策略",
                () -> embed.read(actor, McpPlatformEmbedPort.Read.CREDENTIAL_POLICIES, Map.of("projectCode", projectCode, "limit", 100)),
                node -> {
                    List<JsonNode> rows = rows(node);
                    List<String> origins = new ArrayList<>();
                    long active = 0;
                    for (JsonNode row : rows) {
                        if (!projectCode.equals(row.path("projectCode").textValue())) throw new IllegalArgumentException();
                        if (!"ACTIVE".equals(row.path("status").textValue())) continue;
                        active++;
                        JsonNode encoded = row.get("allowedOriginsJson");
                        if (encoded == null || encoded.isNull()) continue;
                        if (!encoded.isTextual()) throw new IllegalArgumentException();
                        try {
                            for (JsonNode origin : rows(json.readTree(encoded.textValue()))) {
                                if (!origin.isTextual() || origin.textValue().isBlank()) throw new IllegalArgumentException();
                                if (origins.size() < 10) origins.add(origin.textValue());
                            }
                        } catch (IOException invalid) {
                            throw new IllegalArgumentException("invalid allowed origins", invalid);
                        }
                    }
                    if (rows.isEmpty()) return warn("没有嵌入接入策略，业务页面还打不开对话", "在「Agent → 嵌入」核对业务系统、来源白名单和智能体授权");
                    Map<String, Object> result = active == 0
                            ? warn("有 " + rows.size() + " 条策略，但没有启用的", "启用一条嵌入接入策略")
                            : pass(active + " 条启用中");
                    if (!origins.isEmpty()) result.put("allowedOrigins", origins);
                    return result;
                }, "确认你有查看嵌入接入的权限");

        check(checks, "MODEL", "可用的对话模型",
                () -> models.list(actor, projectCode, "LLM", null, false, 0, 50),
                node -> {
                    var projectModels = modelItems(node);
                    long active = countActiveModels(projectModels);
                    if (active > 0) return pass(active + " 个对话模型可用");
                    if (!actor.hasGlobalPermission(PlatformPermissions.MODEL_READ)) {
                        return warn("当前项目未查到可用的专属对话模型，当前账号无法核对全局模型",
                                "使用业务账号实测助手，或请管理员核对可用的全局模型和助手的模型设置");
                    }
                    if (node.path("total").longValue() > projectModels.size()) {
                        return warn("当前页没有可用的项目对话模型", "在模型中心继续核对其余模型及助手配置");
                    }
                    try {
                        ResponseEntity<?> response = models.list(actor, null, "LLM", null, false, 0, 50);
                        if (response != null && response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                            JsonNode global = json.valueToTree(response.getBody());
                            List<JsonNode> items = modelItems(global);
                            long count = countActiveModels(items.stream()
                                    .filter(row -> row.path("projectCode").asText("").isBlank()).toList());
                            if (count > 0) return pass(count + " 个全局对话模型可用");
                            if (global.path("total").asLong() <= items.size()) {
                                return fail("项目和全局目录均未发现可用的对话模型", "在模型中心核对对话模型的配置和启用状态");
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // Failure to inspect the global catalog does not establish model absence.
                    }
                    return warn("未能完整核对全局对话模型", "请管理员核对模型服务和助手配置");
                }, "确认你有查看模型的权限");

        check(checks, "EMPLOYEE_MCP", "开放给员工 AI 工具的能力",
                () -> ops.read(actor, McpPlatformOpsReadPort.Read.EMPLOYEE_ACCESS_BY_PROJECT, null, Map.of("projectCode", projectCode)),
                node -> {
                    if (!projectCode.equals(node.path("projectCode").asText()) || !node.path("found").asBoolean()) {
                        return warn("本项目尚未绑定员工 MCP 服务", "在业务资源管理的接入批次中确认开放，或用 mcp-publication 指南核对「MCP 开放」中的员工接入设置");
                    }
                    if (!node.path("enabled").asBoolean() || !"PUBLISHED".equals(node.path("publicationState").asText())) {
                        return warn("本项目的员工 MCP 尚未启用或发布", "核对绑定版本的发布状态和员工使用开关");
                    }
                    int total = node.path("toolCount").asInt();
                    int hidden = node.path("hiddenToolCount").asInt();
                    if (total <= hidden || hidden < 0) return warn("本项目没有可见的员工工具", "核对发布条目和工具的风险契约");
                    String message = "本项目已开放 " + (total - hidden) + " 个工具，实际可用范围取决于员工权限";
                    if (hidden > 0) return warn(message + "，另有 " + hidden + " 个工具隐藏", "补齐风险契约后重新发布");
                    return pass(message);
                }, "需要 MCP 开放的查看权限，没有也不影响业务系统本身的接入");

        check(checks, "SERVICES", "ReachAI 各服务",
                () -> systemStatus.read(actor, McpPlatformSystemStatusPort.Read.SERVICES_HEALTH),
                node -> {
                    List<String> down = new ArrayList<>();
                    JsonNode services = node.path("services");
                    for (String key : List.of("runtime", "capability", "model", "knowledge")) {
                        if (!"UP".equals(services.path(key).path("status").textValue())) down.add(key);
                    }
                    if (down.isEmpty() && !"UP".equals(node.path("status").textValue())) {
                        return fail("服务状态不一致", "请管理员检查服务体检结果");
                    }
                    return down.isEmpty() ? pass("各服务正常") : fail("这些服务不正常：" + String.join("、", down), "请管理员检查服务器上对应服务的日志");
                }, "检查 ReachAI 服务状态");

        long failed = checks.stream().filter(item -> "FAIL".equals(item.get("status"))).count();
        long warned = checks.stream().filter(item -> "WARN".equals(item.get("status"))).count();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("projectCode", projectCode);
        body.put("summary", failed > 0 ? failed + " 项有问题，" + warned + " 项需要注意"
                : warned > 0 ? "没有阻断问题，" + warned + " 项需要注意" : "全部正常");
        body.put("checks", checks);
        body.put("localChecks", localChecks(projectCode));
        return ResponseEntity.ok(body);
    }

    /** What the coding agent should check inside the business repository; ReachAI cannot see those files. */
    private static List<Map<String, String>> localChecks(String projectCode) {
        return List.of(
                Map.of("key", "SDK_DEPENDENCY", "how", "在业务仓库里确认已引入 ReachAI SDK（Java: reachai-spring-boot2-starter；C#: ReachAI.AspNetCore；Python: reachai-fastapi；Node: @reachai/node-sdk；Go: reachai-go；PHP: reachai/php-sdk），版本与接入清单一致"),
                Map.of("key", "SDK_CONFIG", "how", "确认 SDK 配置里的项目编码是「" + projectCode + "」，平台地址是你连接 MCP 用的 ReachAI 地址，BaseUrl 是 ReachAI 能访问到的业务系统地址"),
                Map.of("key", "SECRETS", "how", "确认注册凭据、AppSecret 只来自环境变量或密钥管理器（只检查是否存在，不要打印值），没有写进代码、配置文件或前端"),
                Map.of("key", "EMBED_TOKEN", "how", "确认业务后端提供嵌入换票接口（各语言 SDK 统一默认 /reachai/embed/token），并处在业务登录保护之下"),
                Map.of("key", "EMBED_FRONTEND", "how", "确认前端已安装 @reachai/embed-chat 并在登录后的主框架里挂载一次，tokenProvider 调用上面的换票接口"),
                Map.of("key", "STATIC_DOCTOR", "how", "如已下载 reachai-onboarding Skill，可运行 node scripts/reachai-doctor.mjs --mode static --business-root <业务仓库> 做一次静态检查"));
    }

    private JsonNode check(List<Map<String, Object>> checks, String key, String label, Supplier<ResponseEntity<?>> call,
                           java.util.function.Function<JsonNode, Map<String, Object>> judge, String fixWhenUnavailable) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("label", label);
        JsonNode node = null;
        try {
            ResponseEntity<?> response = call.get();
            int status = response == null ? 502 : response.getStatusCode().value();
            if (status == 403) {
                item.putAll(warn("没有权限查看", fixWhenUnavailable));
            } else if (status == 404) {
                item.putAll(fail("找不到", fixWhenUnavailable));
            } else if (status < 200 || status >= 300) {
                item.putAll(fail("查询失败（HTTP " + status + "）", fixWhenUnavailable));
            } else {
                node = json.valueToTree(response.getBody());
                if (node.isNull()) throw new IllegalArgumentException();
                item.putAll(judge.apply(node));
            }
        } catch (RuntimeException failure) {
            String status = failure instanceof org.springframework.web.server.ResponseStatusException rse
                    ? String.valueOf(rse.getStatusCode().value()) : null;
            item.putAll("403".equals(status) ? warn("没有权限查看", fixWhenUnavailable)
                    : fail("查询失败" + (status == null ? "" : "（HTTP " + status + "）"), fixWhenUnavailable));
            node = null;
        }
        checks.add(item);
        return node;
    }

    private static List<JsonNode> rows(JsonNode node) {
        if (node == null || !node.isArray()) throw new IllegalArgumentException("expected a list");
        List<JsonNode> result = new ArrayList<>();
        node.forEach(result::add);
        return result;
    }

    private static List<JsonNode> modelItems(JsonNode page) {
        var items = rows(page.get("items"));
        JsonNode total = page.path("total");
        if (!total.isIntegralNumber() || !total.canConvertToLong() || total.longValue() < items.size()) {
            throw new IllegalArgumentException("invalid model page");
        }
        return items;
    }

    private static long countActiveModels(List<JsonNode> rows) {
        return rows.stream().filter(row -> "ACTIVE".equals(row.path("status").textValue())).count();
    }

    private static Map<String, Object> pass(String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "PASS");
        result.put("message", message);
        return result;
    }

    private static Map<String, Object> warn(String message, String fix) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "WARN");
        result.put("message", message);
        result.put("fix", fix);
        return result;
    }

    private static Map<String, Object> fail(String message, String fix) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "FAIL");
        result.put("message", message);
        result.put("fix", fix);
        return result;
    }

    private static String readGuide(String key) {
        ClassPathResource resource = new ClassPathResource("ai-assist/guides/" + key + ".md");
        try (InputStream input = resource.getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException missing) {
            throw new IllegalStateException("guide is missing: " + key, missing);
        }
    }

    /** The address people reach ReachAI on, honouring the reverse proxy's forwarded headers. */
    static String publicBaseUrl() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return null;
        HttpServletRequest request = attributes.getRequest();
        String scheme = first(request.getHeader("X-Forwarded-Proto"));
        if (scheme == null) scheme = request.getScheme();
        String host = first(request.getHeader("X-Forwarded-Host"));
        if (host == null) {
            host = request.getServerName();
            int port = request.getServerPort();
            boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
            if (port > 0 && !defaultPort) host = host + ":" + port;
        }
        if (scheme == null || !(scheme.equals("http") || scheme.equals("https"))
                || host == null || !host.matches("[A-Za-z0-9.\\-]+(:[0-9]{1,5})?")) {
            return null;
        }
        return scheme + "://" + host;
    }

    private static String first(String header) {
        if (header == null || header.isBlank()) return null;
        String value = header.split(",")[0].trim().toLowerCase(Locale.ROOT);
        return value.isEmpty() ? null : value;
    }
}
