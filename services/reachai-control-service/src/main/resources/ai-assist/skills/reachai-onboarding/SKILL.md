---
name: reachai-onboarding
description: Connect a Java, C#, Python, Node.js, Go or PHP business system to ReachAI. Set up SDK registration and heartbeat, optionally add the identity bridge and embedded chat, or handle a separately requested business resource batch.
---

# ReachAI Onboarding

## Choose the requested work

- **System access (default)**. A request to connect a system or install the SDK, including `PROJECT_ONBOARDING`, ends with registration, heartbeat and any requested identity, embedded chat or common Page Bridge setup. Use `/registry/projects/{projectCode}/sdk-access`. Never start a resource batch, discover modules, declare or sync methods, import APIs, register pages/actions, extract semantics, or publish resources as part of this task. Existing resource checkpoints do not change its scope.
- **Business resources (explicit request only)**. Read [business resource onboarding](references/business-resource-onboarding.md) and use 业务资源管理. Skip the system workflow for a resource-only request. Use existing resource tools for an individual change and the resource checkpoint for a batch.
- **Both explicitly requested**. Complete and report system access first. Then continue the authorized resource request in the same conversation using the separate guide and batch. Never include resource progress in the system task. Preserve scope decisions and required human reviews.

## Operating Rules

Treat the current business repository as the source of truth. Inspect its language, project layout, runtime version, configuration, existing controller/service boundaries, and test commands before editing. For Java inspect Maven and Spring Boot; for C# inspect .NET/ASP.NET Core projects and their authentication setup.

For a PROJECT_ONBOARDING task, the `reachai_ai_coding_task_context` response contains project details, `domainContext.sdkArtifacts`, `domainContext.gatewayChecklist`, and `domainContext.implementationGuidance`. Use those task-scoped fields wherever the instructions below refer to the onboarding manifest. Independently authenticated project-key flows may use their supplied manifest instead.

For a C# ASP.NET Core project, use `references/dotnet-sdk-access.md` and identify the `csharp` artifact by its `language`/`packageName`. Independently authenticated project-key flows may request the manifest with `?language=csharp`. Follow the C# reference for backend installation, configuration, identity and registration. Steps 3–5 and Spring-specific details in steps 7–8 below apply only to Java; follow the language-neutral gateway, browser, verification and reporting requirements for both languages. Do not add Maven dependencies or Spring configuration to a C# project.

For a Python FastAPI project, read `references/python-sdk-access.md` and select the Python artifact from the task context. Independently authenticated project-key flows may request the manifest with `?language=python`. Steps 3–5 and Spring-specific details in steps 7–8 apply only to Java; retain the shared browser, gateway, verification and reporting requirements. Do not add Maven or ASP.NET dependencies to a Python application.

For a Node.js Express project, read `references/node-sdk-access.md` and select the Node artifact from the task context. Independently authenticated project-key flows may request the manifest with `?language=node`. Use the verified Node artifact and the business system’s authenticated session and authorization; do not add Spring or ASP.NET dependencies. Shared gateway, browser, verification and reporting requirements still apply.

For a Go application, read `references/go-sdk-access.md` and select the Go artifact from the task context. Independently authenticated project-key flows may request the manifest with `?language=go`. Install the verified source archive by a local module replacement, not by guessing a public Go module proxy or requiring a ReachAI checkout. Use the business system's authenticated session and authorization. Shared gateway, browser, verification and reporting requirements still apply.

For a PHP application (native PHP, Laravel or ThinkPHP), read `references/php-sdk-access.md` and select the PHP artifact from the task context. Independently authenticated project-key flows may request the manifest with `?language=php`. Install the verified zip through a Composer artifact repository, not by guessing a Packagist package. PHP-FPM has no background thread: registration and heartbeat run from the CLI (cron or a supervised loop), not inside web requests. Use the business system's authenticated session and authorization. Shared gateway, browser, verification and reporting requirements still apply.

