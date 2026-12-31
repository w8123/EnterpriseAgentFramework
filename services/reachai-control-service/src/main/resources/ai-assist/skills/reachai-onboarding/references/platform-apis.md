# ReachAI Platform APIs

For platform MCP tasks, use the original connection and the current task context. Read `domainContext.implementationGuidance.projectCopilotKeySlug` for the embedded assistant. The project-key APIs below apply only to an independently authorized manifest flow. Never switch to them to work around missing platform permissions or an outstanding approval.

## Platform Response Shapes

Do not assume every ReachAI endpoint uses the same JSON wrapper.

| API family | Wrapped in `ApiResult`? | Read business fields from |
| --- | --- | --- |
| Embed 对外 API：`POST /api/embed/token/exchange`、`/api/embed/chat/sessions`、messages、page-actions、page-bridge rebind | **Yes** | `data.token`, `data.sessionId`, `data.answer`, ... |
| `POST /api/ai-coding/projects/{projectId}/agents/provision` | **No** | `agent.keySlug` (not `data.agent.keySlug`) |
| Agent AI Coding：`/api/ai-coding/projects/{projectId}/agents/**`、`agent-skills/bindable` | **No** | top-level `agent`, `configVersions`, `mutableBase`, `bindings`, ... |
| Platform MCP task tools | **No** | read `data` in the gateway result for task operations. The grouped approval query returns `items[]` |
| `POST /api/scan-projects/{projectId}/sdk-access-check` | **No** | top-level `overallStatus`, `checks` |
| `GET /api/ai-coding/projects/{projectId}/onboarding-manifest` | **No** | top-level `project`, `embed`, `agentProvisioning`, ... |

Embed success example:

```json
{ "code": 200, "message": "success", "data": { "token": "jwt", "expiresIn": 600 } }
```

Top-level `message: "success"` is transport status only. Never render it as the assistant reply; read `data.answer` for chat messages.

## Chat SDK apiBase

The browser SDK (`@reachai/embed-chat`, implemented in `eafChat.ts`) normalizes `apiBase + embedPathPrefix` into an Embed API root, then calls `{embedApiRoot}/chat/sessions` and `{embedApiRoot}/chat/sessions/{sessionId}/messages...`. The default `embedPathPrefix` is `/api/embed`.

- **Direct to ReachAI**: `apiBase = <ReachAI platform origin>`, e.g. `http://localhost:18603` -> requests hit `<origin>/api/embed/**`.
- **Via business gateway `/api/embed/**`**: set `apiBase` to the gateway origin, or to the accessible `/api/embed` root.
- **Via business gateway `/api/reachai/embed/**`**: set `apiBase` to the gateway origin and `embedPathPrefix` to `/api/reachai/embed`, or set `apiBase` directly to `/api/reachai/embed` for a relative proxy.

The SDK recognizes `/api/embed` and `/api/reachai/embed` as Embed API roots to avoid producing `/api/reachai/embed/api/embed/...`.

The token broker path (e.g. `/api/reachai/embed-token`) is separate from Chat `apiBase`.

Keep the same `pageKey`, `pageInstanceId`, `route`, and `origin` across token exchange, session create, and page actions.

For a platform-requested SPA cross-route Page Action, the target page obtains a
fresh token for its own Page Bridge identity, then the official SDK calls:

```http
POST /api/embed/chat/sessions/{sessionId}/page-bridge/rebind-v2
Authorization: Bearer <target-page-embedToken>
Content-Type: application/json

{
  "navigationRequestId": "SDK-managed",
  "pageKey": "orders.audit",
  "pageInstanceId": "page-target-001",
  "route": "/orders/audit/42",
  "bridgeActions": ["orders.audit.search"],
  "sdkVersion": "1.0.0-SNAPSHOT"
}
```

Do not call this endpoint directly from business code. Use
`createEafPageBridge({ onNavigate })` and `chat.rebindPage(...)`; the SDK
owns the pending navigation ID and validates the handoff timing. The platform
only accepts a rebind that matches a pending `NAVIGATE` event and the exact
target token/project/Agent/business-user binding.

## Manifest for an independently authorized project-key flow

`GET /api/ai-coding/projects/{projectId}/onboarding-manifest`

