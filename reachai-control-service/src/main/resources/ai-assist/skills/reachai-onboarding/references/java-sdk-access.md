# Java SDK Access

Use this reference after reading the onboarding manifest. For exact public
annotation members and Embed Token client constructors, first read
`references/java-sdk-api-reference.md`.

## Platform Response Shapes

| API family | `ApiResult`? | Read from |
| --- | --- | --- |
| Embed: token exchange, sessions, messages, page-actions | Yes | `data.xxx` |
| Agent provisioning | No | `agent.keySlug` |
| Access sessions, sdk-access-check, onboarding-manifest | No | top-level fields |

Do not default every platform API to `data.` or to top-level fields. See `references/platform-apis.md` for details.

## Module Placement

- Add `reachai-spring-boot2-starter` to the runnable Spring Boot application module.
- Add `reachai-capability-sdk` to every module that declares `@ReachCapability`, `@ReachParam`, or response DTO fields annotated with `@ReachOutput`.
- In a single-module service, both dependencies usually go into the root `pom.xml`.
- In a multi-module service, do not add the starter to pure API, DTO, or library modules.
- `reachai-spring-boot2-starter` includes Spring Boot 2 `spring.factories` and Spring Boot 3 `AutoConfiguration.imports` metadata. Its bytecode is Java 8-compatible; the business application manages its Spring dependency versions. Verify compatibility with the target application's build and run Boot 3 on the Java version required by that Boot release.

## Maven Dependencies

Use the versions from the manifest. If no manifest version is available, use the platform-provided template.

## Maven Artifact Resolution

Do not use the ReachAI platform base URL as a Maven repository. ReachAI exposes versioned artifact download APIs, not a Maven repository.

Do not add repository URLs or probe paths such as:
- `/repository/**`
- `/maven/**`
- `/repository/maven/**`

Resolve `reachai-capability-sdk` and `reachai-spring-boot2-starter` in this order:

1. Read the exact Java entries declared by the onboarding manifest's `sdkArtifacts`.
2. If `sourcePolicy` is `platform-artifact-download`, require `downloadUrl`, `integritySha256`, `pomDownloadUrl`, `pomIntegritySha256`, and `installCommandTemplate`.
3. Expand `{skillExtractDir}` and run the declared installer for `reachai-capability-sdk` first, then `reachai-spring-boot2-starter`. The installer downloads the JAR and standalone consumer POM to an isolated temporary directory, verifies both hashes, runs Maven `install:install-file`, and removes the temporary files.
4. A business repository's already configured corporate Maven publication may be used instead when it resolves the exact declared coordinate.

Do not require a ReachAI source checkout and do not run a ReachAI reactor build from the business repository. If any declared URL/hash is missing or mismatched, fail closed and report the manifest defect. Do not invent another platform URL.

The same rule applies to front-end packages: do not fetch a browser SDK from `/api/embed/sdk`, `/npm/**`, or any other guessed ReachAI platform path. Prefer the manifest `sdkArtifacts` entry and bundled installer for `@reachai/embed-chat`.

```xml
<dependency>
  <groupId>com.enterprise.ai</groupId>
  <artifactId>reachai-capability-sdk</artifactId>
  <version>${reachai.sdk.version}</version>
</dependency>
<dependency>
  <groupId>com.enterprise.ai</groupId>
  <artifactId>reachai-spring-boot2-starter</artifactId>
  <version>${reachai.sdk.version}</version>
</dependency>
```

Prefer an existing dependency-management pattern if the business repo already centralizes versions.

## Code-defined Workflow and Agent

Use explicit Spring Beans when the project owns the definition. Declare a
business method on its Spring service with `@ReachCapability`. For example,
`Refunds.quote` reads an order under the current employee and returns the
project's `RefundQuote` DTO. Mark the method `sideEffect = ReachSideEffectLevel.READ`
and `businessIdentityRequired = true` for this case.

