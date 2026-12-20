package com.enterprise.ai.control.aiassist;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.capability.CapabilityAiCodingAccessUpdateRequest;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissions;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ai-assist/projects/{projectId}")
public class ControlAiAssistProjectController {

    private static final String SECRET_ENV_NAME = "REACHAI_REGISTRY_APP_SECRET";
    private static final String AGENT_AI_CODING_SKILL_NAME = "agent-ai-coding";
    private static final String WORKFLOW_AI_CODING_SKILL_NAME = "workflow-ai-coding";
    private static final String ONBOARDING_SKILL_NAME = "reachai-onboarding";

    private final CapabilityProjectOnboardingClient capabilityClient;
    public ControlAiAssistProjectController(
            CapabilityProjectOnboardingClient capabilityClient) {
        this.capabilityClient = capabilityClient;
    }

    static List<SdkArtifact> sdkArtifacts() {
        return sdkArtifacts(null);
    }

    static List<SdkArtifact> sdkArtifacts(String baseUrl) {
        var artifacts = new java.util.ArrayList<SdkArtifact>(
                ControlJavaSdkArtifactSupport.mavenArtifacts(baseUrl));
        artifacts.add(ControlEmbedChatArtifactSupport.npmArtifact(baseUrl));
        artifacts.add(ControlDotnetSdkArtifactSupport.nugetArtifact(baseUrl));
        artifacts.add(ControlPythonSdkArtifactSupport.wheelArtifact(baseUrl));
        artifacts.add(ControlNodeSdkArtifactSupport.npmArtifact(baseUrl));
        artifacts.add(ControlGoSdkArtifactSupport.sourceArtifact(baseUrl));
        artifacts.add(ControlPhpSdkArtifactSupport.composerArtifact(baseUrl));
        return List.copyOf(artifacts);
    }

    static List<GatewayChecklistItem> gatewayChecklist() {
        return List.of(
                new GatewayChecklistItem(
                        "embed-route-forwarding",
                        "Token broker stays behind business login; /api/reachai/embed/** rewrites to ReachAI /api/embed/** and forwards Authorization: Bearer <embedToken>.",
                        true,
                        "Probe token broker + embed proxy rewrite",
                        "Chat cannot authenticate or call embed APIs"),
                new GatewayChecklistItem(
                        "registry-callback-route",
                        "Route /reachai/registry/** to the Starter service and preserve X-ReachAI-* signature headers.",
                        true,
                        "ReachAI can POST /reachai/registry/capabilities/sync",
                        "API Management SDK sync fails"),
                new GatewayChecklistItem(
                        "cors-options",
                        "When gateway and ReachAI both write CORS headers, dedupe with DedupeResponseHeader RETAIN_FIRST.",
                        true,
                        "Browser Network shows real status, not 0 Unknown Error",
                        "Failures hidden as CORS/status 0"),
                new GatewayChecklistItem(
                        "security-webfilter-chain",
                        "Independent high-priority SecurityWebFilterChain for /api/reachai/embed/** without business oauth2ResourceServer.",
                        true,
                        "Dedicated WebFlux chain without oauth2ResourceServer for embed",
                        "Embed Bearer rejected as business JWT"),
                new GatewayChecklistItem(
                        "ignore-urls-remove-jwt",
                        "IgnoreUrlsRemoveJwtFilter / RemoveJwtFilter / RemoveRequestHeader=Authorization must not clear Authorization on /api/reachai/embed/**.",
                        true,
                        "Authorization header reaches ReachAI unchanged",
                        "Embed token stripped before proxy"),
                new GatewayChecklistItem(
                        "embed-aicoding-auth-boundary",
                        "Keep /api/reachai/embed-token on business login; keep /api/reachai/embed/** anonymous to business JWT; AI Coding key only in headers.",
                        true,
                        "Token broker uses business login; chat uses embed token; AI Coding uses header key",
                        "Secret leakage or auth mix-up"));
    }