AI coding tools should use the URL from the platform prompt without adding `aiCodingKey` to the query string. Send the project key as:

```http
X-ReachAI-AiCoding-Key: {key}
```

The platform MCP connection does not require this project key. Browser requests to console-owned `/api/ai-assist/projects/**` use the platform HttpOnly session Cookie and send `X-ReachAI-CSRF` for non-read-only operations.

The response does not echo the raw key in `aiCodingAccess.accessKey` or `agentProvisioning.provisionAgentUrl`. Reuse the same header when calling returned platform URLs. Do not add `aiCodingKey` query parameters to returned URLs.

Important fields:
- `project.id`: ReachAI project id.
- `project.projectCode`: stable business project code.
- `project.baseUrl`: business service base URL as known by the ReachAI server. It must be reachable from ReachAI; loopback addresses are valid only when both sides share the same host or network namespace.
- `project.registryAppKey`: app key for signed registration.
- `project.registryCredentialConfigured`: whether ReachAI has a saved credential.
- `aiCodingAccess.enabled`: whether external AI coding access is enabled.
- `aiCodingAccess.accessKey`: the project-level key used only to fetch this manifest; it is not the registry app secret. It is `null` for header-auth manifests.
- `sdk.dependencies`: Maven coordinates for the default Java manifest; empty when `?language=csharp` is selected.
- `sdkArtifacts`: machine-readable SDK coordinates, source policies, versioned download URLs, integrity hashes, and local install commands. Select by `language` and `packageName`, not list position. Java entries expose JAR and consumer POM URLs/hashes; the C# entry is an nupkg and the browser entry is a tarball.
- `responseShapes`: machine-readable map that tells tools whether each API family is `ApiResult` wrapped or bare JSON.
- `sdk.config.appSecretEnv`: environment variable name for the app secret.
- `security.secretSetupScriptWithinSkill` / `security.secretSetupCommandTemplate`: prompt-only Windows helper that stores the secret without printing it. User-scoped setup is inherited only by newly started terminals/processes.
- `endpoints.skillPackageUrl`: zip URL for this skill.
- `endpoints.sdkAccessCheckUrl`: platform self-check endpoint.
- `embed.tokenPath`: the business gateway token broker path the front end should call.
- `embed.defaultAgentKeySlug`: preferred stable Agent identifier for front-end `agentId`.
- `embed.defaultAgentId`: internal Agent id fallback when no key slug is available.
- `embed.allowedAgents`: Agent ids/key slugs exposed by the project's embed policy or project ownership.
- `agentProvisioning.model`: Agent provisioning contract model, normally `agent-provisioning.v2`.
- `agentProvisioning.provisionAgentUrl`: idempotent API for AI coding tools to create or reuse the project page copilot Agent.
- `agentProvisioning.defaultKeySlug`: predictable page copilot Agent key slug if provisioning has not been called yet.
- `agentProvisioning.createsSupervisorConfig` / `activatesSupervisorConfig`: provisioning creates an AgentScope config and publishes it as ACTIVE.
- `agentProvisioning.modelSelection`: `REQUESTED_OR_CHEAPEST_PRICED_ACTIVE_LLM`. An explicit active model wins. Otherwise the platform prefers non-test models and selects the lowest priced candidate, using catalog order if no prices are available.
- `agentSupervisor.model`: Supervisor/Skill/Workflow authoring manifest model, normally `agent-supervisor.authoring.v2`.
- `agentSupervisor.globalAgentKeySlug`: stable page copilot Agent entry.
- `agentSupervisor.runtimeType`: Supervisor runtime, normally `AGENTSCOPE`.
- `agentSupervisor.workflowToolCatalog`: the published Workflow allow-list stored in the Agent config version.
- `agentSupervisor.endpoints`: project-key APIs for Agent create/read/update, config draft/publish, bindable Skill discovery, Skill attach/detach, Workflow Tool attachment, and execution. Do not replace them with console `/api/agents/**` or `/api/skills/**` endpoints.
- `agentSupervisor.endpoints.skillPackageUrl`: download URL for the `agent-ai-coding` Skill.
- `agentSupervisor.workflowAiCoding`: project-key protected Workflow AI Coding endpoints used to create, validate, and publish business Workflows before attachment.

