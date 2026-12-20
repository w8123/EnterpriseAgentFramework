---
name: reachai-onboarding
description: Integrate Java Spring Boot, C# ASP.NET Core, Python FastAPI, Node.js Express, Go net/http or PHP (native, Laravel, ThinkPHP) business systems with ReachAI SDK registration, instance heartbeat, gateway/embed access, and business capability source sync. Use when asked to connect a business system to ReachAI, declare capabilities, or verify SDK onboarding from a ReachAI manifest.
---

# ReachAI Onboarding

## Operating Rules

Treat the current business repository as the source of truth. Inspect its language, project layout, runtime version, configuration, existing controller/service boundaries, and test commands before editing. For Java inspect Maven and Spring Boot; for C# inspect .NET/ASP.NET Core projects and their authentication setup.

For a PROJECT_ONBOARDING task, the `reachai_ai_coding_task_context` response contains project details, `domainContext.sdkArtifacts`, `domainContext.gatewayChecklist`, and `domainContext.implementationGuidance`. Use those task-scoped fields wherever the instructions below refer to the onboarding manifest. Independently authenticated project-key flows may use their supplied manifest instead.

For a C# ASP.NET Core project, use `references/dotnet-sdk-access.md` and identify the `csharp` artifact by its `language`/`packageName`. Independently authenticated project-key flows may request the manifest with `?language=csharp`. Follow the C# reference for backend installation, configuration, identity and capability declaration. Steps 3–6 and Spring-specific details in steps 7–8 below apply only to Java; follow the language-neutral gateway, browser, verification and reporting requirements for both languages. Do not add Maven dependencies or Spring configuration to a C# project.

For a Python FastAPI project, read `references/python-sdk-access.md` and select the Python artifact from the task context. Independently authenticated project-key flows may request the manifest with `?language=python`. Steps 3–6 and Spring-specific details in steps 7–8 apply only to Java; retain the shared browser, gateway, verification and reporting requirements. Do not add Maven or ASP.NET dependencies to a Python application.

For a Node.js Express project, read `references/node-sdk-access.md` and select the Node artifact from the task context. Independently authenticated project-key flows may request the manifest with `?language=node`. Use the verified Node artifact and the business system’s authenticated session and authorization; do not add Spring or ASP.NET dependencies. Shared gateway, browser, verification and reporting requirements still apply.

For a Go application, read `references/go-sdk-access.md` and select the Go artifact from the task context. Independently authenticated project-key flows may request the manifest with `?language=go`. Install the verified source archive by a local module replacement, not by guessing a public Go module proxy or requiring a ReachAI checkout. Use the business system's authenticated session and authorization. Shared gateway, browser, verification and reporting requirements still apply.

For a PHP application (native PHP, Laravel or ThinkPHP), read `references/php-sdk-access.md` and select the PHP artifact from the task context. Independently authenticated project-key flows may request the manifest with `?language=php`. Install the verified zip through a Composer artifact repository, not by guessing a Packagist package. PHP-FPM has no background thread: registration and heartbeat run from the CLI (cron or a supervised loop), not inside web requests. Use the business system's authenticated session and authorization. Shared gateway, browser, verification and reporting requirements still apply.

凡是写入 ReachAI 或展示给业务用户的名称、标题、描述、说明、System Prompt、节点名称、审计原因、进度和结果，默认使用清晰的简体中文。不要仅因 API、Schema 或字段名为英文就生成英文业务文案。Token、MCP、AI、Agent、Supervisor、Workflow、Tool、API、SDK 等熟知专业术语，以及 keySlug、toolName、代码、路径、枚举值、协议字段和技术标识可保留英文；必要时使用“中文名称（英文术语）”。不要翻译或改写技术标识。

Never paste, print, or commit the registry app secret. Use the environment variable named by the manifest: normally `REACHAI_REGISTRY_APP_SECRET` for Java, `ReachAI__AppSecret` for C# ASP.NET Core, and `REACHAI_APP_SECRET` for Python, Node, Go or PHP when directly injecting credentials. Enrollment may instead use the relevant SDK's protected credential store.