    static Map<String, ResponseShape> responseShapes() {
        Map<String, ResponseShape> shapes = new LinkedHashMap<>();
        shapes.put("embed", new ResponseShape(
                "ApiResult",
                Map.of(
                        "token", "data.token",
                        "expiresIn", "data.expiresIn",
                        "sessionId", "data.sessionId",
                        "answer", "data.answer",
                        "pageActionQueue", "data.metadata.pageActionQueue"),
                "Embed token/session/message/page-action APIs return ApiResult; top-level message is transport status only."));
        shapes.put("agentProvisioning", new ResponseShape(
                "bare-json",
                Map.of(
                        "agentKeySlug", "agent.keySlug",
                        "supervisorConfigId", "supervisorConfig.id",
                        "supervisorConfigStatus", "supervisorConfig.status",
                        "createdSupervisorConfig", "createdSupervisorConfig"),
                "POST /api/ai-coding/projects/{projectId}/agents/provision is not ApiResult-wrapped."));
        shapes.put("agentAiCoding", new ResponseShape(
                "bare-json",
                Map.of(
                        "list", "agents",
                        "context.agent", "agent",
                        "context.configVersions", "configVersions",
                        "context.mutableBase", "mutableBase",
                        "context.baseRevision", "baseRevision",
                        "create.config", "supervisorConfig",
                        "draft", "draft",
                        "publish", "activeConfig"),
                "Project Agent authoring endpoints are not ApiResult-wrapped; read mutableBase and send baseRevision for every config save, publish or Skill mutation."));
        shapes.put("agentSkillBinding", new ResponseShape(
                "bare-json",
                Map.of(
                        "catalog", "bindings",
                        "catalogScriptPolicy", "scriptPolicy",
                        "attachment", "binding",
                        "attachmentConfig", "config",
                        "detachmentRemoved", "removed",
                        "errorSchema", "agent-ai-coding-error.v1"),
                "Skill ids and versions come from the bindable catalog; project AI Coding always binds with scriptPolicy=DENY."));
        shapes.put("sdkAccessCheck", new ResponseShape(
                "bare-json",
                Map.of(
                        "overallStatus", "overallStatus",
                        "checks", "checks",
                        "readiness", "readiness"),
                "SDK access check is a platform-console response for Starter registration, heartbeat and signed callback facts; "
                        + "it is not ApiResult-wrapped and does not prove browser Embed E2E."));
        shapes.put("onboardingManifest", new ResponseShape(
                "bare-json",
                Map.of(
                        "project", "project",
                        "sdkArtifacts", "sdkArtifacts",
                        "gatewayChecklist", "gatewayChecklist",
                        "responseShapes", "responseShapes",
                        "agentProvisioning", "agentProvisioning"),
                "Manifest responses are top-level JSON contracts for AI coding tools. "
                        + "gatewayChecklist is a top-level object list, not a ResponseShape."));
        shapes.put("workflowToolAttach", new ResponseShape(
                "bare-json",
                Map.of(
                        "request.workflowId", "workflowId",
                        "request.agentKeySlug", "agentKeySlug",
                        "request.agentId", "agentId (internal id only; mutually exclusive with agentKeySlug)",
                        "request.replaceWorkflowId", "optional exact currently attached Workflow id to replace; omit for additive attachment",
                        "request.modelInstanceId", "modelInstanceId",
                        "request.inputSchema", "Workflow tool JSON Schema override",
                        "request.riskLevel", "READ / WRITE / PAGE_ACTION / IRREVERSIBLE",
                        "request.readOnly", "explicit execution concurrency classification",
                        "success.schema", "workflow-tool-attachment.v1",
                        "error.schema", "ai-coding-error.v1"),
                "Generic attach: POST /api/ai-coding/projects/{projectId}/agent-supervisor/workflow-tools/attach. "
                        + "Default workflowKind on create is GENERAL; Page Assistant must send PAGE_ASSISTANT. "
                        + "The Page Assistant-specific endpoint /api/workflows/{id}/page-assistant/attach-tool rejects GENERAL with WORKFLOW_KIND_NOT_SUPPORTED. "
                        + "Replacement is explicit and exact: replaceWorkflowId must match project and workflowKind, PAGE_ASSISTANT must also match TARGET PAGE; only that attached predecessor is removed and all other tools are preserved. "
                        + "Stable error codes: WORKFLOW_NOT_FOUND, WORKFLOW_PROJECT_MISSING, WORKFLOW_PROJECT_MISMATCH, "
                        + "WORKFLOW_NOT_ACTIVE, WORKFLOW_KIND_NOT_SUPPORTED, AGENT_NOT_FOUND, AGENT_PROJECT_MISMATCH, "
                        + "MODEL_INSTANCE_NOT_ACTIVE, NO_ACTIVE_LLM, WORKFLOW_REPLACEMENT_INVALID, "
                        + "RUNTIME_DEPENDENCY_UNAVAILABLE, ATTACHMENT_PUBLISH_FAILED."));
        return shapes;
    }