```java
@Bean
public ReachWorkflow<String, RefundQuote> refundQuote(Refunds refunds) {
    return ReachWorkflow.define("refund-quote", String.class, RefundQuote.class)
            .name("退款试算").description("核算当前员工可查看订单的退款金额")
            .revision(1).step("quote", refunds::quote).build();
}

@Bean
public ReachAgent afterSales(ReachWorkflow<String, RefundQuote> refundQuote) {
    return ReachAgent.define("after-sales").name("售后助手")
            .description("查询订单可退金额").revision(1)
            .instructions("用户询问退款金额时，调用退款试算并说明依据。")
            .model("customer-service").workflow(refundQuote).build();
}
```

Import `com.enterprise.ai.reach.sdk.workflow.ReachWorkflow`,
`com.enterprise.ai.reach.sdk.agent.ReachAgent` and
`org.springframework.context.annotation.Bean`. Use a model alias already granted
to the project. The Starter registers the project, then submits the Workflow
and Agent beans as code-owned drafts. Repeated startup of the same revision
and definition is idempotent. Increase the definition's revision when it
changes. Open 代码 Agent 接入 in the project to check the model, Workflow and method
contracts. Have an authorized reviewer accept pending changes. Open the Workflow draft to inspect node
inputs and outputs, validate and publish it, then publish the Agent configuration
to pin its Workflow version. Make subsequent definition edits in Java.

For cloud execution, JDK 8+ callers bind the published MCP tool name with
`ReachAiPublishedTools.bind(workflow, publishedToolName)` on an application or
employee client. Use the employee client for an employee-scoped method. The
platform orchestrates the Workflow and the signed callback runs the Java
method in the business service. A JDK 17+ host can add the optional
`com.enterprise.ai:reachai-workflow-jvm` artifact and bind the same read-only
method chain with `new ReachJvmWorkflows(host).bind(workflow)`. Implement
`Host.authorize` against the authenticated business session and `Host.record`
for run events. In either case the business caller invokes `bound.run(input)`
and checks the result, including pending approval or failure. Select the
optional JAR and standalone POM from `optionalArtifacts` in the platform's
`/api/ai-assist/artifacts/manifest`. Run its installer after the core SDK,
using the two declared SHA-256 values.

## Spring Configuration

Add `reachai.registry`, `reachai.project`, and `reachai.capability` configuration to the active service configuration. Keep the app secret as an environment variable.

The starter registers the project and sends instance heartbeats. With `ANNOTATED_ONLY`, it also reports annotated method contracts after registration. The signed two-hop callback can be verified separately. An active `PROJECT_ONBOARDING` task uses `reachai_ai_coding_task_verify` with its taskId and `verificationKey=SDK_SYNC`. Console users trigger SDK sync from the project's **业务能力 → 接入与变更** or from a missing method in 代码 Agent 接入.

`reachai.project.base-url` is the business-system address as seen from the ReachAI server. It is not merely a browser URL or a local developer convenience. Do not keep `localhost`, `127.0.0.1`, or `::1` when ReachAI and the business service run on different machines, containers, or network namespaces.

## Explicit SDK Sync Boundary

ReachAI syncs business-owned methods and HTTP APIs within the configured packages. Exclude framework and infrastructure controllers from both task-scoped `SDK_SYNC` verification and console SDK sync.

Before writing optional `reachai.capability` scan boundary configuration:
- Identify the runnable application's real business package from the `@SpringBootApplication` class, business controller/service packages, and Maven module names.
- If the application class sits in a broad platform root package, do not use that root as the scan package. Choose narrower business packages instead.
- Prefer `reachai.capability.scan-mode: ANNOTATED_ONLY` for a curated capability surface. It registers only methods explicitly marked with `@ReachCapability`.
- Use `reachai.capability.scan-mode: ALL_CONTROLLERS` only when the user explicitly wants unannotated Spring MVC endpoints inferred as capabilities. `ALL_CONTROLLERS` remains the starter default for backward compatibility.
- Configure `reachai.capability.scan-packages` with business-owned packages only.
- Configure `reachai.capability.exclude-packages` for framework, platform, starter, generated, and third-party packages.
- If the business package cannot be determined confidently, stop and ask the user to choose from the candidate packages.
- Use `reachai.capability.sync-on-startup: false` for manual discovery. An onboarding task uses `reachai_ai_coding_task_verify` for its declared `SDK_SYNC` verification.