For a PROJECT_ONBOARDING task, use the connected ReachAI platform MCP. Call `reachai_project_onboarding_start` for an authorized registered project, then `reachai_ai_coding_task_context` for the returned task. The connection and task binding stay with ReachAI; do not request, print, persist, or pass a task token or activation code.

Separate project/Workflow AI Coding APIs under `/api/ai-coding/projects/**` and `/api/workflows/**/ai-coding/**` can still use the explicit project `aiCodingKey` when the user independently supplies one. Send it as `X-ReachAI-AiCoding-Key`; never put it in a URL, browser bundle, task artifact, or progress event.

Prefer minimal, reviewable changes:
- Add ReachAI dependencies only to the modules that need them.
- Put `reachai-spring-boot2-starter` in the runnable Spring Boot application module.
- Put `reachai-capability-sdk` in modules that declare `@ReachCapability` methods or DTO field metadata.
- `@ReachCapability` is method-level, `@ReachParam` is parameter/field-level, and `@ReachOutput` is field-only on response DTO fields. Do not put `@ReachOutput` on methods.
- Do not use the ReachAI platform base URL as a Maven repository or npm registry. Manifest/skill/self-check URLs are not Maven/npm repositories.
- Unique recommended Java SDK install (no ReachAI source checkout): with Node.js 18+, a JDK and Maven available, read the absolute Java entries in the onboarding manifest's `sdkArtifacts`, expand `{skillExtractDir}` in each `installCommandTemplate`, and run `reachai-capability-sdk` before `reachai-spring-boot2-starter`. The cross-platform `scripts/install-java-sdk.mjs` downloads the declared JAR and standalone consumer POM, verifies both declared SHA-256 values, and installs them into the business system's Maven local repository. Fail if a URL or hash is absent or mismatched; do not guess another URL and do not require access to the ReachAI repository.
- Unique recommended Embed SDK install (no ReachAI source checkout): read `sdkArtifacts` for `@reachai/embed-chat`, extract this Skill zip anywhere, then run the expanded `installCommandTemplate` from the business frontend directory that contains `package.json`. The bundled `scripts/install-embed-chat.mjs` verifies `integritySha256`, copies the tgz to the stable repo-local `vendor/reachai/` directory, replaces the exact installed package directory, and records `.reachai-artifact-sha256`. Re-run this installer whenever a SNAPSHOT artifact checksum changes; `npm install --force` alone does not prove that a same-version file dependency was refreshed. `reachai-doctor --mode static` reports `EMBED_SDK_ARTIFACT_MATCH`. Never run `npm install` directly against a temporary Skill extract path, and never leave `%TEMP%`, `.cursor`, `.trae` or another machine-specific absolute path in `package.json` / lockfiles. Authenticated `downloadUrl` needs auth headers that npm cannot send, so prefer this Skill-bundled installer.
- Do not invent dependency download paths such as `/repository/**`, `/maven/**`, `/repository/maven/**`, `/api/embed/sdk`, or `/npm/**`. Do not use `cd ai-admin-front && npm run build:sdk` as the business-project install path.
- Gateway checklist is a top-level `gatewayChecklist` object list on the onboarding manifest (`id`, `description`, `required`, `verificationHint`, `failureImpact`). See `references/java-sdk-access.md`.
- Avoid changing unrelated business logic, package structure, formatting, or dependency versions.
- When the requested integration includes a code-owned Agent or Workflow, follow the Spring Bean, review, publication and runtime binding example in `references/java-sdk-access.md`. The Starter registers these explicit definitions at startup. Add the optional `reachai-workflow-jvm` artifact only for a JDK 17+ embedded host.
- For Java, `ANNOTATED_ONLY` reports annotated business methods after registration by default. `ALL_CONTROLLERS` defaults to manual discovery. Configure business-owned packages and exclude shared infrastructure. An active `PROJECT_ONBOARDING` task verifies the signed callback using `reachai_ai_coding_task_verify` with its taskId and `verificationKey=SDK_SYNC`. Console users trigger SDK sync from the project's 业务能力 → 接入与变更 or a missing method in 代码 Agent 接入.