    @GetMapping("/onboarding-manifest")
    public ResponseEntity<OnboardingManifestResponse> onboardingManifest(@PathVariable Long projectId,
                                                                         HttpServletRequest request) {
        try {
            Map<String, Object> project = capabilityClient.getOnboardingProjectById(projectId);
            requireProjectPermission(request, projectId, project, PlatformPermissions.PLATFORM_READ);
            String baseUrl = ControlAiAssistSkillController.requestBaseUrl(request);
            String projectApiRoot = baseUrl + "/api/ai-assist/projects/" + projectId;
            OnboardingManifestResponse manifest = buildManifest(project, baseUrl, projectApiRoot);
            manifest = forRequestedLanguage(manifest, request);
            if (!canWriteProject(request, project.get("projectCode"))) {
                // The AI Coding key acts on the project without a login; only its maintainers may see it.
                manifest = manifest.withAiCodingAccess(
                        new AiCodingAccessManifest(manifest.aiCodingAccess().enabled(), null));
            }
            return ResponseEntity.ok(manifest);
        } catch (FeignException.NotFound ex) {
            return ResponseEntity.notFound().build();
        }
    }

    /** Existing Java manifest fields remain the default; other SDKs opt in explicitly. */
    static OnboardingManifestResponse forRequestedLanguage(OnboardingManifestResponse manifest,
                                                            HttpServletRequest request) {
        String language = request == null ? null : request.getParameter("language");
        if (!StringUtils.hasText(language) || "java".equalsIgnoreCase(language.trim())) return manifest;
        boolean csharp = "csharp".equalsIgnoreCase(language.trim());
        boolean python = "python".equalsIgnoreCase(language.trim());
        boolean node = "node".equalsIgnoreCase(language.trim());
        boolean go = "go".equalsIgnoreCase(language.trim());
        boolean php = "php".equalsIgnoreCase(language.trim());
        if (!csharp && !python && !node && !go && !php) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unsupported SDK language");
        }
        String selectedLanguage = csharp ? "csharp" : python ? "python" : node ? "node" : go ? "go" : "php";
        List<SdkArtifact> artifacts = manifest.sdkArtifacts().stream()
                .filter(item -> selectedLanguage.equals(item.language()) || "browser".equals(item.language()))
                .toList();
        List<GatewayChecklistItem> checklist = manifest.gatewayChecklist().stream()
                .filter(item -> List.of("embed-route-forwarding", "registry-callback-route", "cors-options")
                        .contains(item.id())).toList();
        PlatformEndpoints endpoints = manifest.endpoints();
        String manifestUrl = endpoints.manifestUrl();
        String languageManifestUrl = manifestUrl + (manifestUrl.contains("?") ? "&" : "?") + "language=" + selectedLanguage;
        ReachAiConfigManifest config = manifest.sdk().config();
        String secretName = csharp ? "ReachAI__AppSecret" : "REACHAI_APP_SECRET";
        ReachAiConfigManifest selectedConfig = new ReachAiConfigManifest(config.registryUrl(), config.appKey(),
                secretName, config.projectCode(), config.projectName(), config.projectBaseUrl(),
                config.projectContextPath(), config.environment());
        return new OnboardingManifestResponse(manifest.schema(), manifest.project(), manifest.aiCodingAccess(),
                new SdkManifest(csharp ? ControlDotnetSdkArtifactSupport.VERSION : python
                        ? ControlPythonSdkArtifactSupport.VERSION : node ? ControlNodeSdkArtifactSupport.VERSION
                        : go ? ControlGoSdkArtifactSupport.VERSION : ControlPhpSdkArtifactSupport.VERSION,
                        List.of(), selectedConfig),
                artifacts, manifest.responseShapes(), checklist,
                new PlatformEndpoints(endpoints.skillPackageUrl(), languageManifestUrl,
                        endpoints.sdkAccessCheckUrl()), manifest.embed(),
                manifest.agentProvisioning(), manifest.agentSupervisor(),
                new SecurityGuidance(secretName, null, null,
                        csharp ? "Store ReachAI__AppSecret or ReachAI__EnrollmentToken in the business server's secret store; never expose them to browser code or logs."
                                : "Store project credentials or the enrollment token in the business server's protected secret store; never expose them to browser code or logs."));
    }

    @PatchMapping("/ai-coding-access")
    public ResponseEntity<AiCodingAccessManifest> updateAiCodingAccess(
            @PathVariable Long projectId,
            @RequestBody(required = false) CapabilityAiCodingAccessUpdateRequest request,
            HttpServletRequest httpRequest) {
        try {
            Map<String, Object> project = capabilityClient.getOnboardingProjectById(projectId);
            requireProjectPermission(httpRequest, projectId, project, PlatformPermissions.PLATFORM_WRITE);
            Map<String, Object> body = capabilityClient.updateAiCodingAccess(projectId, request);
            return ResponseEntity.ok(toAiCodingAccess(body));
        } catch (FeignException.NotFound ex) {
            return ResponseEntity.notFound().build();
        }
    }

    /** Authorize against the owner service's actual project identity, never a client-supplied code. */
    static void requireProjectPermission(HttpServletRequest request, Long projectId,
                                         Map<String, Object> project, String permission) {
        Object id = project == null ? null : project.get("id");
        Object summaryId = project == null ? null : project.get("projectId");
        if (id == null) id = summaryId;
        Object code = project == null ? null : project.get("projectCode");
        if (projectId == null || projectId <= 0 || id == null
                || !String.valueOf(projectId).equals(String.valueOf(id))
                || (summaryId != null && !String.valueOf(projectId).equals(String.valueOf(summaryId)))
                || !(code instanceof String projectCode) || !StringUtils.hasText(projectCode)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "project identity is unavailable");
        }
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        if (!(candidate instanceof PlatformAuthenticatedSession session)
                || !session.hasResourcePermission(permission, "PROJECT", null, projectCode)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "platform permission is required for the scoped resource: " + permission);
        }
    }

    /** Project maintainers only: {@code platform:write} granted globally or for this project. */
    static boolean canWriteProject(HttpServletRequest request, Object projectCode) {
        Object candidate = request == null ? null
                : request.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        return candidate instanceof PlatformAuthenticatedSession session
                && projectCode != null
                && session.hasResourcePermission(
                        PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, String.valueOf(projectCode));
    }

    private OnboardingManifestResponse buildManifest(Map<String, Object> project,
                                                     String baseUrl,
                                                     String projectApiRoot) {
        ProjectManifest projectManifest = new ProjectManifest(
                longValue(project.get("id")),
                stringValue(project.get("name")),
                stringValue(project.get("projectCode")),
                stringValue(project.get("projectKind")),
                stringValue(project.get("environment")),
                stringValue(project.get("baseUrl")),
                emptyToNull(stringValue(project.get("contextPath"))),
                stringValue(project.get("registryAppKey")),
                booleanValue(project.get("registryCredentialConfigured")));
        AiCodingAccessManifest aiCodingAccess = toAiCodingAccess(mapValue(project.get("aiCodingAccess")));
        EmbedManifest embed = new EmbedManifest("/api/reachai/embed-token", null, null, List.of());
        AgentProvisioningManifest provisioning = buildAgentProvisioningManifest(projectManifest, projectApiRoot);
        return new OnboardingManifestResponse(
                "reachai.onboarding.v2",
                projectManifest,
                aiCodingAccess,
                new SdkManifest(
                        ControlJavaSdkArtifactSupport.VERSION,
                        List.of(
                                new MavenDependency("com.enterprise.ai", "reachai-capability-sdk", ControlJavaSdkArtifactSupport.VERSION),
                                new MavenDependency("com.enterprise.ai", "reachai-spring-boot2-starter", ControlJavaSdkArtifactSupport.VERSION)
                        ),
                        new ReachAiConfigManifest(
                                baseUrl,
                                projectManifest.registryAppKey(),
                                SECRET_ENV_NAME,
                                projectManifest.projectCode(),
                                projectManifest.name(),
                                projectManifest.baseUrl(),
                                projectManifest.contextPath(),
                                projectManifest.environment())),
                sdkArtifacts(baseUrl),
                responseShapes(),
                gatewayChecklist(),
                new PlatformEndpoints(
                        baseUrl + "/api/ai-assist/skills/" + ONBOARDING_SKILL_NAME + "/latest.zip",
                        projectApiRoot + "/onboarding-manifest",
                        baseUrl + "/api/scan-projects/" + projectManifest.id() + "/sdk-access-check"),
                embed,
                provisioning,
                buildAgentSupervisorManifest(projectManifest, provisioning, baseUrl),
                new SecurityGuidance(
                        SECRET_ENV_NAME,
                        "scripts/set-reachai-registry-secret.ps1",
                        "powershell -NoProfile -ExecutionPolicy Bypass -File "
                                + "\"{skillExtractDir}/reachai-onboarding/scripts/"
                                + "set-reachai-registry-secret.ps1\" -Target User",
                        "Do not paste or write the registry app secret into AI chat context. Store it in a local environment variable or secret manager."));
    }

    private AgentProvisioningManifest buildAgentProvisioningManifest(ProjectManifest project, String projectApiRoot) {
        String defaultKeySlug = pageCopilotKeySlug(project.projectCode(), project.id());
        return new AgentProvisioningManifest(
                "agent-provisioning.v2",
                defaultKeySlug,
                projectApiRoot.replace("/api/ai-assist/", "/api/ai-coding/") + "/agents/provision",
                true,
                true,
                true,
                "REQUESTED_OR_FIRST_ACTIVE_LLM",
                List.of(
                        "Call provisionAgentUrl before wiring embedded chat.",
                        "Use response.agent.keySlug as the business frontend agentId.",
                        "Provisioning publishes an ACTIVE AgentScope Supervisor config without creating a placeholder Workflow.",
                        "Do not ask the user to manually create or choose a project Agent during SDK onboarding."));
    }

    private AgentSupervisorManifest buildAgentSupervisorManifest(ProjectManifest project,
                                                                 AgentProvisioningManifest provisioning,
                                                                 String baseUrl) {
        String globalAgentKeySlug = provisioning.defaultKeySlug();
        String aiCodingProjectRoot = baseUrl + "/api/ai-coding/projects/" + project.id();
        return new AgentSupervisorManifest(
                "agent-supervisor.authoring.v2",
                globalAgentKeySlug,
                "AGENTSCOPE",
                "WORKFLOW_AS_TOOL_ALLOW_LIST",
                new AgentSupervisorEndpoints(
                        aiCodingProjectRoot + "/agents",
                        aiCodingProjectRoot + "/agents/{agentId}",
                        aiCodingProjectRoot + "/agents/{agentId}/config/draft",
                        aiCodingProjectRoot + "/agent-supervisor/workflow-tools/attach",
                        baseUrl + "/api/runtime/agents/execute",
                        aiCodingProjectRoot + "/agents/{agentId}/config/publish",
                        aiCodingProjectRoot + "/agent-skills/bindable",
                        aiCodingProjectRoot + "/agents/{agentId}/skills/attach",
                        aiCodingProjectRoot + "/agents/{agentId}/skills/detach",
                        baseUrl + "/api/ai-assist/skills/" + AGENT_AI_CODING_SKILL_NAME + "/latest.zip"),
                new WorkflowAiCodingManifest(
                        baseUrl + "/api/ai-assist/skills/" + WORKFLOW_AI_CODING_SKILL_NAME + "/latest.zip",
                        baseUrl + "/api/workflows/ai-coding/workflows",
                        baseUrl + "/api/workflows/{workflowId}/ai-coding/context",
                        baseUrl + "/api/workflows/{workflowId}/ai-coding/resource-bindings",
                        baseUrl + "/api/workflows/{workflowId}/ai-coding/patch",
                        baseUrl + "/api/workflows/{workflowId}/ai-coding/validate",
                        baseUrl + "/api/workflows/{workflowId}/ai-coding/run",
                        baseUrl + "/api/workflows/{workflowId}/ai-coding/versions",
                        baseUrl + "/api/workflows/{workflowId}/ai-coding/publish",
                        baseUrl + "/api/workflows/{workflowId}/ai-coding/runs",
                        List.of(
                                "Download and install the workflow-ai-coding skill before editing graphs from AI tools.",
                                "All Workflow AI Coding endpoints require project aiCodingKey via header X-ReachAI-AiCoding-Key; manage the key in project detail.",
                                "Generic Workflow create defaults to workflowKind=GENERAL; Page Assistant must send workflowKind=PAGE_ASSISTANT explicitly.",
                                "Resource bindings may be replaced only while status=DRAFT; use the latest workflow.updatedAt as baseRevision.",
                                "Use availableModels/availableTools from /context; never invent modelInstanceId or tool ids.",
                                "Attach via agent-supervisor/workflow-tools/attach (GENERAL and PAGE_ASSISTANT). page-assistant/attach-tool rejects GENERAL.",
                                "Read /context before patch; use workflow.updatedAt as baseRevision when saving.",
                                "After the first valid workflow draft is saved, call /publish once to create the initial ACTIVE workflow version.")),
                List.of(
                        "Download and install the agent-ai-coding skill before authoring project Agents or binding Skills from AI tools.",
                        "Use only the project-key Agent endpoints in this manifest; do not call console /api/agents or /api/skills endpoints with an AI Coding key.",
                        "Read Agent context before every config or Skill mutation; send baseRevision and the current DRAFT id when one exists. A conflict requires review, never blind retry.",
                        "Bind only exact published Skill versions returned by bindableSkillsUrl; AI Coding forces scriptPolicy=DENY and cannot access PRIVATE Skills.",
                        "Store every executable graph as a runtime_workflow and publish an ACTIVE version before attachment.",
                        "Read target Agent context, then attach a published Workflow with explicit agentId or agentKeySlug and its baseRevision. Review conflicts before retrying.",
                        "Publish a new Agent config version after changing Supervisor, Skill, or Workflow bindings.",
                        "Remote A2A bindings and Skill package governance still require the human console."));
    }

    private String pageCopilotKeySlug(String projectCode, Long projectId) {
        String source = StringUtils.hasText(projectCode) ? projectCode.trim() : "project-" + projectId;
        return source.toLowerCase()
                .replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "") + "-page-copilot";
    }

    private AiCodingAccessManifest toAiCodingAccess(Map<String, Object> body) {
        return new AiCodingAccessManifest(
                booleanValue(body.get("enabled")),
                stringValue(body.get("accessKey")));
    }

    static SdkAccessCheckItem sdkSyncCallbackCheck(Map<String, Object> project) {
        String baseUrl = project.get("baseUrl") == null ? null : String.valueOf(project.get("baseUrl"));
        if (!StringUtils.hasText(baseUrl)) {
            return new SdkAccessCheckItem(
                    "SDK_SYNC_CALLBACK",
                    "SDK 同步回调",
                    "WARN",
                    "尚未配置 ReachAI 服务端可访问的 reachai.project.base-url",
                    null);
        }
        String contextPath = project.get("contextPath") == null ? null : String.valueOf(project.get("contextPath"));
        String normalizedContextPath = StringUtils.hasText(contextPath) && !"/".equals(contextPath.trim())
                ? "/" + contextPath.trim().replaceAll("^/+|/+$", "")
                : "";
        String targetUrl = baseUrl.trim().replaceAll("/+$", "")
                + normalizedContextPath
                + "/reachai/registry/capabilities/sync";
        String lowerTarget = targetUrl.toLowerCase();
        boolean loopback = lowerTarget.startsWith("http://localhost")
                || lowerTarget.startsWith("https://localhost")
                || lowerTarget.startsWith("http://127.0.0.1")
                || lowerTarget.startsWith("https://127.0.0.1")
                || lowerTarget.startsWith("http://[::1]")
                || lowerTarget.startsWith("https://[::1]");
        return new SdkAccessCheckItem(
                "SDK_SYNC_CALLBACK",
                "SDK 同步回调",
                "WARN",
                "CONFIGURED_NOT_PROBED: "
                        + (loopback
                        ? "已推导同步回调目标（回环地址），未主动探测可达性"
                        : "已推导同步回调目标，未主动探测可达性/鉴权"),
                targetUrl);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private Long longValue(Object value) {
        return value instanceof Number number ? number.longValue() : Long.valueOf(String.valueOf(value));
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private boolean booleanValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
    }

    private String emptyToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    public record OnboardingManifestResponse(
            String schema,
            ProjectManifest project,
            AiCodingAccessManifest aiCodingAccess,
            SdkManifest sdk,
            List<SdkArtifact> sdkArtifacts,
            Map<String, ResponseShape> responseShapes,
            List<GatewayChecklistItem> gatewayChecklist,
            PlatformEndpoints endpoints,
            EmbedManifest embed,
            AgentProvisioningManifest agentProvisioning,
            AgentSupervisorManifest agentSupervisor,
            SecurityGuidance security
    ) {
        OnboardingManifestResponse withAiCodingAccess(AiCodingAccessManifest access) {
            return new OnboardingManifestResponse(schema, project, access, sdk, sdkArtifacts, responseShapes,
                    gatewayChecklist, endpoints, embed, agentProvisioning, agentSupervisor, security);
        }
    }

    public record GatewayChecklistItem(
            String id,
            String description,
            boolean required,
            String verificationHint,
            String failureImpact
    ) {
    }

    public record ProjectManifest(
            Long id,
            String name,
            String projectCode,
            String projectKind,
            String environment,
            String baseUrl,
            String contextPath,
            String registryAppKey,
            boolean registryCredentialConfigured
    ) {
    }

    public record AiCodingAccessManifest(boolean enabled, String accessKey) {
    }

    public record SdkAccessCheckResponse(
            Long projectId,
            String projectCode,
            String overallStatus,
            List<SdkAccessReadiness> readiness,
            List<SdkAccessCheckItem> checks
    ) {
    }

    public record SdkAccessReadiness(String key, String label, String status, String message,
                                     Map<String, Object> evidence) {
    }

    public record SdkAccessCheckItem(String key, String label, String status, String message, String evidence) {
    }

    public record SdkManifest(String version, List<MavenDependency> dependencies, ReachAiConfigManifest config) {
    }

    public record MavenDependency(String groupId, String artifactId, String version) {
    }

    public record SdkArtifact(String type,
                              String language,
                              String coordinates,
                              String groupId,
                              String artifactId,
                              String packageName,
                              String version,
                              String sourcePolicy,
                              List<String> repositoryUrls,
                              String localInstallCommand,
                              String notes,
                              String format,
                              String downloadUrl,
                              String integritySha256,
                              String installCommand,
                              String fallbackPolicy,
                              List<String> requiredFiles,
                              String artifactPathWithinSkill,
                              String installWorkingDirectory,
                              String installCommandTemplate,
                              String pomDownloadUrl,
                              String pomIntegritySha256) {
        @JsonProperty(value = "releases", access = JsonProperty.Access.READ_ONLY)
        public List<SdkReleaseCatalog.Release> releases() {
            return SdkReleaseCatalog.history(language, version);
        }
    }

    public record ResponseShape(String wrapper, Map<String, String> fields, String notes) {
    }

    public record ReachAiConfigManifest(
            String registryUrl,
            String appKey,
            String appSecretEnv,
            String projectCode,
            String projectName,
            String projectBaseUrl,
            String projectContextPath,
            String environment
    ) {
    }

    public record PlatformEndpoints(
            String skillPackageUrl,
            String manifestUrl,
            String sdkAccessCheckUrl
    ) {
    }

    public record EmbedManifest(
            String tokenPath,
            String defaultAgentId,
            String defaultAgentKeySlug,
            List<EmbedAgentManifest> allowedAgents
    ) {
    }

    public record EmbedAgentManifest(
            String id,
            String keySlug,
            String name,
            String projectCode,
            boolean enabled
    ) {
    }

    public record AgentProvisioningManifest(
            String model,
            String defaultKeySlug,
            String provisionAgentUrl,
            boolean idempotent,
            boolean createsSupervisorConfig,
            boolean activatesSupervisorConfig,
            String modelSelection,
            List<String> requiredSteps
    ) {
    }

    public record AgentSupervisorManifest(
            String model,
            String globalAgentKeySlug,
            String runtimeType,
            String workflowToolCatalog,
            AgentSupervisorEndpoints endpoints,
            WorkflowAiCodingManifest workflowAiCoding,
            List<String> requiredSteps
    ) {
    }

    public record AgentSupervisorEndpoints(
            String agentsUrl,
            String configVersionsUrlTemplate,
            String configDraftUrlTemplate,
            String workflowToolAttachUrlTemplate,
            String executeUrl,
            String configPublishUrlTemplate,
            String bindableSkillsUrl,
            String skillAttachUrlTemplate,
            String skillDetachUrlTemplate,
            String skillPackageUrl
    ) {
    }

    public record WorkflowAiCodingManifest(
            String skillPackageUrl,
            String createUrl,
            String contextUrlTemplate,
            String resourceBindingsUrlTemplate,
            String patchUrlTemplate,
            String validateUrlTemplate,
            String runUrlTemplate,
            String versionsUrlTemplate,
            String publishUrlTemplate,
            String runsUrlTemplate,
            List<String> requiredSteps
    ) {
    }

    public record SecurityGuidance(
            String appSecretEnv,
            String secretSetupScriptWithinSkill,
            String secretSetupCommandTemplate,
            String message) {
    }
}