Prepare the inbound callback before explicit sync:
- ReachAI sends `POST {baseUrl}{contextPath}/reachai/registry/capabilities/sync` from the platform server to the online business-system instance.
- If `baseUrl` points to a gateway or ingress, route `/reachai/registry/**` to the service that contains `reachai-spring-boot2-starter`.
- Preserve `X-ReachAI-App-Key`, `X-ReachAI-Timestamp`, `X-ReachAI-Nonce`, and `X-ReachAI-Signature` through every proxy layer.
- Exclude this POST path from normal business-login/JWT authentication and CSRF. Apply the repository's actual Spring Security, Sa-Token, Shiro, or custom-interceptor pattern rather than pasting an unrelated framework example.
- Do not make the callback unauthenticated. `ReachCapabilitySyncEndpoint` verifies the registry signature using the configured project `appKey/appSecret`; missing or invalid signature headers must still return 401.
- CORS does not apply to this server-to-server callback. Prefer network restrictions that allow only ReachAI or the trusted internal network to reach it.

Recommended examples:

```yaml
reachai:
  capability:
    scan-beans: true
    scan-mode: ANNOTATED_ONLY
    scan-packages:
      - com.company.order
      - com.company.customer
    exclude-packages:
      - org.springframework
      - springfox
      - org.springdoc
      - com.enterprise.ai.reach
      - com.company.framework
      - com.company.platform
```

Do not set `scan-packages` to generic roots such as `com`, `com.company`, or a platform framework root unless the user explicitly confirms that all controllers under that root are business APIs.

## Optional Capability Metadata Preparation

Prepare capability declarations within the user's requested scope. A successful signed snapshot is required for task-level `SDK_CALLBACK_READY`; review accepted contracts in the business method/API owners before use. Tool definitions are derived projections, not a separate asset to publish manually.

Start with low-risk read-only methods:
- Query by id/code/name.
- List or search methods with simple request DTOs.
- Methods already exposed through a controller and covered by tests.

Avoid first-pass annotations on:
- Payment, deletion, approval, or mutation methods.
- Methods with unclear permissions or tenant boundaries.
- Methods that require interactive captcha, file upload, or long-running transactions.

## Annotation Style

Use stable capability names such as `contract.query` or `team.search`.

Always provide explicit `@ReachParam(name = "...")` for simple parameters, especially in JDK8 projects where compiler parameter names may not be retained.

For request DTOs, annotate important fields with `@ReachParam` so generated parameter metadata is useful for agents.

Use `@ReachOutput` only on response DTO fields that should be visible to later workflow nodes or agent reasoning. Do not put `@ReachOutput` on controller or service methods.

## Self-Check Readiness Levels

The SDK access check may return both detailed `checks` and summarized `readiness` levels:

- `CODE_READY`: ReachAI has observed a business instance register through Starter and the project access configuration is enabled.
- `RUNTIME_READY`: the business service has started with `REACHAI_REGISTRY_APP_SECRET` and SDK heartbeat is online.
- `SDK_CALLBACK_READY`: ReachAI has completed a signed SDK callback and received the resulting capability snapshot.

These platform SDK checks do not replace conversation or browser acceptance. The current AI Coding task exposes a separate `E2E_READY` gate, which passes only after ReachAI observes an authorized Embed SDK/doctor session, user message and assistant reply created after that task started. Doctor automation must use business-supplied test Authorization/Cookie from environment variables; it never mints a mock business identity. Client-reported booleans, screenshots and a successful SDK callback cannot replace server-side evidence, and protocol PASS does not prove launcher visibility.

## Gateway Route And Token Broker

SDK onboarding is not complete if the business gateway is untouched and the business front end has no safe token path.