## Workflow

1. For an onboarding task, call `reachai_ai_coding_task_context` before scanning or editing, follow its required resources and task state, and use the connected MCP for task operations. For a standalone project-key flow, read the explicitly supplied onboarding manifest URL.
2. Download this skill package if it is not already installed, then read the reference files only as needed.
3. Detect the project layout:
   - Maven root and child modules.
   - Java source level.
   - Spring Boot version.
   - Runnable application module.
   - Business-owned Java base packages from application classes, controllers, services, and module names, as the explicit SDK sync boundary.
   - Framework/platform packages that must be excluded from task-scoped or console SDK sync.
   - Existing `application.yml`, `bootstrap.yml`, profile-specific config, or config-center conventions.
   - Existing Spring Security, Sa-Token, Shiro, custom login interceptors, CSRF rules, gateway routes, and ingress/firewall boundaries that can affect the inbound SDK sync callback.
4. Resolve and add dependencies using the manifest `sdkArtifacts`, `references/java-sdk-access.md`, and `templates/pom-dependencies.xml`. Platform artifact links are the default when no corporate Maven publication exists.
5. Add configuration using `templates/application-reachai.yml`. Replace the package placeholders with the approved business scope. Set `reachai.capability.sync-on-startup: false` for manual discovery. Set `reachai.project.base-url` to an address reachable from ReachAI. Loopback works when both services share the same network namespace.
6. When the integration includes exposing business methods, annotate the selected methods and their parameters with `@ReachCapability` and `@ReachParam`. Use `templates/reach-capability-example.java` as a style example. Confirm discovered contracts in the project and review pending changes.
7. Inspect the business gateway boundary before declaring onboarding complete:
   - Spring Cloud Gateway, Nginx, backend-for-frontend, or front-end dev proxy configuration.
   - Existing authentication headers and current-user extraction.
   - Whether a server-side token broker already exists.
   - Whether ReachAI can send `POST /reachai/registry/capabilities/sync` to the Starter service through the configured `base-url` and `context-path`.
