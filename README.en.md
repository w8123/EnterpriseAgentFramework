<p align="center">
  <img src="ai-admin-front/public/reachai-logo-horizontal.svg" alt="ReachAI" width="300" />
</p>

<h1 align="center">Bring AI Into Existing Business Apps Fast:<br />Query Data, Operate Pages, and Execute Workflows Under Per-User Permissions</h1>

<p align="center">
  A self-hosted AI agent platform for ERP, CRM, OA, HR and internal systems. Source is available for free internal use. Commercial delivery requires separate licensing.<br />
  <strong>Ready-to-use Full-Stack SDKs · Explicit Page Control · Existing App Permissions · Centralized Governance</strong>
</p>

<p align="center">
  <a href="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/ci.yml"><img src="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI" /></a>
  <a href="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/codeql.yml"><img src="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/codeql.yml/badge.svg?branch=main" alt="CodeQL" /></a>
  <a href="https://scorecard.dev/viewer/?uri=github.com/w8123/EnterpriseAgentFramework"><img src="https://api.scorecard.dev/projects/github.com/w8123/EnterpriseAgentFramework/badge" alt="OpenSSF Scorecard" /></a>
  <a href="https://www.bestpractices.dev/projects/17501"><img src="https://www.bestpractices.dev/projects/17501/badge" alt="OpenSSF Best Practices" /></a>
  <a href="SECURITY.md"><img src="https://img.shields.io/badge/Security-Policy-blue" alt="Security Policy" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0_with_Terms_%2B_MIT_SDKs-blue" alt="License" /></a>
</p>

<p align="center">
  <a href="README.md"><strong>简体中文</strong></a> ·
  <a href="https://reachai.w8123.com/"><strong>Website</strong></a> ·
  <a href="https://reachaiconsole.w8123.com:9443/"><strong>Live Admin Demo</strong></a> ·
  <a href="https://yudao.w8123.com:9443/index"><strong>Live ERP Demo</strong></a> ·
  <a href="#quick-start"><strong>Quick Start</strong></a> ·
  <a href="docs/README.md"><strong>Docs</strong></a>
</p>

<table>
  <tr>
    <td width="33%" align="center">
      <strong>Explore ReachAI</strong><br />
      <sub>Product overview, comparisons, and full documentation</sub><br /><br />
      <a href="https://reachai.w8123.com/" target="_blank" rel="noopener noreferrer"><strong>Visit ReachAI Website →</strong></a>
    </td>
    <td width="35%" align="center">
      <strong>Zero-Install Live Demos</strong><br />
      <sub>Try the management console and pre-wired Yudao ERP</sub><br /><br />
      <a href="https://reachaiconsole.w8123.com:9443/" target="_blank" rel="noopener noreferrer"><strong>Open Admin Console →</strong></a><br />
      <a href="https://yudao.w8123.com:9443/index" target="_blank" rel="noopener noreferrer"><strong>Try Embedded ERP Assistant →</strong></a>
    </td>
    <td width="32%" align="center">
      <strong>Community Group</strong><br />
      <a href="docs/images/readme-v2/ReachAI学习交流群.png">
        <img src="docs/images/readme-v2/ReachAI学习交流群.png" alt="ReachAI Community QR Code" width="144" />
      </a><br />
      <sub>Scan via WeChat to discuss integration practices</sub>
    </td>
  </tr>
</table>

> **Note:** Most live demos and linked guides are currently written in Simplified Chinese, while core APIs, SDKs, and protocols follow standard Java / HTTP / MCP / A2A conventions.

---

## One Sentence to Operate Business Apps — What Does It Look Like?

**No system replacement, no habit change.** Expose business capabilities once, and both the **embedded in-app assistant** and **employees' own AI clients** (Codex, Claude Code, WorkBuddy, etc. via MCP) share the same verified employee identity, authorization policy, and audit trail:

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/26-erp-embedded-chat.png"><img src="docs/images/readme-v2/26-erp-embedded-chat.png" alt="ReachAI assistant inside an ERP product page" width="100%" /></a><br />
      <strong>ERP · Product Lookup, Multi-Warehouse Stock & Orders</strong>
    </td>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/32-oa-embedded-chat.png"><img src="docs/images/readme-v2/32-oa-embedded-chat.png" alt="ReachAI assistant inside an OA task page" width="100%" /></a><br />
      <strong>OA · Summarize Daily Tasks & Navigate Pages</strong>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/33-ehr-embedded-chat.png"><img src="docs/images/readme-v2/33-ehr-embedded-chat.png" alt="ReachAI assistant inside an eHR attendance page" width="100%" /></a><br />
      <strong>eHR · Filter Attendance Anomalies Under User RBAC</strong>
    </td>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/34-crm-embedded-chat.png"><img src="docs/images/readme-v2/34-crm-embedded-chat.png" alt="ReachAI assistant inside a CRM page" width="100%" /></a><br />
      <strong>CRM · Summarize Activity & Draft Follow-Up Plans</strong>
    </td>
  </tr>