Before changing gateway or front-end code, read the manifest's `embed` section:
- Call `agentProvisioning.provisionAgentUrl` from the AI coding tool, local shell, or server-side integration step when present. It reuses the project page copilot's ACTIVE config or initializes defaults when no config exists. An unpublished draft without an ACTIVE config returns 409 and requires review through Agent AI Coding; do not overwrite it or retry blindly. Save and publication are separate steps, so read current state after an unconfirmed result. It does not create a placeholder Workflow.
- Before Workflow attachment, read the target Agent context and send its `baseRevision` with an explicit `agentId` or `agentKeySlug`. A conflict requires reviewing changes before a new request; read Agent context again after success.
- Use the response `agent.keySlug` as the front-end `agentId`. Store only that key slug in business front-end configuration after provisioning succeeds.
- Create only business-meaningful Workflows. Use Workflow AI Coding to save a valid draft, call `POST /api/workflows/{workflowId}/ai-coding/publish` with `X-ReachAI-AiCoding-Key`, then add the published Workflow through `agentSupervisor.endpoints.workflowToolAttachUrlTemplate` so a new ACTIVE Agent config contains it.
- Do not call `agentProvisioning.provisionAgentUrl` from browser runtime code, and never put `aiCodingKey` in browser configuration or bundles.
- If provisioning is unavailable, prefer `agentProvisioning.defaultKeySlug`, then `agentSupervisor.globalAgentKeySlug`, then `embed.defaultAgentKeySlug`.
- Use `embed.defaultAgentId` only when no key slug is available.
- Treat `embed.allowedAgents` as the platform-approved list. Do not invent a new `agentId` in the business repo.
- Do not ask the business user to manually create, choose, or configure the page copilot Agent during SDK onboarding.

Inspect the repository for the real gateway boundary:
- Spring Cloud Gateway `application.yml` / `bootstrap.yml` routes.
- Nginx or ingress configuration.
- Backend-for-frontend routes.
- Vite, Angular, or Webpack dev proxy used by the business UI.

Add the smallest route changes required for the current architecture:
- ReachAI invocation traffic must reach the business service endpoint that exposes SDK capabilities.
- ReachAI manual SDK sync traffic must reach `POST /reachai/registry/capabilities/sync` on the Starter service. When the registered `base-url` is a gateway, add `/reachai/registry/**` to the route instead of routing only `/reachai/capabilities/**`.
- Preserve `X-ReachAI-Invocation-Token`, `X-ReachAI-Trace-Id`, `X-ReachAI-Run-Id`, and the business authentication headers required by the service.
- Preserve the registry callback headers `X-ReachAI-App-Key`, `X-ReachAI-Timestamp`, `X-ReachAI-Nonce`, and `X-ReachAI-Signature`.
- Do not trust ordinary context headers such as `X-ReachAI-*` as the only authorization signal for business APIs.
- If no gateway module exists in the current repository, report this as a required external change instead of inventing a browser-side workaround.

For the callback security boundary:
- Bypass ordinary business login/JWT authentication and CSRF only for `POST /reachai/registry/capabilities/sync` so the request can reach the Starter controller.
- Keep the Starter's registry-signature verification enabled. A security whitelist here means "delegate authentication to the Starter signature verifier", not "open the endpoint anonymously".
- If the route is exposed through an edge gateway, also restrict its source network to ReachAI or the trusted service network when possible.