8. Add or update the gateway route/token broker:
   - Route ReachAI capability traffic to the business service and preserve `X-ReachAI-Invocation-Token`, `X-ReachAI-Trace-Id`, `X-ReachAI-Run-Id`, and the business identity headers required by the service.
   - If `reachai.project.base-url` points to a gateway or ingress, route `/reachai/registry/**` to the business service that contains `reachai-spring-boot2-starter`. Preserve `X-ReachAI-App-Key`, `X-ReachAI-Timestamp`, `X-ReachAI-Nonce`, and `X-ReachAI-Signature`.
   - Let `POST /reachai/registry/capabilities/sync` bypass normal business login/JWT filters and CSRF so the request reaches the Starter controller. Apply the equivalent exclusion for Spring Security, Sa-Token, Shiro, or custom interceptors. Do not remove authentication from the endpoint: the Starter must still validate the ReachAI registry signature and return 401 for invalid requests.
   - Treat this callback as server-to-server traffic. CORS is irrelevant; restrict network exposure to the ReachAI service or trusted network when infrastructure supports it.
   - Expose a front-end token endpoint such as `/api/reachai/embed-token`.
   - Implement the token endpoint server-side with the Starter-provided `ReachAiEmbedTokenClient`. Business code maps the current authenticated user to `ReachAiEmbedPrincipal` and forwards the SDK-owned page identity; the client owns project signing, transport, and wrapped `data.token` parsing.
   - Keep `/api/reachai/embed-token` on the normal business login token path. It reads the current business user and exchanges that identity for a ReachAI embed token.
   - Add the gateway authentication whitelist or dedicated security chain for `/api/reachai/embed/**`. This path carries ReachAI embed tokens, so business OAuth/JWT filters must not validate it as a business login token; forward `Authorization: Bearer <embedToken>` unchanged to ReachAI.
   - In Spring Security WebFlux / OAuth2 Resource Server, `permitAll()` on `/api/reachai/embed/**` is not enough by itself: the resource server can still try to authenticate the `Bearer <embedToken>` before routing and return 401. Add a higher-priority `SecurityWebFilterChain` with `securityMatcher(ServerWebExchangeMatchers.pathMatchers("/api/reachai/embed/**"))` that permits all and does not enable `oauth2ResourceServer()` for that matcher.
   - Inspect whitelist/anonymous filters that remove or rewrite JWT headers, such as `IgnoreUrlsRemoveJwtFilter`, `RemoveJwtFilter`, `RemoveRequestHeader=Authorization`, or security filters that call `mutate().header("Authorization", "")`. Do not apply that header-clearing behavior to `/api/reachai/embed/**`; skipping business authentication must still preserve the embed token `Authorization` header.
   - If Spring Cloud Gateway proxies `/api/reachai/embed/**`, dedupe duplicate CORS response headers when both the gateway and ReachAI write them. A typical route filter is `DedupeResponseHeader=Access-Control-Allow-Origin Access-Control-Allow-Credentials, RETAIN_FIRST`.
   - For a PROJECT_ONBOARDING task, use `domainContext.implementationGuidance.projectCopilotKeySlug` as the front-end `agentId`. Verify the project Agent is available before browser acceptance; report any missing provisioning. Do not request or embed a project-level AI Coding key.
   - For an independently authenticated manifest flow, `manifest.agentProvisioning.provisionAgentUrl` remains available to an AI coding tool, local shell, or server-side integration. It reuses an existing ACTIVE config and initializes defaults only when no config exists. An unpublished draft without an ACTIVE config returns 409: read and review the draft through Agent AI Coding instead of overwriting or automatically publishing it. After a timeout or failed publication, read current state before any retry; identity creation, config save and publication are separate steps. It does not create a placeholder Workflow.
   - When the user asks for another project Agent, Supervisor changes, or Skill binding, download `manifest.agentSupervisor.endpoints.skillPackageUrl` and follow the `agent-ai-coding` Skill. Use only the project-key endpoints in that manifest; never call console `/api/agents/**` or `/api/skills/**` with an AI Coding key.
   - Write only the supplied project copilot key slug into browser configuration. Never write an internal Agent id or any credential.
   - Create Workflow drafts only for real business capabilities. Validate and publish each Workflow before adding it through `manifest.agentSupervisor.endpoints.workflowToolAttachUrlTemplate`; the attach operation publishes the next Agent config version containing that Workflow-as-Tool.
   - Workflow attachment is additive by default because one page may legitimately expose several independent tools. To supersede one predecessor, first read the currently attached catalog and send its exact id as `replaceWorkflowId`; ReachAI removes only that entry and preserves every other Workflow. Never infer replacement from pageKey, name, or display order.
   - If a project needs both page operations and explicit API-only queries, publish and attach two tools: a `PAGE_ASSISTANT` for page behavior and a read-only `GENERAL` Workflow for the API chain. Agent risk is declared per attached Workflow, not per branch inside one mixed graph.
   - Before generic Workflow attachment, read the provisioned Agent context. Send an explicit `agentId` or `agentKeySlug` plus its `baseRevision` with `workflowId`. Do not omit the target or reuse a Workflow revision. On `AGENT_DRAFT_CHANGED`, re-read and review changes instead of blindly retrying; read Agent context again after success.
   - Do not call provisioning from browser runtime code, and do not expose `aiCodingKey` to the business front end.
   - Do not ask the business user to manually create, choose, or configure the page copilot Agent during SDK onboarding.
   - Treat that Agent as the single embedded page copilot entry. AgentScope Supervisor uses the conversation plus page context to select zero, one, or multiple published Workflows from the Agent config's Workflow-as-Tool allow-list.
   - Never move `appSecret` into browser code.