凡是写入 ReachAI 或展示给业务用户的名称、标题、描述、说明、System Prompt、节点名称、审计原因、进度和结果，默认使用清晰的简体中文。不要仅因 API、Schema 或字段名为英文就生成英文业务文案。Token、MCP、AI、Agent、Supervisor、Workflow、Tool、API、SDK 等熟知专业术语，以及 keySlug、toolName、代码、路径、枚举值、协议字段和技术标识可保留英文；必要时使用“中文名称（英文术语）”。不要翻译或改写技术标识。

Never paste, print, or commit the registry app secret. Use the environment variable named by the manifest: normally `REACHAI_REGISTRY_APP_SECRET` for Java, `ReachAI__AppSecret` for C# ASP.NET Core, and `REACHAI_APP_SECRET` for Python, Node, Go or PHP when directly injecting credentials. Enrollment may instead use the relevant SDK's protected credential store.

For a PROJECT_ONBOARDING task, use the original ReachAI platform MCP connection. Read `reachai_guide` for `project-onboarding` or `project-workbench-onboarding`. Match the repository and project with `reachai_projects_list`. For a new or pending project obtain `reachai_onboarding_resources`, reuse valid credentials or request enrollment with `reachai_onboarding_enrollment_request`. Reissuing invalidates the previous token. Once approved, protect the token returned by `reachai_onboarding_enrollment_execute` and complete registration before starting a task. For a registered project start or resume `reachai_project_onboarding_start` and read `reachai_ai_coding_task_context` on the bound connection. Request `embedChat=true` only when embedded chat is in scope. It defaults to false. Respect the fixed scope of an existing task. Never ask for a task token or activation code.

Use only gateways listed by the server. Look up the permitted operation's `executor` and `inputSchema` in `reachai_catalog` or `reachai_tool_schema`. Pass the operation name as `tool` and its parameters inside `arguments`. Use `reachai_read` for queries and check `writeEffect` before using `reachai_write_draft`. Follow the platform approval procedure in `references/platform-apis.md` for operations requiring `reachai_approval`.

Separate project/Workflow AI Coding APIs under `/api/ai-coding/projects/**` and `/api/workflows/**/ai-coding/**` can still use the explicit project `aiCodingKey` when the user independently supplies one. Send it as `X-ReachAI-AiCoding-Key`; never put it in a URL, browser bundle, task artifact, or progress event.

Prefer minimal, reviewable changes:
- Add ReachAI dependencies only to the modules that need them.
- Put `reachai-spring-boot2-starter` in the runnable Spring Boot application module.
- Do not use the ReachAI platform base URL as a Maven repository or npm registry. Manifest/skill/self-check URLs are not Maven/npm repositories.
- Unique recommended Java SDK install (no ReachAI source checkout): with Node.js 18+, a JDK and Maven available, read the absolute Java entries in the onboarding manifest's `sdkArtifacts`, expand `{skillExtractDir}` in each `installCommandTemplate`, and run `reachai-capability-sdk` before `reachai-spring-boot2-starter`. The cross-platform `scripts/install-java-sdk.mjs` downloads the declared JAR and standalone consumer POM, verifies both declared SHA-256 values, and installs them into the business system's Maven local repository. Fail if a URL or hash is absent or mismatched; do not guess another URL and do not require access to the ReachAI repository.
- Only when embedding chat, use the recommended Embed SDK install (no ReachAI source checkout): read `sdkArtifacts` for `@reachai/embed-chat`, extract this Skill zip anywhere, then run the expanded `installCommandTemplate` from the business frontend directory that contains `package.json`. The bundled `scripts/install-embed-chat.mjs` verifies `integritySha256`, copies the tgz to the stable repo-local `vendor/reachai/` directory, replaces the exact installed package directory, and records `.reachai-artifact-sha256`. Re-run this installer whenever a SNAPSHOT artifact checksum changes; `npm install --force` alone does not prove that a same-version file dependency was refreshed. `reachai-doctor --mode static` reports `EMBED_SDK_ARTIFACT_MATCH`. Never run `npm install` directly against a temporary Skill extract path, and never leave `%TEMP%`, `.cursor`, `.trae` or another machine-specific absolute path in `package.json` / lockfiles. Authenticated `downloadUrl` needs auth headers that npm cannot send, so prefer this Skill-bundled installer.
- Do not invent dependency download paths such as `/repository/**`, `/maven/**`, `/repository/maven/**`, `/api/embed/sdk`, or `/npm/**`. Do not use `cd ai-admin-front && npm run build:sdk` as the business-project install path.
- Gateway checklist is a top-level `gatewayChecklist` object list on the onboarding manifest (`id`, `description`, `required`, `verificationHint`, `failureImpact`). See `references/java-sdk-access.md`.
- Avoid changing unrelated business logic, package structure, formatting, or dependency versions.
- When the requested integration includes a code-owned Agent or Workflow, follow the Spring Bean, review, publication and runtime binding example in `references/java-sdk-access.md`. The Starter registers these explicit definitions at startup. Add the optional `reachai-workflow-jvm` artifact only for a JDK 17+ embedded host.
- For new Java installations explicitly set `reachai.capability.sync-on-startup: false` and use `ANNOTATED_ONLY`. Preserve existing declarations, sync policy and service partitions on upgrades. Never add a placeholder method or upload an empty snapshot for verification.

