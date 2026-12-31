package com.enterprise.ai.control.aiassist;

import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.ArtifactApplyResult;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.ArtifactEnvelope;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.ReadinessItem;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskContract;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskDescriptor;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.TaskRequiredResource;
import com.enterprise.ai.control.aicoding.domain.AiCodingTaskModels.VerificationGuideItem;
import com.enterprise.ai.control.aicoding.domain.AiCodingDeliveryEvidence.BrowserVerification;
import com.enterprise.ai.control.aicoding.domain.AiCodingDeliveryEvidence.ReportedCheck;
import com.enterprise.ai.control.aicoding.provider.AiCodingContractResourceLoader;
import com.enterprise.ai.control.aicoding.provider.AiCodingTaskKindProvider;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.platform.PlatformEmbedE2eEvidenceService;
import com.enterprise.ai.control.platform.PlatformEmbedE2eEvidenceService.EmbedConversationEvidence;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class ProjectOnboardingTaskProvider implements AiCodingTaskKindProvider {

    public static final String TASK_KIND = "PROJECT_ONBOARDING";
    public static final String CONTRACT_KEY = "reachai.project-onboarding-report";
    public static final String CONTRACT_VERSION = "v1";

    private static final List<String> STEP_KEYS = List.of(
            "PROJECT",
            "STARTER",
            "GATEWAY",
            "EMBED_TOKEN",
            "FINAL_CHECK");
    private static final Set<String> FINAL_STEP_STATUSES = Set.of(
            "PASS",
            "WARN",
            "FAIL",
            "SKIPPED");

    private final CapabilityProjectOnboardingClient capabilityClient;
    private final PlatformEmbedE2eEvidenceService embedE2eEvidenceService;
    private final ObjectMapper objectMapper;
    private final TaskContract contract;

    public ProjectOnboardingTaskProvider(
            CapabilityProjectOnboardingClient capabilityClient,
            PlatformEmbedE2eEvidenceService embedE2eEvidenceService,
            ObjectMapper objectMapper,
            AiCodingContractResourceLoader resourceLoader) {
        this.capabilityClient = capabilityClient;
        this.embedE2eEvidenceService = embedE2eEvidenceService;
        this.objectMapper = objectMapper;
        this.contract = new TaskContract(
                "PROJECT_ONBOARDING",
                TASK_KIND,
                "READ_WRITE",
                "PROJECT",
                CONTRACT_KEY,
                CONTRACT_VERSION,
                resourceLoader.load("project-onboarding-report-v1.schema.json"),
                resourceLoader.load("project-onboarding-report-v1.example.json"));
    }

    @Override
    public String kind() {
        return TASK_KIND;
    }

    @Override
    public TaskContract contract() {
        return contract;
    }

    @Override
    public JsonNode buildContext(TaskDescriptor task) {
        Map<String, Object> source = capabilityClient.getOnboardingProjectById(
                task.projectId());
        ObjectNode root = objectMapper.createObjectNode();
        root.put("schema", "reachai.ai-coding.project-onboarding-context.v1");
        root.set("project", safeProject(source, task));
        root.put("sdkLanguage", sdkLanguage(task, Map.of()));

        applySystemScope(root, task);
        return root;
    }

    private void applySystemScope(ObjectNode root, TaskDescriptor task) {
        boolean embed = selectedEmbedding(task);
        ObjectNode scope = root.putObject("scope");
        scope.put("embedChat", embed);
        scope.put("accessMode", "READ_WRITE");
        scope.putArray("includedRules")
                .add("Modify only the current business repository and its explicit gateway/frontend modules.")
                .add("Add ReachAI project dependencies and configuration visibly in normal project files.")
                .add("Use the supplied contracts instead of inventing endpoints or response shapes.");
        scope.putArray("excludedRules")
                .add("Do not scan or modify unrelated repositories or modules.")
                .add("Do not inventory or register business resources, synchronize capabilities, update semantics or publish tools as part of this task.")
                .add("Do not install ReachAI Runner, resident processes, global npm packages or system software.")
                .add("Do not print, persist or return credentials or claim codes.")
                .add("Do not claim runtime or E2E success without observed evidence.");
        scope.putArray("requiredChecks")
                .add("Run focused backend/frontend tests for every changed module.")
                .add("Start or restart the business service and verify ReachAI instance heartbeat.")
                .add(embed ? "Verify a real authorized conversation through the business login, token broker and embedded chat. Confirm the entry and reply on the business page."
                        : "Skip the optional embed step. Verify SDK registration and heartbeat without provisioning an assistant.")
                .add("If browser verification is performed, report its exact URL, scenarios, screenshot path and observed result.")
                .add("Submit exactly one final project-onboarding artifact through this task.");

        ArrayNode steps = root.putArray("canonicalSteps");
        addStep(steps, "PROJECT", "项目识别",
                "Confirm repository modules, projectCode, environment and existing ReachAI integration.");
        addStep(steps, "STARTER", "后端 SDK",
                "Add the ReachAI SDK appropriate to the business language and declare registration configuration.");
        addStep(steps, "GATEWAY", "网关路由",
                "Check the gateway and registry routes. When embedding, keep business JWT and embed auth separate.");
        addStep(steps, "EMBED_TOKEN", "前端 Embed Token",
                embed ? "Broker short-lived embed tokens behind business login and integrate the browser package."
                        : "Report SKIPPED. Embedded chat was not selected.");
        addStep(steps, "FINAL_CHECK", "基础接入验收",
                embed ? "Verify heartbeat and authorized conversation E2E in the business page."
                        : "Verify backend tests, SDK registration and heartbeat.");

        root.set(
                "sdkArtifacts",
                objectMapper.valueToTree(ControlAiAssistProjectController.sdkArtifacts()));
        var checklist = ControlAiAssistProjectController.gatewayChecklist().stream()
                .filter(item -> embed || "registry-callback-route".equals(item.id())).toList();
        root.set("gatewayChecklist", objectMapper.valueToTree(checklist));
        var shapes = ControlAiAssistProjectController.responseShapes();
        var responses = root.putObject("responseShapes");
        responses.set("sdkAccessCheck", objectMapper.valueToTree(shapes.get("sdkAccessCheck")));
        if (embed) responses.set("embed", objectMapper.valueToTree(shapes.get("embed")));

        ObjectNode implementation = root.putObject("implementationGuidance");
        implementation.put("objective", embed
                ? "Verify SDK registration, business identity and authorized embedded chat."
                : "Verify SDK registration and heartbeat.");
        String selectedLanguage = sdkLanguage(task, Map.of());
        String secretName = switch (selectedLanguage) {
            case "java" -> "REACHAI_REGISTRY_APP_SECRET";
            case "csharp" -> "ReachAI__AppSecret";
            case "python", "node", "go", "php" -> "REACHAI_APP_SECRET";
            default -> null;
        };
        implementation.put("secretEnvironmentVariable", secretName);
        if (!"java".equals(selectedLanguage)) {
            implementation.putNull("secretSetupCommandTemplate");
        } else {
            implementation.put("secretSetupCommandTemplate",
                    "powershell -NoProfile -ExecutionPolicy Bypass -File "
                            + "\"{skillExtractDir}/reachai-onboarding/scripts/"
                            + "set-reachai-registry-secret.ps1\" -Target User");
        }
        implementation.put("acceptanceBoundary", "A report does not prove readiness. Platform checks and user acceptance close the task.");
        if (!embed) return;
        implementation.put("embedProxyPath", "/api/reachai/embed/**");
        implementation.put(
                "embedTokenExchangeClient",
                "Use the business-language SDK's token broker/client (Java: com.enterprise.ai.reach.spring.ReachAiEmbedTokenClient; C#: the ASP.NET Core ReachAI SDK; Python: the FastAPI ReachAI SDK; Node: the Express ReachAI SDK; Go: the net/http ReachAI SDK; PHP: the ReachAI PHP SDK for native PHP/Laravel/ThinkPHP). "
                        + "The business broker only resolves its authenticated user and forwards the SDK-owned page identity; "
                        + "do not reimplement ReachAI signing or wrapped response parsing.");
        implementation.put(
                "projectCopilotKeySlug",
                ControlProjectAgentProvisioningService.pageCopilotKeySlug(
                        task.projectCode(),
                        task.projectId()));
        implementation.put(
                "projectCopilotProvisioning",
                "ReachAI control plane owns idempotent Agent/Supervisor provisioning. Use the supplied key slug in business browser configuration; do not request or embed a project-level AI Coding key.");
        ObjectNode pageIdentity = implementation.putObject(
                "embedPageIdentityContract");
        pageIdentity.put(
                "source",
                "@reachai/embed-chat tokenProvider context");
        pageIdentity.putArray("requiredFields")
                .add("pageKey")
                .add("pageInstanceId")
                .add("route")
                .add("origin");
        pageIdentity.put(
                "forwardingRule",
                "Forward tokenProvider context fields unchanged through the business token broker to ReachAI token exchange.");
        pageIdentity.put(
                "fallbackRule",
                "Never generate a replacement pageInstanceId in the browser token provider, business broker or platform client.");
        ObjectNode deliveryEvidence = implementation.putObject(
                "deliveryEvidencePolicy");
        deliveryEvidence.put(
                "browserNotRun",
                "Set browserVerification to null when a real browser was not exercised.");
        deliveryEvidence.put(
                "browserAcceptancePrerequisite",
                "Use an existing authorized business-system test session or account supplied outside ReachAI. "
                        + "If it is unavailable, do not request credentials in task artifacts or fabricate evidence; "
                        + "set browserVerification to null and report NOT RUN.");
        deliveryEvidence.put(
                "browserRun",
                "When browserVerification is present, include the exact business URL, at least one scenario, at least one screenshot path and the visible observed result.");
        deliveryEvidence.put(
                "authority",
                "Reported tests and browser evidence are review material only; platform readiness and user acceptance remain authoritative.");
    }

    private static boolean selectedEmbedding(TaskDescriptor task) {
        if (task.targets() != null) {
            for (var target : task.targets()) {
                if (target != null && target.snapshot() != null && target.snapshot().has("embedChat")) {
                    JsonNode selection = target.snapshot().get("embedChat");
                    if (!selection.isBoolean()) throw new IllegalArgumentException("embedChat must be a boolean");
                    return selection.booleanValue();
                }
            }
        }
        return false;
    }

    private static boolean embedRequested(TaskDescriptor task) {
        return checkedEmbedding(task, task.contextSnapshot());
    }

    private static boolean checkedEmbedding(TaskDescriptor task, JsonNode context) {
        JsonNode selection = context == null ? null : context.at("/scope/embedChat");
        if (selection == null || !selection.isBoolean() || selection.booleanValue() != selectedEmbedding(task)) {
            throw new IllegalArgumentException("接入任务范围缺失或与接入目标不一致，请重新创建任务");
        }
        return selection.booleanValue();
    }

    @Override
    public JsonNode materializeContext(
            TaskDescriptor task,
            JsonNode contextSnapshot,
            String publicBaseUrl) {
        checkedEmbedding(task, contextSnapshot);
        ObjectNode root = ((ObjectNode) contextSnapshot).deepCopy();
        root.set(
                "sdkArtifacts",
                objectMapper.valueToTree(
                        ControlAiAssistProjectController.sdkArtifacts(
                                publicBaseUrl)));
        ObjectNode implementation = root.withObject("/implementationGuidance");
        String platformRoot = publicBaseUrl == null
                ? ""
                : publicBaseUrl.replaceAll("/+$", "");
        implementation.put("platformBaseUrl", platformRoot);
        implementation.put(
                "skillPackageUrl",
                platformRoot
                        + "/api/ai-assist/skills/reachai-onboarding/latest.zip");
        return root;
    }

    @Override
    public List<ReadinessItem> readiness(TaskDescriptor task) {
        ControlAiAssistProjectController.SdkAccessCheckResponse check =
                currentCheck(task);
        return check.readiness().stream()
                .map(item -> new ReadinessItem(
                        item.key(),
                        item.label(),
                        item.status(),
                        item.message(),
                        "E2E_READY".equals(item.key())
                                ? objectMapper.valueToTree(Map.of("scope", "TASK_WINDOW"))
                                : objectMapper.valueToTree(item.evidence())))
                .toList();
    }

    @Override
    public List<String> acceptanceReadinessKeys(TaskDescriptor task) {
        return embedRequested(task)
                ? List.of("CODE_READY", "RUNTIME_READY", "E2E_READY")
                : List.of("CODE_READY", "RUNTIME_READY");
    }

    @Override
    public List<TaskRequiredResource> requiredResources(
            TaskDescriptor task,
            String publicBaseUrl) {
        String platformRoot = publicBaseUrl == null
                ? ""
                : publicBaseUrl.replaceAll("/+$", "");
        return List.of(new TaskRequiredResource(
                "reachai-onboarding-skill",
                "ReachAI SDK 接入 Skill",
                "SKILL_ZIP",
                platformRoot + "/api/ai-assist/skills/reachai-onboarding/latest.zip",
                "reachai-onboarding/SKILL.md",
                "包含 SDK 安装、网关认证边界、Embed Token Broker、浏览器验收和 doctor 用法。",
                true));
    }

    @Override
    public List<VerificationGuideItem> verificationGuide(TaskDescriptor task) {
        if (!embedRequested(task)) return List.of();
        return List.of(
                new VerificationGuideItem(
                        "EMBED_CONVERSATION_E2E",
                        "OBSERVATION",
                        "授权 Embed 会话观察",
                        "使用已有授权的业务测试会话打开真实业务页，或让 reachai-doctor 使用业务方提供的测试 Authorization/Cookie，确认 Token Broker、代理、会话、用户消息和助手回复；ReachAI 不签发或伪造业务登录态。",
                        null,
                        null,
                        List.of("业务系统提供授权浏览器会话或最小权限测试 Authorization/Cookie", "SDK 与网关已部署到目标环境"),
                        List.of("E2E_READY"),
                        "平台在当前任务启动后观察到授权 Session、用户消息和助手回复；doctor PASS 不替代最终页面可见性验收。",
                        "Control 服务端 Embed session/message/reply 记录；不采信客户端自报布尔值或 Mock 登录"),
                new VerificationGuideItem(
                        "E2E_READY",
                        "READINESS_GATE",
                        "授权 Embed 协议闭环",
                        "这是由真实业务授权支撑的平台观察门禁，不是可直接 POST 的 verification key；最终页面体验仍由用户验收。",
                        null,
                        null,
                        List.of("EMBED_CONVERSATION_E2E 已被平台观察到"),
                        List.of("E2E_READY"),
                        "readiness.status=PASS；否则保留 RESULT_APPLIED 并等待重新验证。",
                        "当前任务启动后的平台观察事实"));
    }

    @Override
    public ArtifactApplyResult applyArtifact(
            TaskDescriptor task,
            ArtifactEnvelope artifact) {
        ProjectOnboardingReport report;
        try {
            report = objectMapper.treeToValue(
                    artifact.content(),
                    ProjectOnboardingReport.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException(
                    "Project-onboarding artifact does not match "
                            + CONTRACT_KEY + "/" + CONTRACT_VERSION,
                    ex);
        }
        validate(report);

        ControlAiAssistProjectController.SdkAccessCheckResponse platformCheck =
                currentCheck(task);
        ObjectNode result = objectMapper.createObjectNode();
        result.set("codingReport", artifact.content());
        ObjectNode platform = objectMapper.valueToTree(platformCheck);
        platform.put("checkedAt", LocalDateTime.now().toString());
        result.set("platformCheck", platform);
        return ArtifactApplyResult.acceptanceRequired(
                "基础接入报告已保留，请核对平台检查和本次选择的接入范围",
                result);
    }

    private void validate(ProjectOnboardingReport report) {
        if (report == null) {
            throw new IllegalArgumentException(
                    "project-onboarding report is required");
        }
        if (!"reachai.project-onboarding-report.v1".equals(report.schema())) {
            throw new IllegalArgumentException(
                    "schema must be reachai.project-onboarding-report.v1");
        }
        if (!StringUtils.hasText(report.summary())) {
            throw new IllegalArgumentException("summary is required");
        }
        List<ProjectOnboardingStep> steps =
                report.steps() == null ? List.of() : report.steps();
        if (steps.size() != STEP_KEYS.size()) {
            throw new IllegalArgumentException(
                    "steps must contain the five system onboarding steps");
        }
        Set<String> seen = new HashSet<>();
        for (ProjectOnboardingStep step : steps) {
            if (step == null || !StringUtils.hasText(step.stepKey())) {
                throw new IllegalArgumentException("steps[].stepKey is required");
            }
            String key = step.stepKey().trim().toUpperCase();
            if (!STEP_KEYS.contains(key) || !seen.add(key)) {
                throw new IllegalArgumentException(
                        "invalid or duplicate onboarding step: " + key);
            }
            String status = step.status() == null
                    ? ""
                    : step.status().trim().toUpperCase();
            if (!FINAL_STEP_STATUSES.contains(status)) {
                throw new IllegalArgumentException(
                        "step " + key + " status must be PASS, WARN, FAIL or SKIPPED");
            }
            if (!StringUtils.hasText(step.message())) {
                throw new IllegalArgumentException(
                        "step " + key + " message is required");
            }
        }
    }

    private ControlAiAssistProjectController.SdkAccessCheckResponse currentCheck(
            TaskDescriptor task) {
        Map<String, Object> project =
                capabilityClient.getOnboardingProjectById(task.projectId());
        Map<String, Object> facts =
                capabilityClient.getReadinessFacts(task.projectId());
        LocalDateTime observedAfter = task.startedAt() == null
                ? task.createdAt()
                : task.startedAt();
        String sdkLanguage = sdkLanguage(task, facts);
        facts = factsForLanguage(sdkLanguage, facts);
        boolean embed = embedRequested(task);
        EmbedConversationEvidence e2eEvidence = embed
                ? conversationEvidence(task, observedAfter, sdkLanguage, facts)
                : EmbedConversationEvidence.pending("本次未选择嵌入助手。");
        boolean backendArtifactAvailable = switch (sdkLanguage) {
            case "csharp" -> ControlDotnetSdkArtifactSupport.integritySha256() != null;
            case "python" -> ControlPythonSdkArtifactSupport.integritySha256() != null;
            case "node" -> ControlNodeSdkArtifactSupport.integritySha256() != null;
            case "go" -> ControlGoSdkArtifactSupport.integritySha256() != null;
            case "php" -> ControlPhpSdkArtifactSupport.integritySha256() != null;
            case "java" -> ControlJavaSdkArtifactSupport.integritySha256(
                    ControlJavaSdkArtifactSupport.CAPABILITY_SDK, "jar") != null
                    && ControlJavaSdkArtifactSupport.integritySha256(
                    ControlJavaSdkArtifactSupport.SPRING_BOOT2_STARTER, "jar") != null;
            default -> false;
        };
        boolean artifactAvailable = backendArtifactAvailable && (!embed || ControlEmbedChatArtifactSupport.integritySha256() != null);
        var check = ControlSdkAccessReadinessCalculator.calculate(
                project == null ? Map.of() : project, facts, artifactAvailable,
                embed && artifactAvailable ? ControlEmbedChatArtifactSupport.downloadUrl("") : null, e2eEvidence);
        var keys = acceptanceReadinessKeys(task);
        var readiness = check.readiness().stream().filter(item -> keys.contains(item.key())).toList();
        String status = "PASS".equals(check.overallStatus()) && embed && !e2eEvidence.passed() ? "WARN" : check.overallStatus();
        return new ControlAiAssistProjectController.SdkAccessCheckResponse(
                check.projectId(), check.projectCode(), status, readiness,
                check.checks().stream().filter(item -> !"SDK_SYNC_CALLBACK".equals(item.key())
                        && (embed || !"EMBED_CONVERSATION_E2E".equals(item.key()))).toList());
    }

    EmbedConversationEvidence conversationEvidence(TaskDescriptor task, LocalDateTime observedAfter,
                                                    String language, Map<String, Object> facts) {
        if ("java".equals(language) || "csharp".equals(language)) {
            return embedE2eEvidenceService.latestSuccessfulConversation(task.projectCode(), observedAfter);
        }
        if (!Set.of("python", "node", "go", "php").contains(language)
                || !task.projectCode().equals(facts.get("projectCode"))
                || !String.valueOf(task.projectId()).equals(String.valueOf(facts.get("projectId")))
                || !hasUniqueOnlineInstance(language, facts)) {
            return EmbedConversationEvidence.pending("请核对当前项目唯一在线的同语言 SDK 实例，并在该实例完成签名换票和授权对话。");
        }
        return embedE2eEvidenceService.latestSuccessfulSdkConversation(
                task.projectCode(), observedAfter, language, (String) facts.get("latestInstanceId"));
    }

    // Several instances can share a callback destination. Only Capability counts online instances.
    private static boolean hasUniqueOnlineInstance(String language, Map<String, Object> facts) {
        return facts.get("onlineInstanceCount") instanceof Number count
                && count.doubleValue() == 1 && Boolean.TRUE.equals(facts.get("instanceExists"))
                && Boolean.TRUE.equals(facts.get("online")) && "ONLINE".equals(facts.get("latestInstanceStatus"))
                && language.equalsIgnoreCase(String.valueOf(facts.get("sdkLanguage")))
                && facts.get("latestInstanceId") instanceof String id && StringUtils.hasText(id);
    }

    static Map<String, Object> factsForLanguage(String language, Map<String, Object> facts) {
        boolean matches = facts != null && facts.get("sdkLanguage") instanceof String reported
                && !"unknown".equals(language) && normalizeSdkLanguage(reported).equals(language);
        if (matches && ("java".equals(language) || "csharp".equals(language))) return facts;
        Map<String, Object> scoped = new java.util.LinkedHashMap<>(facts == null ? Map.of() : facts);
        if (!matches) {
            scoped.put("instanceExists", false);
            scoped.put("online", false);
            scoped.remove("lastHeartbeatAt");
        }
        if (hasInstanceCallback(language, scoped)) return scoped;
        scoped.put("sdkCallbackStatus", "WARN");
        scoped.put("sdkCallbackMessage", "尚未核实当前 " + language + " 实例的签名回调与能力快照，请确认在线实例后重新执行 SDK 同步。");
        scoped.remove("sdkCallbackEvidence");
        scoped.remove("sdkCallbackVerifiedAt");
        scoped.remove("sdkCallbackInstanceId");
        scoped.remove("sdkCallbackLanguage");
        scoped.remove("sdkCallbackSnapshotSyncId");
        return scoped;
    }

    /** Only Capability can associate a platform-initiated callback with its observed source snapshot. */
    static boolean hasInstanceCallback(String language, Map<String, Object> facts) {
        return facts != null && StringUtils.hasText(language)
                && Boolean.TRUE.equals(facts.get("instanceExists")) && Boolean.TRUE.equals(facts.get("online"))
                && "ONLINE".equals(facts.get("latestInstanceStatus"))
                && facts.get("instanceCount") instanceof Number count && count.doubleValue() == 1
                && facts.get("sdkLanguage") instanceof String current && language.equalsIgnoreCase(current)
                && facts.get("sdkCallbackLanguage") instanceof String observed && language.equalsIgnoreCase(observed)
                && facts.get("latestInstanceId") instanceof String id && StringUtils.hasText(id)
                && id.equals(facts.get("sdkCallbackInstanceId")) && "PASS".equals(facts.get("sdkCallbackStatus"))
                && facts.get("sdkCallbackSnapshotSyncId") instanceof String syncId && StringUtils.hasText(syncId)
                && facts.get("sdkCallbackEvidence") instanceof String target && StringUtils.hasText(target)
                && facts.get("sdkCallbackVerifiedAt") instanceof String verified && StringUtils.hasText(verified);
    }

    /** A user-selected target hint takes precedence over an SDK-reported instance hint. */
    static String sdkLanguage(TaskDescriptor task, Map<String, Object> facts) {
        if (task != null && task.targets() != null) {
            for (var target : task.targets()) {
                if (target != null && target.snapshot() != null && target.snapshot().path("sdkLanguage").isTextual()) {
                    return normalizeSdkLanguage(target.snapshot().path("sdkLanguage").asText());
                }
            }
        }
        Object hint = facts == null ? null : facts.get("sdkLanguage");
        return hint instanceof String value ? normalizeSdkLanguage(value) : "unknown";
    }

    private static String normalizeSdkLanguage(String language) {
        if ("java".equalsIgnoreCase(language.trim())) return "java";
        if ("csharp".equalsIgnoreCase(language.trim())) return "csharp";
        if ("python".equalsIgnoreCase(language.trim())) return "python";
        if ("node".equalsIgnoreCase(language.trim())) return "node";
        if ("go".equalsIgnoreCase(language.trim())) return "go";
        if ("php".equalsIgnoreCase(language.trim())) return "php";
        return "unknown";
    }

    private ObjectNode safeProject(
            Map<String, Object> source,
            TaskDescriptor task) {
        Map<String, Object> project = source == null ? Map.of() : source;
        ObjectNode safe = objectMapper.createObjectNode();
        safe.put("id", task.projectId());
        safe.put("projectCode", task.projectCode());
        copyText(project, safe, "name");
        copyText(project, safe, "projectKind");
        copyText(project, safe, "environment");
        copyText(project, safe, "baseUrl");
        copyText(project, safe, "contextPath");
        copyText(project, safe, "registryAppKey");
        safe.put(
                "registryCredentialConfigured",
                booleanValue(project.get("registryCredentialConfigured")));
        JsonNode access = objectMapper.valueToTree(project.get("aiCodingAccess"));
        ObjectNode aiCoding = safe.putObject("aiCodingAccess");
        aiCoding.put(
                "enabled",
                access != null
                        && access.isObject()
                        && access.path("enabled").asBoolean(false));
        return safe;
    }

    private static void addStep(
            ArrayNode steps,
            String stepKey,
            String title,
            String outcome) {
        ObjectNode step = steps.addObject();
        step.put("stepKey", stepKey);
        step.put("title", title);
        step.put("expectedOutcome", outcome);
    }

    private static void copyText(
            Map<String, Object> source,
            ObjectNode target,
            String field) {
        Object value = source.get(field);
        if (value != null && StringUtils.hasText(String.valueOf(value))) {
            target.put(field, String.valueOf(value));
        }
    }

    private static boolean booleanValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
    }

    private record ProjectOnboardingReport(
            String schema,
            String summary,
            List<ProjectOnboardingStep> steps,
            List<ReportedCheck> tests,
            BrowserVerification browserVerification,
            List<String> remainingQuestions) {
    }

    private record ProjectOnboardingStep(
            String stepKey,
            String status,
            String message,
            List<String> files,
            JsonNode evidence) {
    }

}