Add the gateway authentication whitelist required by embed chat:
- Keep the token broker path, for example `/api/reachai/embed-token`, behind the business login token because it maps the current user to `principal.externalUserId`.
- Inject the Starter-provided `ReachAiEmbedTokenClient` in that broker. Build `ReachAiEmbedTokenRequest` from the browser SDK context and a `ReachAiEmbedPrincipal` resolved from the authenticated business request; do not duplicate ReachAI signing or wrapped response parsing.
- Route `/api/reachai/embed/**` to ReachAI `/api/embed/**` as an anonymous proxy or with a dedicated security chain. Browser calls to this path use `Authorization: Bearer <embedToken>`, and business OAuth/JWT filters must not parse or reject that token.
- If the gateway has a global authentication filter, add an explicit skip for `/api/reachai/embed/**` while preserving the `Authorization`, `Origin`, and `Content-Type` headers.
- Inspect any existing whitelist or anonymous-path filter that removes JWT headers, including names such as `IgnoreUrlsRemoveJwtFilter`, `RemoveJwtFilter`, `RemoveRequestHeader=Authorization`, or code that calls `mutate().header("Authorization", "")`. Do not let those filters clear `Authorization` on `/api/reachai/embed/**`; the path is anonymous only with respect to business login validation, not with respect to ReachAI embed-token forwarding.
- In Spring Security WebFlux / OAuth2 Resource Server, do not rely only on `.pathMatchers("/api/reachai/embed/**").permitAll()`. Resource Server authentication can still consume the `Authorization: Bearer <embedToken>` header before authorization rules and reject it as an invalid business JWT. Add a higher-priority security chain dedicated to the proxy path, and do not enable business `oauth2ResourceServer()` on that chain, for example:

```java
@Bean
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
SecurityWebFilterChain reachAiEmbedProxySecurity(ServerHttpSecurity http) {
    return http.securityMatcher(ServerWebExchangeMatchers.pathMatchers("/api/reachai/embed/**"))
            .authorizeExchange()
            .anyExchange().permitAll()
            .and()
            .csrf().disable()
            .build();
}
```

- In Spring Cloud Gateway this usually means both a route rewrite and a gateway authentication whitelist/security matcher. If both the gateway and ReachAI add CORS response headers, add route-level dedupe such as `DedupeResponseHeader=Access-Control-Allow-Origin Access-Control-Allow-Credentials, RETAIN_FIRST` so the browser does not hide the real 401/500 response as `status 0 Unknown Error`.
- ReachAI Control application-level CORS for `/api/embed/**` is controlled by `reachai.embed.cors.enabled` and defaults to `false`. Keep it disabled behind a gateway that owns CORS headers; enable and restrict allowed origins only for direct browser-to-ReachAI deployments.
- In Nginx or a BFF, apply the same auth bypass and CORS de-duplication rule at the real authentication/proxy boundary.

### Gateway checklist (6 items)

For Spring Cloud Gateway + WebFlux + OAuth2 Resource Server, verify these six items before marking the embed gateway work complete. Keep YAML patches under a complete `spring.cloud` / `spring.security` parent context; do not paste orphan fragment keys that break the hierarchy.

1. API/Embed route forwarding: token broker path (usually `/api/reachai/embed-token`) stays behind business login and exchanges the current user for a short-lived ReachAI embed token; `/api/reachai/embed/**` rewrites to ReachAI `/api/embed/**` and forwards `Authorization: Bearer <embedToken>` intact.
2. Registry callback route: if `reachai.project.base-url` points at a gateway, route `/reachai/registry/**` to the Starter service and preserve `X-ReachAI-App-Key`, `X-ReachAI-Timestamp`, `X-ReachAI-Nonce`, and `X-ReachAI-Signature`.
3. CORS and OPTIONS: when both gateway and ReachAI write CORS headers, dedupe with `DedupeResponseHeader=Access-Control-Allow-Origin Access-Control-Allow-Credentials, RETAIN_FIRST` so browsers expose real 401/500 bodies.
4. Independent high-priority `SecurityWebFilterChain` for `/api/reachai/embed/**` that does not enable business `oauth2ResourceServer()` on that matcher (`permitAll()` alone is not enough).
5. `IgnoreUrlsRemoveJwtFilter` / `RemoveJwtFilter` / `RemoveRequestHeader=Authorization` / `mutate().header("Authorization", "")` must not clear Authorization on `/api/reachai/embed/**`.
6. Embed/AI Coding auth boundary: keep `/api/reachai/embed-token` on business login; keep `/api/reachai/embed/**` anonymous to business JWT while preserving the ReachAI embed token; do not put `aiCodingKey` or registry secrets into browser code or URLs.

Machine-readable checklist ids used by onboarding manifests:

| id | required | verificationHint | failureImpact |
| --- | --- | --- | --- |
| `embed-route-forwarding` | true | Probe token broker + embed proxy rewrite | Chat cannot authenticate or call embed APIs |
| `registry-callback-route` | true | ReachAI can POST `/reachai/registry/capabilities/sync` | SDK source sync fails |
| `cors-options` | true | Browser Network shows real status, not `0 Unknown Error` | Failures hidden as CORS/status 0 |
| `security-webfilter-chain` | true | Dedicated WebFlux chain without oauth2ResourceServer for embed | Embed Bearer rejected as business JWT |
| `ignore-urls-remove-jwt` | true | Authorization header reaches ReachAI unchanged | Embed token stripped before proxy |
| `embed-aicoding-auth-boundary` | true | Token broker uses business login; chat uses embed token; AI Coding uses header key | Secret leakage or auth mix-up |

### Windows Maven, tests, and secrets

Maven discovery order on Windows (do not hardcode a machine-specific Maven path in product docs):

```powershell
$mvnCmd = if (Test-Path .\mvnw.cmd) {
  (Resolve-Path .\mvnw.cmd).Path
} elseif (Get-Command mvn -ErrorAction SilentlyContinue) {
  (Get-Command mvn).Source
} elseif (
  $env:MAVEN_HOME -and
  (Test-Path (Join-Path $env:MAVEN_HOME 'bin\mvn.cmd'))
) {
  Join-Path $env:MAVEN_HOME 'bin\mvn.cmd'
} else {
  throw 'Maven not found. Add Maven to PATH, set MAVEN_HOME, or provide mvnw.cmd.'
}

& $mvnCmd -version
```

- ReachAI platform modules require JDK 17.
- When printing Maven command source or local repository location, never echo secret values.
- Parent POM may set `skipTests=true`. To run tests explicitly:

```powershell
& $mvnCmd -pl <module> -am `
  "-DskipTests=false" `
  "-Dmaven.test.skip=false" `
  "-Dsurefire.skipTests=false" `
  "-Dsurefire.failIfNoSpecifiedTests=false" `
  "-Dtest=SomeTest" `
  test
```

- In PowerShell, quote full `-Dtest=...` arguments.
- Process-scoped env vars are visible only to the current process and its children. User-scoped vars updated after Cursor/Terminal started usually require restarting Cursor or opening a new process. Machine-scoped vars are not required.
- Secret checks may report only presence/absence and source scope; never print secret values.
- If you keep `.reachai-local.env`, add it to the business project `.gitignore`, load without echoing values, and never put Registry App Secret into frontend bundles, browser code, manifests, URLs, logs, or test snapshots.
- For Chinese JSON request bodies on Windows, write a UTF-8 file and use `curl.exe --data-binary "@request.json"`. Do not pipe Chinese text through PowerShell's default encoding into native programs.

### Local dev topology

Common local topology:

```text
front end :9200 -> business gateway :8080 (token broker + business APIs) -> ReachAI :18603 (embed APIs)
```

`gatewayBaseUrl` is the business gateway origin used by the business UI. `api.v2.baseUrl` or Chat `apiBase` may still point directly to ReachAI, for example `http://localhost:18603`, when the browser is allowed to call ReachAI `/api/embed/**` directly. Do not assume these two URLs are always the same.

Expose a server-side embed token broker for the business UI, for example:

```http
GET /api/reachai/embed-token?projectCode=demo-service&agentId=<provisionedAgentKeySlug>&pageKey=teamArchive.list&pageInstanceId=page-001&route=/teams&origin=http://localhost:5173
```

The broker must:
- Read the current business login state.
- Map the current user to ReachAI `principal`, with `principal.externalUserId` required.
- Use the project `appKey/appSecret` server-side to sign a call to ReachAI `POST /api/embed/token/exchange`.
- Forward `pageKey`, `pageInstanceId`, `route`, and `origin` into the token exchange body.
- Parse the wrapped ReachAI `ApiResult` response and read `data.token` / `data.expiresIn`; a fallback for top-level `token` / `expiresIn` is fine, but do not only read top-level fields.
- Add a mock test or local assertion for `{"code":200,"message":"success","data":{"token":"jwt","expiresIn":600}}` and verify the broker returns that token to the browser.
- Cache only short-lived embed tokens when appropriate.
- Return only the issued embed token and expiry metadata to the browser.