## System access workflow

1. For an onboarding task read the required resources and task state. When beginning work in `READY`, send `STARTED` once with a unique `clientEventId` and verify `RUNNING` via `reachai_ai_coding_task_context`. Resume a running task from its task context. For a standalone project-key flow, read the explicitly supplied onboarding manifest URL.
2. Download this skill package if it is not already installed, then read the reference files only as needed.
3. Detect the project layout:
   - Maven root and child modules.
   - Java source level.
   - Spring Boot version.
   - Each runnable application module and its replicas.
   - Existing `application.yml`, `bootstrap.yml`, profile-specific config, or config-center conventions.
   - Existing Spring Security, Sa-Token, Shiro, custom login interceptors, CSRF rules, gateway routes, and ingress/firewall boundaries that can affect the inbound SDK sync callback.
4. Resolve and add dependencies using the manifest `sdkArtifacts`, `references/java-sdk-access.md`, and `templates/pom-dependencies.xml`. Platform artifact links are the default when no corporate Maven publication exists.
5. Add configuration using `templates/application-reachai.yml`. Retain the template’s disabled startup sync for a new system. Set `reachai.project.base-url` to an address reachable from ReachAI. Loopback works when both services share the same network namespace.
   - For one portal with several runnable Java services (e.g. `common`, `hr`, `quality`, `safety`), share one `reachai.project.code` (`projectCode`), embedded copilot, MCP entry point and business glossary. Only the first service consumes the one-time `enrollment-token`. Supply the same project `appKey` / `appSecret` to the others through a protected store or environment.
   - Give each service a stable, unique `reachai.project.service-code` matching `[a-z0-9][a-z0-9._-]{0,63}` (e.g. `quality-service`), its ReachAI-reachable `reachai.project.base-url` and its own `reachai.project.context-path`. Replicas share a service code. Keep `@ReachCapability` names unique across the project. Single-service deployments omit `service-code` to preserve protocol v1 behavior.
6. Check the configured identity bridge against the authenticated host session if requested. Do not register any business methods or enable page actions.
7. Inspect the relevant business gateway boundary. Prepare routes for the selected SDK without triggering a discovery request.
   - Spring Cloud Gateway, Nginx, backend-for-frontend, or front-end dev proxy configuration.
   - Existing authentication headers and current-user extraction.
   - Whether a server-side token broker already exists.
   - Whether the configured `base-url` and `context-path` point to the expected service. A configured path is not evidence of a successful callback.