The manifest does not include `appSecret`.

Read `sdkArtifacts` from the manifest for the selected business language and browser package coordinates, source policy, declared download URLs/hashes, and local install commands. The C# package is a local NuGet feed artifact, not a public package or a NuGet feed endpoint. Java SDK links are versioned platform artifact APIs and are intentionally usable without a ReachAI source checkout; they are not Maven repository roots. Do not derive other artifact URLs from the platform base URL. In particular, do not request `/repository/**`, `/maven/**`, `/repository/maven/**`, `/api/embed/sdk`, or `/npm/**`. If a declared artifact URL/hash is unavailable, report the platform contract defect instead of guessing a replacement.

For an authorized manifest integration, use `agentProvisioning.provisionAgentUrl` if needed and use the verified `agent.keySlug` as the front-end `agentId`. If a draft exists without an ACTIVE configuration, preserve it for review. If the outcome is uncertain, check the existing Agent, draft and active version before any retry. A suggested key slug does not prove provisioning succeeded.

Send `X-ReachAI-AiCoding-Key` on the provisioning request.

## Agent Provisioning

AI coding tools can create or reuse the project page copilot Agent without requiring manual platform configuration:

```http
POST /api/ai-coding/projects/{projectId}/agents/provision
X-ReachAI-AiCoding-Key: {key}
Content-Type: application/json
```

Do not add `aiCodingKey` query parameters to provisioning URLs generated from the current platform prompt.

Request body:

```json
{
  "modelInstanceId": "optional-active-llm-model-id"
}
```

Response body:

```json
{
  "schema": "agent-provisioning.v2",
  "agent": {
    "id": "agent-001",
    "keySlug": "demo-service-page-copilot"
  },
  "supervisorConfig": {
    "id": "config-001",
    "runtimeType": "AGENTSCOPE",
    "status": "ACTIVE",
    "modelInstanceId": "active-llm-model-id",
    "tools": []
  },
  "workflowTools": [],
  "createdAgent": true,
  "createdSupervisorConfig": true,
  "runtimeType": "AGENTSCOPE"
}
```

Use `agent.keySlug` everywhere the business gateway token broker or front-end embed SDK asks for `agentId`.

## Agent And Skill Authoring

The project AI Coding key may create additional project-owned Agents and bind governed Skill versions without inheriting a human platform session. Download `agentSupervisor.endpoints.skillPackageUrl` and follow its exact workflow.

- List/create: `GET|POST /api/ai-coding/projects/{projectId}/agents`
- Read/update identity: `GET|PUT /api/ai-coding/projects/{projectId}/agents/{agentId}`
- Save/publish Supervisor config: `PUT .../config/draft`, `POST .../config/publish`
- Discover exact bindable versions: `GET /api/ai-coding/projects/{projectId}/agent-skills/bindable`
- Add/remove a binding: `POST .../skills/attach`, `POST .../skills/detach`

Read Agent context before every mutation and use `mutableBase.configVersionId`. If a DRAFT exists, send that exact id as `baseConfigVersionId`; conflicts require a fresh read, not a blind retry.

AI Coding can bind only `PUBLISHED` `PUBLIC`/`SHARED` Skills or same-project `PROJECT` Skills. `PRIVATE` packages remain undiscoverable. The binding always uses `scriptPolicy=DENY`; project credentials cannot approve scripts. Import, review, publish, revoke, or delete a Skill package and remote A2A binding governance remain human-console operations.

## Workflow First Publish And Supervisor Attachment

In a project-key flow, confirm the requested publication scope, then follow the current manifest. Check every revision before editing or publishing.

1. Read the Workflow context. Save the GraphSpec with `POST /api/workflows/{workflowId}/ai-coding/patch`, `dryRun=false` and the reviewed `workflow.updatedAt` as `baseRevision`.
2. Confirm release validation with `GET /api/workflows/{workflowId}/ai-coding/versions` or `POST /api/workflows/{workflowId}/ai-coding/validate`.
3. If `releaseValidation.valid=true`, call the manifest's `agentSupervisor.workflowAiCoding.publishUrlTemplate`, normally:

```http
POST /api/workflows/{workflowId}/ai-coding/publish
X-ReachAI-AiCoding-Key: {key}
Content-Type: application/json
```