Never place `appSecret`, registry signatures, or project-level private keys in browser code.
Never use the business login token as the chat session token. The business login token is only for calling the broker; `/api/reachai/embed/**`, `/api/embed/chat/sessions`, and message APIs must receive the broker-returned ReachAI embed token.
Chat message calls must use `POST /api/embed/chat/sessions/{sessionId}/messages` or the `/messages/stream` variant with body `{ "message": "..." }`.
Do not send ReachAI chat requests as { "content": "..." }, { "text": "..." }, or { "question": "..." }; map any business UI field to `message` at the ReachAI API boundary.
Chat responses are wrapped ApiResult objects. Top-level `code`/`message` describe transport status only; never render top-level `message: "success"` as the assistant reply. Render `data.answer` first, with old-shape fallback only under `data.reply`, `data.message`, or `data.content`.
Treat `data.metadata.pageActionQueue` as the preferred UI/Page Action queue. Treat `data.uiRequest` and `data.uiRequest.extension.pageActionRequest` as compatible single-action instructions. Execute them through the current page bridge and report each request id back to `/api/embed/chat/sessions/{sessionId}/page-actions/{requestId}/result`; do not only render `data.answer`.

Page Action result posted to Embed API: use the public `status`, optional short
`message`, `data`, and string `error` boundary. `NO_DATA`,
`PRECONDITION_FAILED`, and `USER_CANCELLED` are completed business-terminal
outcomes, not bridge failures; return a short user-facing `message` with them.
Only `FAILED`, `ACTION_NOT_FOUND`, `FORBIDDEN`, and `TIMEOUT` represent a
technical failure. Legacy `WARN`, `ERROR`, and `CANCELLED` are accepted but
normalized by ReachAI; new integrations must use the public values in
`references/page-action-result.schema.json`.

## Front-End Embed Integration

Add the ReachAI chat/embed entry in the real business front end when that front end is in scope. Do not stop at backend annotations if a UI module is present.

Use a token provider that calls the business gateway token broker. Before adding runtime front-end code, call Agent provisioning from the AI coding tool, local shell, or server-side integration step; use `agent.keySlug` from the bare JSON response (not `data.agent.keySlug`) as browser configuration:

```ts
// Set this from the provisioning response's top-level agent.keySlug.
// Do not call the provisioning API from browser runtime code or expose aiCodingKey.
const provisionedAgentKeySlug = '<provisioned-agent-key-slug>'

const tokenProvider = async (tokenContext) => {
  if (!tokenContext?.pageInstanceId) {
    throw new Error('ReachAI page identity is unavailable')
  }
  const query = new URLSearchParams({
    projectCode: 'demo-service',
    agentId: provisionedAgentKeySlug,
    pageKey: tokenContext.pageKey || 'teamArchive.list',
    pageInstanceId: tokenContext.pageInstanceId,
    route: tokenContext.route,
    origin: tokenContext.origin,
  })
  const response = await fetch('/api/reachai/embed-token?' + query, {
    signal: tokenContext?.signal,
  })
  if (!response.ok) {
    throw Object.assign(new Error('embed token broker failed'), { status: response.status })
  }
  const payload = await response.json()
  if (payload.code && payload.code !== 200 && payload.code !== 0) {
    throw new Error(payload.message || 'embed token broker failed')
  }
  const token = payload.data?.token || payload.token
  if (!token) throw new Error('ReachAI embed token missing')
  return { token, expiresIn: payload.data?.expiresIn || payload.expiresIn }
}
```

The SDK supplies `pageKey`, `pageInstanceId`, `route`, and `origin` in every `tokenProvider` context so ReachAI can bind chat sessions, audit events, and page actions to the exact page instance. Forward these values unchanged to the business broker. Do not generate a fallback UUID in the token provider or broker: a replacement ID will not match the Page Bridge identity used to create the Chat Session.