8. Configure applicable SDK traffic. Only add embed routes and a token broker if chat was requested.
   - Route ReachAI capability traffic to the business service and preserve `X-ReachAI-Invocation-Token`, `X-ReachAI-Trace-Id`, `X-ReachAI-Run-Id`, and the business identity headers required by the service.
   - If `reachai.project.base-url` points to a gateway or ingress, route `/reachai/registry/**` to the business service that contains `reachai-spring-boot2-starter`. Preserve `X-ReachAI-App-Key`, `X-ReachAI-Timestamp`, `X-ReachAI-Nonce`, and `X-ReachAI-Signature`.
   - Let `POST /reachai/registry/capabilities/sync` bypass normal business login/JWT filters and CSRF so the request reaches the Starter controller. Apply the equivalent exclusion for Spring Security, Sa-Token, Shiro, or custom interceptors. Do not remove authentication from the endpoint: the Starter must still validate the ReachAI registry signature and return 401 for invalid requests.
   - Treat this callback as server-to-server traffic. CORS is irrelevant; restrict network exposure to the ReachAI service or trusted network when infrastructure supports it.
   - **For embedded chat only**, expose a front-end token endpoint such as `/api/reachai/embed-token`. Skip the remaining embed steps and continue at step 10 for registration alone.
   - Implement the token endpoint server-side with the Starter-provided `ReachAiEmbedTokenClient`. Business code maps the current authenticated user to `ReachAiEmbedPrincipal` and forwards the SDK-owned page identity; the client owns project signing, transport, and wrapped `data.token` parsing.
   - Keep `/api/reachai/embed-token` on the normal business login token path. It reads the current business user and exchanges that identity for a ReachAI embed token.
   - Add the gateway authentication whitelist or dedicated security chain for `/api/reachai/embed/**`. This path carries ReachAI embed tokens, so business OAuth/JWT filters must not validate it as a business login token; forward `Authorization: Bearer <embedToken>` unchanged to ReachAI.
   - In Spring Security WebFlux / OAuth2 Resource Server, `permitAll()` on `/api/reachai/embed/**` is not enough by itself: the resource server can still try to authenticate the `Bearer <embedToken>` before routing and return 401. Add a higher-priority `SecurityWebFilterChain` with `securityMatcher(ServerWebExchangeMatchers.pathMatchers("/api/reachai/embed/**"))` that permits all and does not enable `oauth2ResourceServer()` for that matcher.
   - Inspect whitelist/anonymous filters that remove or rewrite JWT headers, such as `IgnoreUrlsRemoveJwtFilter`, `RemoveJwtFilter`, `RemoveRequestHeader=Authorization`, or security filters that call `mutate().header("Authorization", "")`. Do not apply that header-clearing behavior to `/api/reachai/embed/**`; skipping business authentication must still preserve the embed token `Authorization` header.
   - If Spring Cloud Gateway proxies `/api/reachai/embed/**`, dedupe duplicate CORS response headers when both the gateway and ReachAI write them. A typical route filter is `DedupeResponseHeader=Access-Control-Allow-Origin Access-Control-Allow-Credentials, RETAIN_FIRST`.
   - For a PROJECT_ONBOARDING task, `reachai_project_onboarding_start` with `embedChat=true` initializes a new assistant with no business tools only when needed. Existing published versions remain unchanged. Unpublished drafts require their own review and publication. Authorize business tools separately. For chat, use `domainContext.implementationGuidance.projectCopilotKeySlug` as the front-end `agentId`. Verify the project Agent is available before browser acceptance; report any missing provisioning. Do not request or embed a project-level AI Coding key.
   - Only for explicitly requested provisioning in an independently authenticated manifest flow, `manifest.agentProvisioning.provisionAgentUrl` remains available to an AI coding tool, local shell, or server-side integration. It reuses an existing ACTIVE config and initializes defaults only when no config exists. An unpublished draft without an ACTIVE config returns 409: read and review the draft through Agent AI Coding instead of overwriting or automatically publishing it. After a timeout or failed publication, read current state before any retry; identity creation, config save and publication are separate steps. It does not create a placeholder Workflow.
   - Write only the supplied project copilot key slug into browser configuration. Never write an internal Agent id or any credential.
   - Do not call provisioning from browser runtime code, and do not expose `aiCodingKey` to the business front end.
   - Do not ask the business user to manually create, choose, or configure the page copilot Agent during SDK onboarding.
   - Treat that Agent as the single embedded page copilot entry. AgentScope Supervisor uses the conversation plus page context to select zero, one, or multiple published Workflows from the Agent config's Workflow-as-Tool allow-list.
   - Never move `appSecret` into browser code.