Request body:

```json
{
  "version": "v1.0.0",
  "note": "initial AI Coding publish",
  "baseRevision": "2026-07-14T10:30:00"
}
```

If the version already exists, read `/versions` and check whether the intended operation already succeeded. Before attaching the ACTIVE Workflow, read the target Agent context. Use `agentSupervisor.endpoints.workflowToolAttachUrlTemplate` with the explicit `agentId` or `agentKeySlug`, the Agent’s own `baseRevision` and the `workflowId`. Attachment publishes a new ACTIVE Agent configuration. Review conflicts before retrying.

Attachment is additive when `replaceWorkflowId` is omitted. A page may have multiple independent Workflows, so name, pageKey, route, or list position must never imply replacement. When the new Workflow intentionally supersedes one currently attached predecessor, read the current catalog first and send that predecessor's exact id as `replaceWorkflowId`. ReachAI validates project, page binding, and current attachment, replaces only that entry, preserves every other tool, and returns `WORKFLOW_REPLACEMENT_INVALID` without publishing when the target is invalid.

## Embed Token Exchange

Business front ends must not call this endpoint directly because it requires project credentials. Implement a business gateway or server-side token broker that signs this request.

ReachAI endpoint:

```http
POST /api/embed/token/exchange
```

Minimum request shape:

```json
{
  "projectCode": "demo-service",
  "agentId": "<provisionedAgentKeySlug>",
  "pageKey": "teamArchive.list",
  "pageInstanceId": "page-001",
  "route": "/teams",
  "origin": "http://localhost:5173",
  "principal": {
    "externalUserId": "user-001",
    "globalUserId": "employee-001",
    "displayName": "Demo User",
    "roles": ["TEAM_ADMIN"]
  }
}
```

The business gateway must sign the platform request with the same project credential mechanism used by SDK registration. `principal.externalUserId` is required. Return only the issued token and expiry metadata to the browser.