9. Add or update the business front-end integration:
   - Add the ReachAI chat/embed entry in a real business page or shared shell, not only in documentation.
   - Mount the launcher only after the authenticated application shell is ready. Do not initialize it on login, logout, silent-refresh, OAuth callback, or public routes. If authentication is lost, destroy the chat client before redirecting; an unauthenticated Token Broker request from an auth page is a defect, not runtime proof.
   - Do not call `manifest.agentProvisioning.provisionAgentUrl` from browser runtime code. Use the already provisioned bare JSON `agent.keySlug` as `agentId` (not `data.agent.keySlug`).
   - Use `@reachai/embed-chat` for browser embedding when available. Configure `apiBase` as the ReachAI platform origin by default; if the browser uses a gateway prefix, set `embedPathPrefix` such as `/api/reachai/embed`, or set `apiBase` directly to a recognized embed root such as `/api/reachai/embed`.
   - Configure `projectCode`, `agentId`, and a `tokenProvider` that calls the business gateway token broker. Use the already provisioned page copilot Agent `keySlug` for `agentId`.
   - For automatic page and activity awareness, set `pageAwareness: true` once in the shared layout. Review the summary and one-turn detail previews against representative screens and mark sensitive areas with `data-reachai-private`. No per-screen page key or action registration is needed for this read-only context. On logout or user changes, destroy the chat. Project administrators can supply project background in Project Details.
   - Read `pageKey`, `pageInstanceId`, `route`, and `origin` from the `@reachai/embed-chat` `tokenProvider` context and forward them unchanged through the business token broker. The SDK reuses the same Page Bridge identity for Chat Session creation and page actions.
   - For an SPA whose Page Workflow can target another registered page, configure the documented `createEafPageBridge({ onNavigate })` adapter. Validate the requested target against the business route registry, use the normal router to navigate, then call `chat.rebindPage({ bridge, page })` from the target page only after its actions are registered. Do not register or hard-code the reserved navigation action key, session id, or navigation request id; the public SDK owns those details.
   - Never generate a fallback `pageInstanceId` in the token provider or business broker. A replacement UUID may make token exchange pass while causing Chat Session or Page Action identity mismatch.
   - Import `@reachai/embed-chat/style.css`, mount one visible global launcher, and keep the SDK's visible-first Token state: Token Broker pending/failure must remain visible and retryable instead of being replaced by a business-side hidden failure.
   - Do not reuse the business login token for ReachAI chat session or message calls. Use the broker-returned short-lived embed token for `/api/reachai/embed/**`, `/api/embed/chat/sessions`, and message APIs.
   - Chat message calls must use `POST /api/embed/chat/sessions/{sessionId}/messages` or the `/messages/stream` variant with body `{ "message": "..." }`.
   - Do not send ReachAI chat requests as `{ "content": "..." }`, `{ "text": "..." }`, or `{ "question": "..." }`; map any business UI field to `message` at the ReachAI API boundary.
   - Chat responses are wrapped ApiResult objects. Top-level `code`/`message` describe transport status only; never render top-level `message: "success"` as the assistant reply. Render `data.answer` first, with old-shape fallback only under `data.reply`, `data.message`, or `data.content`.
   - Embed SSE ends with `message.completed`; there is no `done` event.
   - See `references/platform-apis.md` for ApiResult vs bare JSON response shapes and `apiBase` rules.
   - Treat `data.metadata.pageActionQueue` as the preferred UI/Page Action queue. Treat `data.uiRequest` and `data.uiRequest.extension.pageActionRequest` as compatible single-action instructions. Execute them through the page bridge and report each request id back to `/api/embed/chat/sessions/{sessionId}/page-actions/{requestId}/result`; do not only render `data.answer`.
   - When the selected business page needs Page Actions, read `references/page-action-contract.md`. For Angular, reuse `references/angular-page-action.md` and `templates/angular/` rather than inventing a second bridge protocol.
   - The optional helper can scaffold the Angular bridge without overwriting existing files:
     `powershell -File scripts/reachai-page-actions.ps1 -Mode scaffold-angular -FrontendRoot <frontend> -PageKey <pageKey>`.
     Adapt the generated registry example to the page's real component methods. Scaffolding is not runtime verification.
   - Verify static alignment of the bridge, page key and expected action keys. On Windows the optional helper is
     `powershell -File scripts/reachai-page-actions.ps1 -Mode verify-static -FrontendRoot <frontend> -PageKey <pageKey> -ActionKeys <keys>`;
     on other systems inspect the same source registrations with available search tools instead.
     A static PASS proves only source alignment; use an authenticated browser and a fresh Embed session before reporting runtime PASS. Use only an existing authorized business-system test session or account supplied outside ReachAI. If none is available, keep `browserVerification` null and report browser acceptance as `NOT RUN`; never fabricate evidence or place login credentials in task artifacts.
   - Cache embed tokens only until before their `expiresIn` boundary. If a session or message request returns `embed token is expired`, clear the cached embed token, call the broker again, and retry once.