9. Only for embedded chat, add or update the business front-end integration:
   - Add the ReachAI chat/embed entry in a real business page or shared shell, not only in documentation.
   - Mount the launcher only after the authenticated application shell is ready. Do not initialize it on login, logout, silent-refresh, OAuth callback, or public routes. If authentication is lost, destroy the chat client before redirecting; an unauthenticated Token Broker request from an auth page is a defect, not runtime proof.
   - Keep provisioning out of browser code. Use the task’s `projectCopilotKeySlug` or the independently authorized manifest flow’s provisioned `agent.keySlug` as `agentId`.
   - Use `@reachai/embed-chat` for browser embedding when available. Configure `apiBase` as the ReachAI platform origin by default; if the browser uses a gateway prefix, set `embedPathPrefix` such as `/api/reachai/embed`, or set `apiBase` directly to a recognized embed root such as `/api/reachai/embed`.
   - Configure `projectCode`, `agentId`, and a `tokenProvider` that calls the business gateway token broker. Use the already provisioned page copilot Agent `keySlug` for `agentId`.
   - Only if requested, for automatic page and activity awareness, set `pageAwareness: true` once in the shared layout. Review the summary and one-turn detail previews against representative screens and mark sensitive areas with `data-reachai-private`. No per-screen page key or action registration is needed for this read-only context. On logout or user changes, destroy the chat. Project administrators can supply project background in Project Details.
   - Read `pageKey`, `pageInstanceId`, `route`, and `origin` from the `@reachai/embed-chat` `tokenProvider` context and forward them unchanged through the business token broker. The SDK reuses the same Page Bridge identity for Chat Session creation and page actions.
   - Never generate a fallback `pageInstanceId` in the token provider or business broker. A replacement UUID may make token exchange pass while causing Chat Session or Page Action identity mismatch.
   - Import `@reachai/embed-chat/style.css`, mount one visible global launcher, and keep the SDK's visible-first Token state: Token Broker pending/failure must remain visible and retryable instead of being replaced by a business-side hidden failure.
   - Do not reuse the business login token for ReachAI chat session or message calls. Use the broker-returned short-lived embed token for `/api/reachai/embed/**`, `/api/embed/chat/sessions`, and message APIs.
   - Chat message calls must use `POST /api/embed/chat/sessions/{sessionId}/messages` or the `/messages/stream` variant with body `{ "message": "..." }`.
   - Do not send ReachAI chat requests as `{ "content": "..." }`, `{ "text": "..." }`, or `{ "question": "..." }`; map any business UI field to `message` at the ReachAI API boundary.
   - Chat responses are wrapped ApiResult objects. Top-level `code`/`message` describe transport status only; never render top-level `message: "success"` as the assistant reply. Render the assistant text from `data.answer`.
   - Embed SSE ends with `message.completed`; there is no `done` event.
   - See `references/platform-apis.md` for ApiResult vs bare JSON response shapes and `apiBase` rules.
   - When installing a shared Page Bridge host, leave page-specific registrations to business resources. Let the Embed SDK handle `data.metadata.pageActionQueue`. It obtains confirmation, claims the request, invokes the bridge and posts the receipt. Never execute the same action separately.
   - Use an existing authorized business-system test session or account supplied outside ReachAI. If none is available, keep `browserVerification` null and report browser acceptance as `NOT RUN`. Never fabricate evidence or put login credentials in artifacts.
   - Cache embed tokens only until before their `expiresIn` boundary. If a session or message request returns `embed token is expired`, clear the cached embed token, call the broker again, and retry once.