</table>

---

## Why ReachAI? Compared to Dify and General-Purpose Agents

| Dimension | Workflow Builders (Dify, Coze, etc.) | General Agents (WorkBuddy, OpenClaw, Computer Use) | **ReachAI** |
| --- | --- | --- | --- |
| **App Integration** | Standalone silo calling external HTTP APIs | Operates outside your app without business rules or transactions | **Multi-language SDKs wired directly into business code, RBAC, and transactions** |
| **UI Page Control** | No native control over existing business screens | Screenshot/coordinate clicking — slow, brittle on UI updates, hard to audit | **Built-in Page Bridge with explicit filter, navigation, and form actions** |
| **Developer Velocity** | Rebuild auth, endpoints, and prompts manually on a canvas | Lacks standardized integration kits and engineering verification | **Drop-in full-stack SDKs + AI Coding guided refactoring via platform MCP** |
| **Identity & Safety** | Disconnected user accounts; manual permission remapping | Personal-tool mindset; lacks enterprise ACL and write approvals | **Verified employee identity passthrough, original app auth, and idempotent write approvals** |
| **Governance & Evolution** | App-level logs only; hard to govern across users and tools | Local execution invisible to IT and management | **Unified Operations Center + Agent exploration → Workflow crystallization → Skill reuse** |

> **In short:** Workflow builders sit outside your apps, and general agents lack business rules and enterprise visibility. **ReachAI lives inside your existing business systems**—giving developers drop-in components, agents explicit page control, and managers full oversight.

---

## Full-Stack Developer Components Built for Fast App Modernization

ReachAI packages agent execution, model routing, RAG retrieval, isolated sandboxes, identity propagation, write approvals, and UI automation into ready-to-use components so engineering teams don't rebuild AI plumbing from scratch:

| Component Layer | What Developers Get | Best For |
| --- | --- | --- |
| **Backend SDKs (6 Languages · MIT)** | Java (Spring Boot 2/3 Starter), C#, Python, Node.js, Go, PHP; plus zero-code OpenAPI / Postman / HAR import for legacy apps | Expose existing service methods with one annotation while keeping native RBAC and DB transactions |
| **Unified `ReachAiClient`** | One-line calls to LLMs (chat, structured JSON, streaming, OCR, speech), knowledge search (RAG), workflows, entity memory (`ReachStore`), and versioned prompts | Embed AI capabilities directly inside business services without managing provider keys or RAG pipelines |
| **Frontend Embed & Page Control** | `Embed Chat SDK` mounts a context-aware assistant in your existing layout; `Page Bridge` registers explicit filter, jump, and form actions; plus [document workspace embedding](docs/developer/embed-documents.md) | Reliable in-page UI automation without fragile screenshot clicking |
| **AI Coding Assisted Refactoring** | Connect Codex, Claude Code, Cursor, or TRAE via platform MCP to scan pages/APIs, generate integration code, and verify live behavior | Modernizing legacy systems in hours instead of days |

### A Few Lines of Code to Wire Into Your App