10. Run the smallest meaningful verification commands for the touched backend, gateway, and front-end modules.
11. After local compile/config succeeds, use `reachai_business_system_sdk_access_check` with the project ID for a platform check, or explain why a live check cannot run. In an independently authenticated manifest flow, the manifest's `sdkAccessCheckUrl` remains available.
   - Interpret the platform SDK self-check separately: `CODE_READY` requires observed Starter registration, `RUNTIME_READY` requires a fresh instance heartbeat, and `SDK_CALLBACK_READY` requires a successful signed callback plus a received capability snapshot.
   - For an active onboarding task, after `CODE_READY` and `RUNTIME_READY` are observed, call `reachai_ai_coding_task_verify` with the taskId and `verificationKey=SDK_SYNC`. It is project-scoped, requires a RUNNING task, and records a verification event.
   - For a non-task manifest flow, use manual SDK sync in the project's 业务能力 → 接入与变更; do not invent project-key or public trigger endpoints.
   - The SDK self-check does not prove browser acceptance. Task readiness `E2E_READY` remains pending until ReachAI observes an authorized Embed session, user message and assistant reply created after the current task started. The session may come from the real browser SDK or from `reachai-doctor --mode e2e` using a business-supplied test Authorization/Cookie; doctor never mints or mocks the business identity. This proves only the authorized conversation protocol: declared Workflow capability nodes and Page Actions need their own exact-Trace / real-browser evidence in the Page Workbench. Final launcher visibility and interaction quality remain user acceptance items.
   - A computed SDK sync callback target is not proof of connectivity. The actual task-scoped or console sync must distinguish unreachable host/timeout, business-auth or CSRF 401/403, route/context-path 404/405, and Starter signature rejection.
12. Follow `protocolGuide.eventStateRules` and use `reachai_ai_coding_task_event` for real STARTED and PROGRESS events. In WAITING_USER, PROGRESS preserves the state and open questions. Use `reachai_ai_coding_task_ask` for blocking ambiguities and `reachai_ai_coding_task_questions` to read answers; send RESUMED only after all answers. Validate against the task-context JSON Schema, then submit exactly one logical result through `reachai_ai_coding_task_artifact` with its declared contract, artifact key and client event ID. Do not invent success evidence.
13. Report changed files, commands run, results, SDK sync verification status, the observed SDK sync callback target, its route/login/CSRF handling, optional scan package choices, gateway route/token broker status, front-end integration status, and whether the user-scoped secret still needs to be configured.

## Continuous Module & Page Bridge Onboarding

To ensure employees' AI tools (such as WorkBuddy) and the embedded assistant can operate across real business modules end-to-end, maintain the project's lightweight onboarding checkpoint throughout the lifecycle:

1. **Resume Check First**: At the start of any new or resumed conversation, call `reachai_onboarding_checkpoint(projectCode)` first. If a checkpoint exists, honor its saved `stage`, `repoContext`, user-confirmed `modules` selection, and resolved `pendingRiskItems`, continuing directly from the breakpoint without re-scanning completed modules.
2. **Base Connectivity Heartbeat**: While installing the SDK, gateway routes, business identity bridge, and global front-end Embed/Page Bridge host, report concise Chinese progress logs with `reachai_onboarding_checkpoint_report(stage="CONNECTING")`. Never include tokens, passwords, or raw source files.
3. **Full-Repo Module Discovery & Scale-Aware Dual-End Selection**: Immediately after SDK registration and live instance heartbeat pass, statically scan all front-end routes/pages and back-end business services/controllers (without modifying unselected business code). Automatically place authentication, menu/dictionary plumbing, and destructive admin endpoints into `excludedItems`. Report the complete candidate inventory (modules + route pages + backend API inventory) via `reachai_onboarding_checkpoint_report(stage="SELECTING_MODULES", modules=..., excludedItems=...)`:
   - **Small project threshold** (`≤ 6` core modules, `≤ 15` pages, AND `≤ 30` candidate backend APIs): default `selected=true` on all candidate modules and recommend one-shot full onboarding.
   - **Large project** (exceeds any threshold above): still report the complete scanned module/page/API inventory so the workbench shows all discovered pages (unselected pages are displayed as 「该页面未接入」), but default `selected=true` (and `recommended=true`) ONLY on `2–3` high-value, read-first core pilot modules (keeping the initial batch around `≤ 10` pages / `≤ 20` APIs) and set `selected=false` on the remaining modules.
   - Present the list concisely in chat and call `reachai_onboarding_await_decision` so the developer can confirm either in chat or by clicking module cards on the ReachAI Project Onboarding Workbench.
4. **Low-Interruption Scoped Retrofit & Incremental Expansion**: Once scope is confirmed, retrofit **ONLY** the selected / newly queued (`status=QUEUED`) modules — **never generate `@ReachCapability` annotations or Page Bridge code for unselected scanned-only modules, and never regress already `OPENED` modules during incremental batches**:
   - **Complete every selected module, including incremental repairs.** Inventory operations independently of implemented tools from routes, UI actions, controllers and services. For each original use case report `modules[].operations[]` with a stable key, title, source (method or path), pageKey and actionKey when present, capability (same-module name), and parameters (all equivalent tool inputs for filters including zero-valued statuses, pagination, sorting, detail and date range). Preserve needed count and pagination metadata. Do not infer coverage from the number of annotations. Cover all registered actions and pages. Inventory sensitive and unsupported operations with an explicit excludeReason instead of a capability. Do not expose login, private fields, bypasses or destructive endpoints. Review writes under existing policy.
   - Read back `coverage.items` via reachai_onboarding_checkpoint and fix missing inventory, mappings, contract or input gaps. When repairing previously opened modules, preserve the existing release and use expectedRevision without resetting stage. Retain every previously declared method and page in replaced lists. Verify the employee publication, role decisions and real business responses separately. Page registration alone never grants page execution. Verify an actual filtered list including an empty result, a non-first page and denied identity.
   - By default wire all applicable actions on every selected screen, including incremental updates. Reuse actual filters, sorting, pagination, details and drafts. Await rendering before returning. Supply pages[].actions with targetAlias, SDK metadata.implementationRef and permissionKey, input property titles and paired enum/x-enumLabels including zero. Have a publisher review selected reads. Enable businessDiscovery.pages and actions in a reviewed draft for legacy agents. Keep writes protected. Follow references/page-action-contract.md.
   - Register standard `Page Bridge` actions on each selected business page (`setFilters`, `search`, `readTable`, `openItem` for list pages; `readForm`, `fillDraft`, `submitForm` with `confirmRequired=true` for form/order pages).
   - Declare matching back-end capabilities using `@ReachCapability` facade classes (the current unified backend exposure mode) with accurate `READ` / `WRITE` / `IRREVERSIBLE` side effects and verified business identity propagation.
   - Only pause with `stage="AWAITING_RISK_CONFIRM"` and `pendingRiskItems` if you encounter an ambiguous sensitive write endpoint (such as bypassing approval workflows); accept the developer's answer from either chat or `reachai_onboarding_await_decision`.