10. Run the smallest meaningful verification commands for the touched backend, gateway, and front-end modules.
11. After local compile/config succeeds, use `reachai_business_system_sdk_access_check` with the project ID for a platform check, or explain why a live check cannot run. In an independently authenticated manifest flow, the manifest's `sdkAccessCheckUrl` remains available.
   - For system access check platform-observed `CODE_READY` (registration) and `RUNTIME_READY` (fresh heartbeat). Compare expected services against online instances. Resource sync diagnostics are independent. Never trigger a signed inventory sync to satisfy system access.
   - The SDK self-check does not prove browser acceptance. For embedded chat, task readiness `E2E_READY` remains pending until ReachAI observes an authorized Embed session, user message and assistant reply created after the current task started. The session may come from the real browser SDK or from `reachai-doctor --mode e2e` using a business-supplied test Authorization/Cookie; doctor never mints or mocks the business identity. This proves only the authorized conversation protocol: declared Workflow capability nodes and Page Actions need their own exact-Trace / real-browser evidence in the Page Workbench. Final launcher visibility and interaction quality remain user acceptance items.
12. Follow `protocolGuide.eventStateRules` and `references/platform-apis.md` for questions, lease renewal and final submission. Submit the final system report once with its required contract and truthful evidence. Stop here unless the user also explicitly requested business resources.

## References

- For exact Java SDK signatures, read `references/java-sdk-api-reference.md`;
  then use `references/java-sdk-access.md` for placement, configuration and
  runtime boundaries.
- For C# ASP.NET Core, use `references/dotnet-sdk-access.md` and the `csharp` artifact in the manifest.
- For Python FastAPI, use `references/python-sdk-access.md` and the `python` artifact in the manifest.
- For Node.js Express, use `references/node-sdk-access.md` and the `node` artifact in the manifest.
- For Go and PHP use `references/go-sdk-access.md` or `references/php-sdk-access.md` with the matching artifact.
- For platform API contracts, read `references/platform-apis.md`.
- For browser SDK public types and the minimal integration, read `references/embed-chat-quick-reference.md`.
- For Spring Cloud Gateway, Nginx and Kong authentication boundaries, read `references/gateway-examples.md` and reuse the copy-ready files under `examples/gateway/`.
- For credential handling and prompt safety, read `references/security.md`.
- For ready-to-copy snippets, use files under `templates/`.
- For layered static/runtime onboarding diagnostics, run `node scripts/reachai-doctor.mjs --mode static --business-root <repo>` and then `node scripts/reachai-doctor.mjs --mode runtime --manifest-url <onboardingManifestUrl>` after services are available. Runtime checks summarize registration and heartbeat. Rows marked `diagnosticOnly` retain independent results and never certify resources or embedded chat. For `/api/ai-coding/projects/**`, put the project AI Coding key in the current process environment variable `REACHAI_AI_CODING_KEY`; never pass the key as a command-line argument. Use `--ai-coding-key-env <name>` only when the repository already uses another secret environment variable name.
- Only for requested embedded chat, for non-interactive authorized conversation verification, let the business system provision a least-privilege test account/token outside ReachAI. Put the complete business Authorization value in `REACHAI_E2E_AUTHORIZATION` or the business Cookie header in `REACHAI_E2E_COOKIE`, then run `node scripts/reachai-doctor.mjs --mode e2e --broker-url <business-origin>/api/reachai/embed-token --embed-api-base <business-origin>/api/reachai/embed --agent-id <provisioned-key-slug> --page-key <page-key> --route <route>`. Never put authorization values on the command line or into task events/artifacts. `EMBED_CONVERSATION_E2E=PASS` proves only the authorized broker/proxy/session/message protocol; doctor deliberately leaves `WORKFLOW_CAPABILITY_E2E` and `PAGE_ACTION_BROWSER_E2E` as `PENDING` until real intent and real browser evidence are available. It does not prove launcher visibility.
- On Windows, `scripts/set-reachai-registry-secret.ps1` optionally stores a hidden-input secret in the current user's environment without printing it; start a new terminal/process before launching the business service. On other systems, use the business system's secret manager or protected runtime environment without printing or committing the value.

## Output Contract

End with:
- Files changed.
- Dependency/configuration summary.
- Gateway route and embed token broker summary.
- Front-end embed/chat integration summary.
- Registration, heartbeat, and any requested identity or embed verification, including what could not be verified.
- Verification commands and results.
- Whether `REACHAI_REGISTRY_APP_SECRET` still needs to be configured outside the repository.
- Task id, whether progress/questions were written back, and the submitted artifact key.