When creating the global chat entry, pass the same page descriptor to the SDK so the chat session can resolve the page Workflow:

```ts
void createEafChat({
  mount: '#reachai-chat',
  apiBase: 'http://localhost:18603',
  agentId: provisionedAgentKeySlug,
  position: 'bottom-right',
  initialOpen: false,
  resizable: true,
  launcherDraggable: true,
  tokenProvider,
  page: {
    pageKey: 'teamArchive.list',
    routePattern: window.location.pathname,
  },
})
```

“Global” means one launcher in the authenticated application shell, not one
launcher before authentication. Create the client only after the business
identity/session is ready. Do not initialize it on login, logout,
silent-refresh, OAuth callback, or public routes, and call `destroy()` before
redirecting after authentication is lost. A broker 401 from an auth page is not
valid onboarding evidence.

`createEafChat()` mounts the shell before the initial Token Broker request completes. A pending, empty, rejected, timed-out, 401, 502, or network-failed provider must leave the dynamic launcher visible with a retryable error state. With `initialOpen: false`, only the launcher is shown; opening the panel hides it, and the Header minimize button restores it. Floating panels are resizable and launchers are draggable with edge snapping by default; the panel reopens on the launcher's docked side. Opt out with `resizable: false` or `launcherDraggable: false`. Only local configuration failures such as a missing mount may reject before the shell is available. Import `@reachai/embed-chat/style.css` once in the business front-end entry.

Keep the packaged stylesheet unchanged. ReachAI's package verification rejects
`@container` and `:has()` because legacy enterprise optimizers such as the Angular
12/Critters pipeline can fail while generating `index.html`, even when the target
browser supports those selectors. Do not disable the business build optimizer or
copy SDK styles into the business repository as a workaround; report a package
compatibility defect to ReachAI instead.

`apiBase` can be the ReachAI platform origin. If the browser must use a gateway prefix, configure `embedPathPrefix`, for example `/api/reachai/embed`; current `@reachai/embed-chat` also treats `/api/embed` and `/api/reachai/embed` as full Embed API roots to avoid appending `/api/embed` twice. Keep token broker paths such as `/api/reachai/embed-token` separate from the Chat embed API root.

Do not create one chat button per Workflow. Keep one global embedded AI button. AgentScope Supervisor uses the user's question and current page context to select zero, one, or multiple published Workflows from its Workflow-as-Tool allow-list.

When caching embed tokens in the front end:
- Compute the cache expiry from `expiresIn` and expire slightly early.
- Do not impose a minimum cache time that can outlive a short token TTL.
- If creating a session or sending a message returns `embed token is expired`, clear the cached token, call the broker again, and retry once.
- Preserve HTTP status and safe correlation metadata for `onError` diagnostics when a retry still fails; show a generic recoverable message to end users and never render raw response bodies or credentials.

## Task Progress and Final Report

For a PROJECT_ONBOARDING task, use `reachai_ai_coding_task_context` before editing and follow `protocolGuide.eventStateRules`. Report STARTED and truthful PROGRESS with `reachai_ai_coding_task_event`. A PROGRESS event while WAITING_USER preserves that status and all open questions. Use `reachai_ai_coding_task_ask` for blocking ambiguity, read answers with `reachai_ai_coding_task_questions`, and write RESUMED only after all answers have been read.

The final onboarding artifact must contain the six canonical step keys `PROJECT`, `STARTER`, `GATEWAY`, `BUSINESS_API`, `EMBED_TOKEN`, and `FINAL_CHECK`. Each step records a final `PASS`, `WARN`, `FAIL`, or `SKIPPED` status, changed files, and observed evidence. Use `WARN` or `NOT_RUN` rather than inferring runtime, platform, or browser success.

Follow the contract key, version, and JSON Schema returned by `reachai_ai_coding_task_context`. Submit through `reachai_ai_coding_task_artifact`. Reuse the same artifact key and identical content when retrying a network failure; changing content under an existing key is a conflict.