**Backend (Java example)** — annotate existing methods and compose agents or call models, RAG, and workflows with built-in components (see [Java Starter](docs/developer/java-starter.md), [Java Agent/Workflow Definitions](docs/developer/java-definitions.md), [Models & Knowledge Client](docs/developer/java-resources.md), and [C# / Python / Node.js / Go / PHP SDKs](docs/developer/other-sdks.md)):

```java
// 1. Expose an existing business method while reusing native employee permissions & transactions
@ReachCapability(name = "order.refund.quote", title = "Calculate Refundable Amount",
        sideEffect = ReachSideEffectLevel.READ, businessIdentityRequired = true)
public RefundQuote quote(@ReachParam(name = "orderId") String orderId) {
    return orderService.quoteRefundForCurrentEmployee(orderId);
}

// 2. Define an agent in code backed by governed models, version-pinned workflows, and skills
ReachAgent.define("after-sales")
        .model("customer-service")                    // Unified model gateway & failover
        .workflow(refundQuote)                        // Version-pinned workflow execution
        .skill("company/after-sales-reply", "1.2.0")  // Audited team Skill package
        .build();
```

**Frontend (JS / TS example)** — mount the embedded assistant and explicitly register allowed UI actions (see [Embed Chat Guide](docs/developer/embed-chat.md)):

```javascript
// 1. Explicitly register allowed page actions (fast, auditable, resilient to CSS changes)
const bridge = ReachAI.createEafPageBridge({ route: '/erp/product/product' })
bridge.registerAction('erp.product.filterByName', async ({ name }) => {
  queryParams.name = name
  await getList()
  return { status: 'SUCCESS' }
})

// 2. Embed the assistant in your app; your backend issues short-lived employee tokens
await ReachAI.createEafChat({
  mount: '#reachai-chat', agentId: 'erp-assistant', apiBase: REACHAI_URL,
  pageAwareness: true, bridge, tokenProvider: fetchBusinessEmbedToken
})
```

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-sdk-access.webp"><img src="docs/images/manual/dev-sdk-access.webp" alt="Project integration workbench and AI coding handoff" width="100%" /></a><br />
      <strong>AI Coding Handoff</strong> · Delegate SDK wiring and self-checks to Codex / Claude Code / Cursor
    </td>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-page-assistant.webp"><img src="docs/images/manual/dev-page-assistant.webp" alt="Page access center and explicit page action governance" width="100%" /></a><br />
      <strong>Page Access Center</strong> · Discover pages, audit explicit UI actions, and manage releases
    </td>
  </tr>
</table>

---

## Continuous Evolution + Management Oversight

### 1. Break the "Flexible vs. Deterministic" Trade-off: Agent → Workflow → Skill

- **Agents explore new demands:** Reason over authorized capabilities without requiring up-front flowcharts for every edge case.
- **Improve workflows.** [Workflow Improvement](docs/manager/evolution.md) brings together changes to existing workflows and new drafts based on repeated calls. Review the evidence, test business outcomes, and approve publication and agent version changes separately.
- **Skills compound team know-how:** Package proven practices into reviewed `SKILL.md` bundles reusable across teams.

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-workflow-studio.webp"><img src="docs/images/manual/dev-workflow-studio.webp" alt="ReachAI Workflow Studio visual and AI-assisted authoring" width="100%" /></a><br />
      <strong>Workflow Studio</strong> · AI-assisted authoring, sandbox debugging, Dify/n8n import & versioning
    </td>
    <td width="50%" align="center">
      <strong><a href="docs/manager/evolution.md">Workflow Improvement</a></strong><br /><br />
      <a href="docs/manager/evolution.md#核对流程改进建议">Improve a workflow</a> · If the agent often requests five rows instead of ten, should the default change?<br /><br />
      <a href="docs/manager/evolution.md#提炼新流程">Draft a new workflow</a> · Does the inventory lookup use the same product ID returned by the search?
    </td>
  </tr>
</table>

### 2. Full Visibility for Managers: Usage, Cost, Approvals, and Audit Trails

- **Unified Operations View:** Track conversations, tool call success rates, token spend, and captured skills by app, employee, and AI client (embedded chat, Codex, Claude Code, etc.).
- **High-Frequency Demand Insights:** Desensitized activity analytics surface where employees spend time and hit errors, guiding your next modernization sprint.
- **Identity, Write Approvals & Traces:** Your backend enforces final data permissions and transactions; sensitive writes support **argument freezing, human approval, and duplicate-request deduplication**, backed by end-to-end traces.

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/manager-dashboard.webp"><img src="docs/images/manual/manager-dashboard.webp" alt="ReachAI Operations Dashboard" width="100%" /></a><br />
      <strong>Agent Operations Center</strong> · Real-time throughput, token distribution, and risk alerts
    </td>
    <td width="50%" align="center">
      <a href="docs/images/manual/manager-usage.webp"><img src="docs/images/manual/manager-usage.webp" alt="AI usage tracking by employee and AI client" width="100%" /></a><br />
      <strong>AI Usage Governance</strong> · Per-employee & per-client stats, write approvals, and audit exports
    </td>
  </tr>
</table>

<details>
<summary><strong>Verified Safety Proof: Idempotent Write Approvals in the Yudao ERP Demo (v0.1.0)</strong></summary>

In the [Yudao ERP example](docs/developer/yudao-example.md), customer creation requires approval. Reviewers inspect the requesting employee, source client, business operation, and frozen arguments, while the ERP's native `@PreAuthorize` enforces final access control (see full verification details in [Release v0.1.0](https://github.com/w8123/EnterpriseAgentFramework/releases/tag/v0.1.0)):

| Action in the Yudao Demo | Customer Records in ERP |
| --- | --- |
| Employee without permission requests customer creation | `0` — denied and logged by ReachAI |
| Authorized employee submits the same request twice while pending | `0` — deduplicated into one pending approval |
| Reviewer approves and ERP commits the transaction | `1` — created with the requesting employee as creator |
| Reviewer attempts to approve the same request again | `1` — duplicate approval rejected |

<p align="center">
  <img src="docs/images/manual/manager-approval-dialog.webp" alt="Write approval dialog showing requester, source client, and frozen arguments" width="760" />
</p>

</details>

---

## Quick Start

### Option 1: One-Command Install (Recommended · Pre-Built Docker Images)

Deploy ReachAI in minutes without building from source (supports MySQL 8 and [Dameng DM8](docs/admin/install.md#使用达梦-dm8)):

```bash
# Linux server (team deployment)
curl -fsSL https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.sh | sudo bash -s -- --server

# Linux / macOS local evaluation
curl -fsSL https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.sh | bash
```

```powershell
# Windows (requires Docker Desktop)
irm https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.ps1 | iex
```

Manage the installation via `reachai status / doctor / logs / backup / upgrade`. See the [Installation Guide](docs/admin/install.md) and [Operations Guide](docs/admin/operations.md).

Use a dedicated empty database or schema for a new installation. For existing deployments, [check the database](sql/README.md#版本检查与升级) with the target release first. If the database uses the old version history or has tables but no recorded version, keep it intact and install into a separate empty database. `reachai upgrade` does not migrate existing databases.

### Option 2: Run the Full Yudao ERP Demo Locally

If you have run the demo before, [check the database version and volumes](deploy/quickstart/README.md#启动) before replacing any configuration. Keep the original settings and data.

Starts ReachAI together with a pre-integrated open-source Yudao ERP (`http://localhost:48080` and `http://localhost:18080`, local demo login `admin` / `admin123`):

```bash
git clone --depth 1 https://github.com/w8123/EnterpriseAgentFramework.git
cd EnterpriseAgentFramework/deploy/quickstart
cp .env.example .env          # Optional: set LLM_PROVIDER & LLM_API_KEY (use Copy-Item on PowerShell)
docker compose up -d --build
```

> First source build typically takes 15–30 minutes (8 GB+ free RAM recommended). To explore immediately without installing, use the **Live Admin Demo** and **Live ERP Demo** links at the top. See [Try in 10 Minutes](docs/start/try-in-10-minutes.md) and [Quickstart Guide](deploy/quickstart/README.md).

<details>
<summary><strong>Option 3: Run From Source (JDK 17 + Maven + Node.js 20+)</strong></summary>

```bash
./dev.sh up          # Windows PowerShell: .\dev.ps1 up
```

By default, the first service to start initializes an empty database and generates local secrets. The script starts MySQL 8, builds the backend services and admin UI, and launches them (`http://localhost:5200`, local login `admin` / `admin123`). Milvus, Docling, MinIO / S3, and Redis are optional. See [Build & Run](docs/development.md#构建与启动).

</details>

---

## Architecture & Documentation

```mermaid
flowchart LR
    subgraph DEV[1. Developer Integration Kits]
        SDK[6-Language SDKs & ReachAiClient<br/>Java / C# / Python / Node / Go / PHP]
        PAGE[Embed Chat + Page Bridge<br/>Page Awareness / Explicit Actions / Docs]
        LEGACY[Zero-Code Legacy Import<br/>OpenAPI / Postman / HAR]
    end

    subgraph ENTRY[2. Unified Entry Points]
        UI[In-App Embedded Assistant]
        TOOL[Employee Codex / Claude Code / Portal]
        AUTO[App Code / Public API / Cron Automations]
    end

    subgraph CORE[3. ReachAI Enterprise Platform]
        CTRL[Control / Embed Gateway<br/>Auth · ACL · Write Approvals · Dual MCP / A2A]
        RUN[Runtime & Capability<br/>Agent · Workflow · Sandbox · Skill]
        DATA[Model & Knowledge<br/>Multi-Model Gateway · RAG · Memory]
        OPS[Operations & Governance<br/>Per-User/Tool Stats · Cost · Traces · Evals]

        UI & TOOL & AUTO --> CTRL --> RUN
        RUN --> DATA
        RUN -- Verified Employee Identity / Signed Callback --> SDK & LEGACY
        RUN -. Explicit Page Action Contract .-> PAGE
        RUN -. Traces & Usage Insights .-> OPS
    end
```

<details>
<summary><strong>Service Topology & Tech Stack</strong></summary>

| Service Module | Default Port | Responsibility |
| --- | ---: | --- |
| `reachai-control-service` | 18603 | Control / Embed Gateway: auth, employee tokens, page workbench, dual MCP / A2A, skills & approvals |
| `reachai-runtime-service` | 18604 | Runtime Host: AgentScope Supervisor, GraphSpec v2 engine, sandbox, traces, evals & automations |
| `reachai-capability-service` | 18605 | Capability Catalog: SDK registration heartbeats, method/HTTP contract snapshots, diffs & API market |
| `reachai-knowledge-service` | 18602 | Knowledge / Retrieval: Milvus + Docling RAG, external KBs, business index & memory projection (`/ai`) |
| `reachai-model-service` | 18601 | Model Gateway: model catalog, provider accounts, Chat / Vision / Embedding / Rerank / OCR / Speech (`/model`) |
| `reachai-document-service` | 18609 | Document Workspace: collaborative document editing & immutable versions (optional deployment) |

- **Stack:** Java 17 (core SDK and Boot 2 Starter support Java 8, Workflow JVM requires Java 17), Spring Boot 3.5, Spring Cloud, AgentScope, LangGraph4j, Vue 3 + TypeScript + Element Plus; supports MySQL 8 and Dameng DM8 with strict per-service [table ownership](docs/contracts/tables.md) (see [sql/README.md](sql/README.md)).

</details>

| Role / Topic | Guides |
| --- | --- |
| **Getting Started** | [What is ReachAI](docs/start/what-is-reachai.md) · [How One Prompt Becomes an ERP Action](docs/start/how-it-works.md) · [Local Demo](docs/start/try-in-10-minutes.md) |
| **Developers** | [Choose by Goal](docs/developer/overview.md) · [AI Coding Handoff](docs/developer/ai-tool-handoff.md) · [Java Starter](docs/developer/java-starter.md) · [Java Definitions](docs/developer/java-definitions.md) · [Embed Chat](docs/developer/embed-chat.md) · [All 6 SDKs](sdks/README.md) · [Yudao Example](docs/developer/yudao-example.md) |
| **Business & Managers** | [Use Assistant](docs/business/use-assistant.md) · [Own AI Tools](docs/business/own-ai-tool.md) · [Manager Workspace](docs/manager/workspace.md) · [Workflow Improvement](docs/manager/evolution.md) · [Permissions](docs/manager/permissions.md) · [Approvals](docs/manager/approvals.md) · [Usage](docs/manager/usage.md) |
| **Ops & Architecture** | [Install](docs/admin/install.md) · [Operations](docs/admin/operations.md) · [Verify source releases](docs/release-source.md) · [Product](docs/product.md) · [Architecture](docs/architecture.md) · [Security](docs/security.md) · [Current Scope](docs/status.md) |

> **Community & Contributions:** Join the community group above or open an [Issue](https://github.com/w8123/EnterpriseAgentFramework/issues) to share your integration use case. See [CONTRIBUTING.md](CONTRIBUTING.md), [AGENTS.md](AGENTS.md), and [SECURITY.md](SECURITY.md).

---

## License

- **Platform Services & Admin Console:** Licensed under the [ReachAI Open Source License (Apache 2.0 with Additional Commercial Terms)](LICENSE). **Free to self-host, audit, modify, and use internally within your organization.** Commercial SaaS hosting, third-party paid delivery, or brand/white-label removal requires a separate commercial license.
- **Client Integration SDKs & Frontend Bridge:** All 6 backend integration SDKs (Java, C#, Python, Node.js, Go, PHP), the frontend Embed Chat & Page Bridge SDKs, and examples are independently licensed under the permissive **MIT License** (see [LICENSE](LICENSE))—zero copyleft or commercial restrictions on your own business codebase.