5. **Ready to Open & Incremental Continuation**: After local compilation, tests, and `SDK_SYNC` pass for the current batch's selected modules, report `reachai_onboarding_checkpoint_report(stage="READY_TO_OPEN", syncPagesToCatalog=true)` and direct the developer to click **「确认并开放使用」** on the ReachAI Project Onboarding Workbench. For large projects with remaining scanned-only modules, the developer can click **「继续接入剩余模块」** on the workbench anytime to queue the next incremental batch.

## References

- For exact Java SDK signatures, read `references/java-sdk-api-reference.md`;
  then use `references/java-sdk-access.md` for placement, configuration and
  runtime boundaries.
- For C# ASP.NET Core, use `references/dotnet-sdk-access.md` and the `csharp` artifact in the manifest.
- For Python FastAPI, use `references/python-sdk-access.md` and the `python` artifact in the manifest.
- For Node.js Express, use `references/node-sdk-access.md` and the `node` artifact in the manifest.
- For platform API contracts, read `references/platform-apis.md`.
- For browser SDK public types and the minimal integration, read `references/embed-chat-quick-reference.md`.
- For Spring Cloud Gateway, Nginx and Kong authentication boundaries, read `references/gateway-examples.md` and reuse the copy-ready files under `examples/gateway/`.
- For credential handling and prompt safety, read `references/security.md`.
- For Page Bridge and action safety, read `references/page-action-contract.md`.
- For Angular Page Action integration, read `references/angular-page-action.md`.
- For ready-to-copy snippets, use files under `templates/`.
- For an optional local verification helper, run `scripts/verify-reachai-access.py`.
- For layered static/runtime onboarding diagnostics, run `node scripts/reachai-doctor.mjs --mode static --business-root <repo>` and then `node scripts/reachai-doctor.mjs --mode runtime --manifest-url <onboardingManifestUrl>` after services are available. For `/api/ai-coding/projects/**`, put the project AI Coding key in the current process environment variable `REACHAI_AI_CODING_KEY`; never pass the key as a command-line argument. Use `--ai-coding-key-env <name>` only when the repository already uses another secret environment variable name.
- For non-interactive authorized conversation verification, let the business system provision a least-privilege test account/token outside ReachAI. Put the complete business Authorization value in `REACHAI_E2E_AUTHORIZATION` or the business Cookie header in `REACHAI_E2E_COOKIE`, then run `node scripts/reachai-doctor.mjs --mode e2e --broker-url <business-origin>/api/reachai/embed-token --embed-api-base <business-origin>/api/reachai/embed --agent-id <provisioned-key-slug> --page-key <page-key> --route <route>`. Never put authorization values on the command line or into task events/artifacts. `EMBED_CONVERSATION_E2E=PASS` proves only the authorized broker/proxy/session/message protocol; doctor deliberately leaves `WORKFLOW_CAPABILITY_E2E` and `PAGE_ACTION_BROWSER_E2E` as `PENDING` until real intent and real browser evidence are available. It does not prove launcher visibility.
- On Windows, `scripts/set-reachai-registry-secret.ps1` optionally stores a hidden-input secret in the current user's environment without printing it; start a new terminal/process before launching the business service. On other systems, use the business system's secret manager or protected runtime environment without printing or committing the value.
- For optional Angular Page Action scaffolding/static alignment, run `scripts/reachai-page-actions.ps1`.

## Output Contract

End with:
- Files changed.
- Dependency/configuration summary.
- Gateway route and embed token broker summary.
- Front-end embed/chat integration summary.
- SDK sync verification, current business method/API source status, and capability declarations prepared.
- Verification commands and results.
- Whether `REACHAI_REGISTRY_APP_SECRET` still needs to be configured outside the repository.
- Task id, whether progress/questions were written back, and the submitted artifact key.