Successful token exchange responses are wrapped in ReachAI `ApiResult`:

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "token": "jwt",
    "expiresIn": 600,
    "sessionHint": {
      "agentId": "<provisionedAgentKeySlug>",
      "pageInstanceId": "page-001"
    }
  }
}
```

The token broker must check the wrapped exchange result and read `data.token` and `data.expiresIn`. Test the wrapped response above before marking the broker complete.

Business front-end flow:

1. Let `@reachai/embed-chat` generate or reuse the current Page Bridge identity. Read `pageKey`, `pageInstanceId`, `route`, and `origin` from its `tokenProvider` context.
2. Determine the stable current page key, for example `teamArchive.list`.
3. Call the business gateway token broker, for example `/api/reachai/embed-token`, with the normal business login token and forward `agentId=<provisionedAgentKeySlug>`, `pageKey`, `pageInstanceId`, `route`, and `origin` unchanged.
4. Use the returned embed token as `Authorization: Bearer <token>` for ReachAI chat session and message APIs.
5. Create the chat session with the same `pageKey`. The ReachAI SDK does this when `createEafChat({ page: { pageKey, routePattern } })` is configured.
6. Never send `appSecret` or project signing material to the browser.

Never generate a replacement `pageInstanceId` in the browser token provider or business broker. The token exchange, Chat Session, and Page Bridge must use the SDK-owned identity; otherwise the first exchange may succeed while session creation or Page Action routing fails.

Token boundary note: the business login token and the ReachAI embed token are different credentials. The business login token belongs only on the token broker request. `/api/reachai/embed/**`, `/api/embed/chat/sessions`, and message APIs must use the short-lived embed token returned by the broker.

Gateway authentication note: `/api/reachai/embed-token` should use the business login token, but `/api/reachai/embed/**` must forward the ReachAI embed token unchanged. Do not let business OAuth/JWT filters validate `/api/reachai/embed/**` as a business login request. Also check whitelist filters that remove login JWTs, such as `IgnoreUrlsRemoveJwtFilter`, `RemoveJwtFilter`, `RemoveRequestHeader=Authorization`, or code that calls `mutate().header("Authorization", "")`; those filters must not clear the embed-token `Authorization` header on `/api/reachai/embed/**`.

Spring Security WebFlux note: `.pathMatchers("/api/reachai/embed/**").permitAll()` alone may still fail when OAuth2 Resource Server is enabled, because the authentication layer can parse `Authorization: Bearer <embedToken>` before authorization and return 401 for an invalid business JWT. Add a higher-priority security matcher / `SecurityWebFilterChain` for `/api/reachai/embed/**` that permits all and does not enable business `oauth2ResourceServer()` for that path.

Gateway CORS note: when Spring Cloud Gateway proxies `/api/reachai/embed/**` to ReachAI `/api/embed/**`, both the gateway and ReachAI may add CORS headers. Duplicate `Access-Control-Allow-Origin` or `Access-Control-Allow-Credentials` values can make browsers hide the real response as `status 0 Unknown Error`. Add a route-level dedupe filter such as:

```yaml
filters:
  - RewritePath=/api/reachai/embed/(?<segment>.*), /api/embed/${segment}
  - DedupeResponseHeader=Access-Control-Allow-Origin Access-Control-Allow-Credentials, RETAIN_FIRST
```

ReachAI Control's application-level `/api/embed/**` CORS is controlled by `reachai.embed.cors.enabled` and defaults to `false`. Keep it disabled behind a business gateway that owns CORS headers; enable and restrict `reachai.embed.cors.allowed-origin-patterns` only when browsers call ReachAI directly. If both layers must write CORS, dedupe at the proxy boundary.

For browser Chat SDK traffic, prefer declaring the actual gateway prefix through `embedPathPrefix`. Current `@reachai/embed-chat` also treats `/api/embed` and `/api/reachai/embed` as full Embed API roots, so it will not append `/api/embed` twice.

Embed SSE ends with `message.completed`; there is no `done` event.

Embed token cache note: front ends may cache the broker-returned embed token, but must expire it before `expiresIn`. If a chat session or message request returns `embed token is expired`, clear the cached embed token, call the broker again, and retry once.

## Embed Chat Page Actions

For non-streaming and streaming chat responses, `data.answer` is only the assistant text. If the response contains `data.metadata.pageActionQueue`, use the official SDK. It checks the current page and confirmation, obtains an atomic claim via `POST /api/embed/chat/sessions/{sessionId}/page-actions/{requestId}/claim` before executing the bridge, then posts the result to:

```text
POST /api/embed/chat/sessions/{sessionId}/page-actions/{requestId}/result
```

Do not mark an embedded page query as complete just because `data.answer` says the system is querying; the page action result POSTs and the visible page state are part of the contract.

The skill package includes:
- `references/page-action-result.schema.json`: JSON Schema for the Embed Page Action result DTO. `error` is a string at the Embed API boundary.
- `references/page-action-mock.html`: runnable browser mock that consumes `data.metadata.pageActionQueue`, claims the demo read before invoking `window.__REACHAI_PAGE_BRIDGE__`, and posts each result back.

## Self-Check

`POST /api/scan-projects/{projectId}/sdk-access-check`

No request body is required:

```http
POST /api/scan-projects/{projectId}/sdk-access-check
```

Run this only after the business service compiles and has a reachable local or test instance.

The response summarizes platform-observed `CODE_READY`, `RUNTIME_READY`, and `SDK_CALLBACK_READY` facts. It does not invoke a project API and does not prove the Embed conversation path. For embedded chat, AI Coding task readiness `E2E_READY` is a separate Control-side gate based on an authorized SDK/doctor session, user message and assistant reply observed after the current task started. Doctor automation must use business-supplied test Authorization/Cookie from environment variables and does not replace final visible browser acceptance.

## Platform approvals

For a governed change, request approval with `reachai_approval`, `stage=REQUEST`, the authorized request operation and its arguments. Explain the actual scope, affected users, changes and impact. Show the returned `decision.reviewPath` relative to the trusted ReachAI console origin when present. Never substitute another host, approve the request on the user's behalf or treat chat text as a formal decision.

Use the same connection and `reachai_read` with `tool=reachai_platform_approval_status`, `approvalId` from the request's `data.id` and optional `waitSeconds` up to 20. A timeout can leave the request `PENDING`. Work on unrelated checks or resume later without busy polling or asking the user to report completion. Recover existing requests through `reachai_platform_approvals_list`. If approved, verify the exact pending change and `approvedTool.name` before calling `reachai_approval` once with `stage=EXECUTE`, that tool name and the original `approvalId` inside `arguments`. Stop on rejection, expiry or scope change. On uncertain outcome re-read the original request and resulting resource. Never replay blindly.

For 2–20 existing `APPLY` requests covering newly added business methods from the same project and sync, use `reachai_read` with `tool=reachai_platform_approval_group`, `approvalIds` and optional `waitSeconds` up to 20. Show the shared `decision.reviewPath` for personal review. Inspect each entry under `items[]` for `data.id`, `data.status` and `approvedTool`. Execute only individually approved items on the original connection. Grouping never approves or recreates a request.

## AI Coding Task Protocol

Use the bound platform MCP connection and read the task context before resuming. System access defaults to SDK registration and heartbeat. For requested chat embedding, set `embedChat=true` at `reachai_project_onboarding_start`. An existing task retains its scope. Module decisions and resource checkpoints belong to [business resource onboarding](business-resource-onboarding.md).

- Use `reachai_ai_coding_task_event` for real task state changes. On `READY`, send `STARTED` once when work starts. Use a stable caller-generated `clientEventId` per event. Re-read `reachai_ai_coding_task_context` before retrying.
- Use `reachai_ai_coding_task_ask` for blocking ordinary questions. Read `reachai_ai_coding_task_questions` before recording an explicit chat answer to a still open question via `reachai_ai_coding_question_answer`. Re-read the answers. Respect decisions already made on the workbench.
- During long operations without other task calls, renew the lease with `reachai_ai_coding_task_heartbeat` according to the current task protocol.
- Verify `CODE_READY` and `RUNTIME_READY` via the project access check. For embedded chat also verify `E2E_READY`. Never sync business resources for system validation.
- Use `reachai_ai_coding_task_artifact` for the final result with the contract, artifact key and content required by the context. Reuse the same key and content for a retry. For a new `PROJECT_ONBOARDING` report include `PROJECT`, `STARTER`, `GATEWAY`, `EMBED_TOKEN` and `FINAL_CHECK`. Mark unrequested optional steps `SKIPPED`. Do not add a resource declaration step.

Follow the machine-readable `protocolGuide.eventStateRules`. PROGRESS in WAITING_USER preserves the status and open questions. Send RESUMED only after all answers have been read. Verification is explicit and scoped to the bound task. Client submission first means RESULT_SUBMITTED; ReachAI validation and domain application determine RESULT_APPLIED, ACCEPTANCE_READY, or COMPLETED.

ReachAI cannot wake an inactive local Cursor/Codex session without installing a local component. Do not claim otherwise and do not install a Runner, resident process, global package, or system software.

## Explicit SDK Sync Callback

For an authorized resource request only, `reachai_business_system_sdk_sync_scan` with `projectId` and 业务资源管理 → 业务能力 → 同步 SDK use the same two-hop server-side flow:

1. ReachAI sends signed `POST {project.baseUrl}{project.contextPath}/reachai/registry/capabilities/sync` to the selected online SDK instances. Inspect each instance result before reporting completion.
2. The Starter scans the configured business packages and sends the capability snapshot back to ReachAI `POST /api/registry/projects/{projectCode}/capabilities/sync`.

The inbound business-system callback must bypass ordinary business login/JWT authentication and CSRF, but it is not anonymous: the Starter validates `X-ReachAI-App-Key`, `X-ReachAI-Timestamp`, `X-ReachAI-Nonce`, and `X-ReachAI-Signature`. If the registered base URL is a gateway, route `/reachai/registry/**` to the Starter service and preserve those headers. CORS is not involved because both hops are server-to-server.

The SDK access check may report the computed callback target, but only an actual signed sync and received `SDK_CALLBACK` snapshot proves reachability and security-chain compatibility. `SDK_CALLBACK_READY` is an independent resource diagnostic, outside system acceptance. Diagnose failures by status/signature: connection refused or timeout means address/network/firewall, 401/403 usually means business security or credential mismatch, and 404/405 usually means gateway route or context-path mismatch.

## Endpoint Discovery

Use only the catalog and gateways available to the current platform connection or the endpoints of a separately authorized manifest. Never infer deployment, issuance or publication APIs from product names or guessed paths.
