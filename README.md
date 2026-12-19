<p align="center">
  <img src="ai-admin-front/public/reachai-logo-horizontal.svg" alt="ReachAI" width="320" />
</p>

<h1 align="center">快速、安全完成业务系统智能化改造：<br />让 AI 以员工本人身份查数据、填表单、办业务</h1>

<p align="center">
  适用于 ERP、CRM、OA、eHR、采购、工单、合同、商城等各类已有与在研业务系统。<br />
  <strong>不推翻原有系统 · 沿用原系统权限 · 写操作可审批 · 上线后自进化</strong>
</p>

<p align="center">
  <a href="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/ci.yml"><img src="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/ci.yml/badge.svg" alt="CI" /></a>
  <a href="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/codeql.yml"><img src="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/codeql.yml/badge.svg" alt="CodeQL" /></a>
  <a href="https://scorecard.dev/viewer/?uri=github.com/w8123/EnterpriseAgentFramework"><img src="https://api.scorecard.dev/projects/github.com/w8123/EnterpriseAgentFramework/badge" alt="OpenSSF Scorecard" /></a>
  <a href="https://www.bestpractices.dev/projects/17501"><img src="https://www.bestpractices.dev/projects/17501/badge" alt="OpenSSF Best Practices" /></a>
  <a href="SECURITY.md"><img src="https://img.shields.io/badge/Security-Policy-blue" alt="Security Policy" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0_with_Additional_Terms-blue" alt="ReachAI Open Source License" /></a>
</p>

<p align="center">
  <a href="https://reachai.w8123.com:9443/"><strong>访问官网</strong></a> ·
  <a href="https://reachaiconsole.w8123.com:9443/"><strong>在线体验工作台</strong></a> ·
  <a href="#快速开始"><strong>10 分钟本机体验</strong></a> ·
  <a href="#五大核心亮点"><strong>核心亮点</strong></a> ·
  <a href="#技术架构"><strong>技术架构</strong></a> ·
  <a href="docs/README.md"><strong>操作手册</strong></a>
</p>

<table>
  <tr>
    <td width="34%" align="center">
      <strong>了解 ReachAI</strong><br />
      <sub>产品场景、选型对比与完整文档中心</sub><br /><br />
      <a href="https://reachai.w8123.com:9443/" target="_blank" rel="noopener noreferrer"><strong>访问 ReachAI 官网 →</strong></a>
    </td>
    <td width="34%" align="center">
      <strong>在线体验工作台</strong><br />
      <sub>免安装体验接入、编排、审批与运营闭环</sub><br /><br />
      <a href="https://reachaiconsole.w8123.com:9443/" target="_blank" rel="noopener noreferrer"><strong>打开在线工作台 →</strong></a>
    </td>
    <td width="32%" align="center">
      <strong>学习交流群</strong><br />
      <a href="docs/images/readme-v2/ReachAI学习交流群.png">
        <img src="docs/images/readme-v2/ReachAI学习交流群.png" alt="ReachAI 学习交流群二维码" width="136" />
      </a><br />
      <sub>扫码交流接入与改造实践</sub>
    </td>
  </tr>
</table>

---

## 改造完成后，企业获得什么？

业务数据和规则留在原系统不动。**一次开放业务能力，四类 AI 入口共享同一套员工身份、调用权限与审计记录**：

| 使用入口 | 怎么用 | 典型一句话任务 |
| --- | --- | --- |
| **原业务页面助手** | 嵌入 ERP / OA / CRM 右下角，可筛选、跳转、填表 | “汇总我今天的待办，打开最紧急的一项” |
| **员工自己的 AI 工具** | 员工在 Claude Code / Codex 或免账号个人页里办业务、跑批 | “查上海仓低库存产品”“按 CSV 批量跑退款试算” |
| **业务代码与对外 API** | 后端 SDK 签名调用，或按多 API Key + 独立限流对外开放 | 售后试算、合同抽取审查直接嵌入原有业务流 |
| **定时与事件自动化** | 按 Cron 计划或外部 Webhook 自动运行，也可开放 MCP / A2A | 工作日早 9 点推送库存日报、新工单自动分派 |

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/26-erp-embedded-chat.png"><img src="docs/images/readme-v2/26-erp-embedded-chat.png" alt="ERP 产品页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>ERP · 产品与库存查询</strong>
    </td>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/32-oa-embedded-chat.png"><img src="docs/images/readme-v2/32-oa-embedded-chat.png" alt="OA 待办页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>OA · 今日待办汇总与页面跳转</strong>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/33-ehr-embedded-chat.png"><img src="docs/images/readme-v2/33-ehr-embedded-chat.png" alt="eHR 异常考勤页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>eHR · 异常考勤筛选</strong>
    </td>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/34-crm-embedded-chat.png"><img src="docs/images/readme-v2/34-crm-embedded-chat.png" alt="CRM 客户跟进页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>CRM · 客户动态总结与跟进计划</strong>
    </td>
  </tr>
</table>

## 和 Dify、n8n、Claude Code / OpenClaw 有什么不同？

| 平台类型 | 主要侧重 | ReachAI 的定位与互补关系 |
| --- | --- | --- |
| **Dify** 等 AI 应用平台 | 从零搭建独立 AI 应用与知识库 | 专注**已有业务系统改造**与员工身份穿透；支持直接导入 **Dify DSL** 并挂载 Dify 知识库 |
| **n8n** 等自动化流水线 | 用固定密钥串联 SaaS 接口 | 按**登录员工本人权限**办事，内建 DENY 优先 ACL 与写审批；支持导入 **n8n 工作流** |
| **Claude Code / OpenClaw** | 个人终端与编码智能体自主执行 | 作为企业**安全控制面**，让员工和开发者的 Claude Code / Codex 受控操作业务与平台 |

---

## 五大核心亮点

### 1. 双轨接入：能改代码用 6 语言 SDK，老系统零代码也能认出员工本人

- **六语言官方 SDK**：Java（Spring Boot 2/3）、C#、Python、Node.js、Go、PHP（原生 / Laravel / ThinkPHP）统一注册、签名与身份桥。
- **老系统零代码导入**：支持 OpenAPI、Postman、**浏览器抓包 HAR**、`curl` 与 AI 扫代码批量上传，按「**接入进度**」向导一步步跑通。
- **零改动打通个人权限**：支持「**登录换令牌**」与 5 秒热生效的内网白名单；仅有登录接口的老系统也可直接用**员工本人令牌**调接口，并一键生成 **0 Token 消耗流程**。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-sdk-access.webp"><img src="docs/images/manual/dev-sdk-access.webp" alt="双轨项目接入" width="100%" /></a><br />
      <strong>双轨项目接入</strong> · 六语言 SDK 与 OpenAPI / HAR 零代码接入
    </td>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-retrofit.webp"><img src="docs/images/manual/dev-retrofit.webp" alt="AI 辅助业务能力改造" width="100%" /></a><br />
      <strong>AI 辅助改造</strong> · AI 扫代码列候选，开发者勾选后补齐声明并验收
    </td>
  </tr>
</table>

<details>
<summary><strong>查看 Java 注解示例与 AI Coding 验收机制</strong></summary>

```java
@ReachCapability(
    name = "purchase.createApplication",
    title = "创建采购申请",
    description = "创建采购申请草稿，提交前需要用户确认",
    sideEffect = ReachSideEffectLevel.WRITE,
    businessIdentityRequired = true,
    requiredRoles = {"PURCHASE_APPLICANT"}
)
public PurchaseApplication create(
        @ReachParam(name = "reason", description = "采购事由", required = true) String reason,
        @ReachParam(name = "items", description = "采购明细", required = true) List<PurchaseItem> items) {
    // 复用原业务系统的领域服务、行级权限和事务
}
```

- **有证据的系统盘点**：先识别页面、路由与接口地图；只读分析明确区分已确认事实、技术推断与待确认问题，附带代码位置与验收条件。
- **可核验的 AI Coding 交付**：通过平台 MCP 一次性领取码交接给 Codex / Claude Code / Cursor；只有代码、SDK 回调、页面会话与运行 Trace 全部闭环才算验收通过。详见 [系统接入](docs/integration.md) 与 [AI Coding](docs/ai-coding.md)。

</details>

### 2. 一次接入四端协同：显式协议驱动原页面，免账号连接员工 AI 工具

- **不靠截图猜坐标**：`eafPageBridge.ts` 将页面筛选、填表与跨页导航注册为显式契约动作，速度快、改样式不坏、权限可控。
- **员工免管理员开号**：从业务页面一键打开员工个人页，把自己的 Claude Code / Codex 连上业务系统，或用**工作流应用**填表、多轮追问、CSV/JSON 批量跑批。
- **按角色分工的管理台**：开发人员、管理人员、平台管理员与「**我的**」四套工作台一键切换，各司其职。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/business-portal-setup.webp"><img src="docs/images/manual/business-portal-setup.webp" alt="员工免账号个人页" width="100%" /></a><br />
      <strong>员工个人页</strong> · 连接 Claude Code / Codex、使用工作流应用与个人记忆
    </td>
    <td width="50%" align="center">
      <a href="docs/images/manual/manager-dashboard.webp"><img src="docs/images/manual/manager-dashboard.webp" alt="按角色分工的工作台" width="100%" /></a><br />
      <strong>多角色工作台</strong> · 全局掌握使用人数、运行效果与风险待办
    </td>
  </tr>
</table>

### 3. 双引擎编排：Agent 灵活接新需求，Workflow 稳跑高频业务

- **免编排起步，固定流程兜底**：开启「**可使用本项目全部已接入能力**」即可直接按员工身份组合办事；成熟高频场景走版本固定的 GraphSpec v2 流程。
- **生产级执行内核**：支持逐字流式与中断、JSON Schema 严格输出、多模态图片、有界只读 ReAct 循环、Python 沙箱、Docling 文档抽取、外部 MCP 调用与并发 DAG。
- **可视化与代码双向打通**：支持导入 **Dify / n8n**、实时导出 **Java / Python / Node.js 源码**、JDK 17 进程内只读运行，以及耗时瀑布流、节点 Pin/Mock 与批量调试。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-workflow-studio.webp"><img src="docs/images/manual/dev-workflow-studio.webp" alt="Workflow Studio 编排与调试" width="100%" /></a><br />
      <strong>Workflow Studio</strong> · 交给我的 AI、Dify/n8n 导入、三端源码导出与瀑布流调试
    </td>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-agent-overview.webp"><img src="docs/images/manual/dev-agent-overview.webp" alt="Agent 配置与版本治理" width="100%" /></a><br />
      <strong>Agent 配置</strong> · 全能力直连开关、Workflow 白名单、记忆策略与版本发布
    </td>
  </tr>
</table>

<details>
<summary><strong>查看知识库（本地 + RAGFlow / ima / Dify）、业务索引与代码调用机制</strong></summary>

- **本地 + 外部知识库融合**：本地通过 Docling 解析 PDF / Office 并入库 Milvus，支持元数据过滤与无证据拒答；同时原生对接 **RAGFlow、腾讯 ima、Dify** 外部知识库，无需重复搬迁文档。
- **回源鉴权业务索引（`bizindex`）**：SDK 推送业务摘要仅用于检索发现，消费前必须携带当前员工签名身份回调原系统实时校验行级权限。
- **三端代码驱动与可观测**：Java / Python / Node.js 均提供 `ReachGraph` 代码构图与 `ReachWorkflowClient` 签名客户端（支持跨实例幂等、业务单号反查、OpenTelemetry OTLP Trace 与批处理）。详见 [Workflow](docs/workflow.md) 与 [数据与模型](docs/data.md)。

</details>

### 4. 企业级安全防线 + 平台 AI 自举：管得住业务，也能让 AI 安全管平台

- **真实身份与写操作审批**：凭证按用途隔离，调用权限 DENY 优先。开启员工写审批后，申请时冻结参数，通过并复核后以员工身份执行一次，原系统保留最终鉴权。
- **飞书 / 钉钉 / 企微卡片协同**：工作流人工确认支持超时自动走兜底分支，并可推送外部 IM 交互卡片经签名回调一键完成审批。
- **平台 AI 自举（覆盖 329+ 管理操作）**：开发者和管理员可把自己的 Codex / Claude Code 连上 `/mcp/platform`，配合乐观修订锁与「**待办与审核**」本人批准安全代办配置，密钥全程只存指纹。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/manager-approvals.webp"><img src="docs/images/manual/manager-approvals.webp" alt="写操作冻结审批" width="100%" /></a><br />
      <strong>写操作冻结审批</strong> · 核对员工身份与冻结参数，批准后单次安全执行
    </td>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-handoff.webp"><img src="docs/images/manual/dev-handoff.webp" alt="交给我的 AI 场景交接" width="100%" /></a><br />
      <strong>「交给我的 AI」</strong> · 一键复制当前任务上下文，人机协同配置与运维
    </td>
  </tr>
</table>

### 5. 上线后持续自进化：越用越快、越用越省、越用越准

- **直达流程自动沉淀**：自动发现高频重复的只读提问并转为直达流程，跳过规划与改写两轮大模型调用，相同问题甚至零模型直达。
- **员工操作主动感知**：脱敏采集员工高频操作、搜索词与报错，AI 归纳后在业务页面助手主动推送**快捷操作气泡与防错提醒**。
- **真实数据每日自动评测**：绑定只读评测账号后，平台每天读取一页真实业务数据自动出题评测，配合 LLM 裁判、模型成本核算与标准 `SKILL.md` 经验沉淀形成持续改进闭环。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/manager-usage.webp"><img src="docs/images/manual/manager-usage.webp" alt="AI 使用情况、费用与自动优化" width="100%" /></a><br />
      <strong>使用情况与自动优化</strong> · 按人/按工具统计调用、Token 费用、主动感知与每日评测
    </td>
    <td width="50%" align="center">
      <a href="docs/images/manual/manager-run-center.webp"><img src="docs/images/manual/manager-run-center.webp" alt="运行中心与评测闭环" width="100%" /></a><br />
      <strong>运行中心（RunOps & EvalOps）</strong> · 全链路轨迹回查、评测对比与沉淀标准 Skill
    </td>
  </tr>
</table>

---

## 快速开始

### 方式一：一条命令安装（服务器部署或个人电脑试用）

无需编译源码，自动拉取预构建镜像并输出访问地址与随机管理员密码：

```bash
# Linux 服务器（团队正式使用）
curl -fsSL https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.sh | sudo bash -s -- --server
# Linux / macOS 个人电脑试用
curl -fsSL https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.sh | bash
```

```powershell
# Windows（需先安装并启动 Docker Desktop）
irm https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.ps1 | iex
```

装好后通过 `reachai status / doctor / logs / backup / upgrade` 管理，详见 [安装 ReachAI](docs/admin/install.md) 与 [日常运维](docs/admin/operations.md)。

### 方式二：10 分钟一键体验（自带已接好的开源芋道 ERP）

一条命令同时拉起 ReachAI 与接好演示数据的芋道 ERP，直接体验页面右下角助手和 Claude Code / Codex 员工连接：

```bash
cd deploy/quickstart
cp .env.example .env          # 可选：填大模型 API Key（仅测员工 MCP 工具可不填）
docker compose up -d --build
```

打开 `http://localhost:48080`（芋道 ERP）和 `http://localhost:18080`（ReachAI 管理台），演示账号均为 `admin / admin123`。详见 [一键体验说明](deploy/quickstart/README.md)。

### 方式三：开发者从源码启动

环境要求：**JDK 17 + Maven**、**Node.js 20+ + npm**、**Docker**（仅用于拉起本机 MySQL；已有 MySQL 8 可不装）。

```bash
./dev.sh up          # Windows PowerShell：.\dev.ps1 up
```

自动生成配置与本机密钥 → 启动并初始化空库（`sql/initV2.sql`）→ 编译启动五服务与管理端（`http://localhost:5200`，本地体验账号 `admin / admin123`；对外部署前请修改初始密码并关闭本地体验登录）。IDEA 启动与调试方式见 [开发指南](docs/development.md#构建与启动)。

---

## 技术架构

```mermaid
flowchart LR
    subgraph ACCESS[1. 双轨接入与改造]
        SDK_SYS[六语言 SDK 系统<br/>Java / C# / Python / Node / Go / PHP]
        LEGACY_SYS[零代码存量系统<br/>OpenAPI / HAR / 登录接口]
        CATALOG[Capability & API 目录<br/>契约快照 / 登录换令牌 / 内网白名单]
        SDK_SYS & LEGACY_SYS --> CATALOG
    end

    subgraph ENTRY[2. 四端统一入口]
        EMBED[原页面助手 + Page Bridge]
        EMP_AI[员工 Claude / Codex & 个人页]
        EXT_API[业务代码 & 多 Key API]
        AUTO_IN[Cron / Webhook 自动化]
    end

    subgraph CORE[3. 受控运行与自进化底座]
        CONTROL[Control / Embed Gateway<br/>九大凭证域 / 员工令牌 / 待办与审核 / 双 MCP]
        RUNTIME[AgentScope + GraphSpec v2<br/>流式 LLM / Python 沙箱 / Docling / 直达流程]
        DATA[Model & Knowledge<br/>Milvus / RAGFlow·ima·Dify / 回源业务索引]
        EVOLVE[RunOps & 自进化<br/>真实数据自动评测 / 主动感知 / Skill 沉淀]

        EMBED & EMP_AI & EXT_API & AUTO_IN --> CONTROL --> RUNTIME
        RUNTIME --> DATA
        RUNTIME -- 员工本人身份 / 签名回调 --> SDK_SYS & LEGACY_SYS
        RUNTIME -. 轨迹 / 费用 / 自动沉淀 .-> EVOLVE
    end

    CATALOG -. 编排与发布固定版本 .-> RUNTIME
```

| 服务 | 默认端口 | 职责定位 |
| --- | ---: | --- |
| `reachai-model-service` | 18601 | Model Gateway：模型目录、提供商账号、Chat / Vision / Embedding / Rerank 与单价元数据（`/model`） |
| `reachai-knowledge-service` | 18602 | Knowledge / Retrieval：本地 Milvus + Docling 知识库、RAGFlow / ima / Dify 外部库、业务索引与记忆投影（`/ai`） |
| `reachai-control-service` | 18603 | Control / Embed Gateway：认证与员工业务令牌、项目与页面工作台、双 MCP、A2A、Skill、主动感知与「待办与审核」 |
| `reachai-runtime-service` | 18604 | Runtime Host：AgentScope Supervisor、GraphSpec v2 内核、Trace / OTLP、RunOps、EvalOps 与自动化调度 |
| `reachai-capability-service` | 18605 | Capability Catalog：SDK 注册心跳、业务方法与 HTTP API 契约快照、Diff 评审、试调用与 API 市场 |

<details>
<summary><strong>查看技术栈清单、平台能力矩阵与当前实现边界</strong></summary>

### 主要技术栈

- **后端内核**：Java 17、Spring Boot 3.5.16、Spring Cloud 2025.0.3、AgentScope 2.0.5、LangGraph4j 1.8.27、db-scheduler 16.12.0、GraalJS / 隔离 Python 沙箱
- **接入与本地运行**：Java 8 SDK & Spring Boot 2/3 Starter、`reachai-workflow-jvm`（JDK 17 本地只读运行器）、C# ASP.NET Core 10、Python FastAPI、Node.js Express、Go、PHP SDK
- **前端与页面桥**：Vue 3.5、TypeScript 5.9、Element Plus、Pinia、Vue Flow、Vite 6、Embed Chat SDK、Page Bridge
- **存储与可选依赖**：MySQL 8.0+（单库严格分表所有权，见 [表所有权](docs/contracts/tables.md)）；Milvus 2.4、Docling、MinIO / S3、Redis 按需启用

### 能力全景与准入说明

- **四大清晰资产边界**：Capability（业务方法与 HTTP API）是业务资产，Tool 是调用投影，Workflow 是版本固定的 GraphSpec 执行图，Skill 是经过治理的标准 `SKILL.md` 包。
- **环境升级与当前边界**：已有环境升级前请核对 [数据库升级清单](sql/README.md)；多语言生产联调、外部 IM 实网回调及受控冻结项（A2A 异步扩展、Managed Executor 多租户集群、逐文件运行时检索授权）的详细边界以 [当前边界](docs/status.md) 为准。

</details>

---

## 文档导航与 AI 工具入口

> **给 Codex / Claude Code / Cursor 等编码工具**：协助安装排障请读 [安装 ReachAI](docs/admin/install.md#让-ai-编程工具帮你部署)；在仓库开发请按 [AGENTS.md](AGENTS.md) → [手册首页](docs/README.md) → [AI 阅读入口](docs/for-agents.md) → [当前边界](docs/status.md) 顺序核对真实代码与 SQL。

| 角色 / 主题 | 推荐阅读 |
| --- | --- |
| **新手入门** | [ReachAI 是什么](docs/start/what-is-reachai.md) · [一句话怎么变成一次 ERP 操作](docs/start/how-it-works.md) · [10 分钟本机体验](docs/start/try-in-10-minutes.md) · [名词解释](docs/start/glossary.md) |
| **业务人员** | [在业务系统里用助手](docs/business/use-assistant.md) · [在自己的 Claude / Codex 里办业务](docs/business/own-ai-tool.md) · [我的个人页与工作流应用](docs/business/my-portal.md) · [个人记忆](docs/business/memory.md) |
| **管理人员** | [管理人员工作台](docs/manager/workspace.md) · [开通员工使用](docs/manager/open-to-employees.md) · [调用权限](docs/manager/permissions.md) · [审批操作](docs/manager/approvals.md) · [使用情况与自动评测](docs/manager/usage.md) · [自动化](docs/manager/automations.md) |
| **平台管理员** | [安装 ReachAI](docs/admin/install.md) · [第一次登录](docs/admin/first-login.md) · [账号、角色与认证源](docs/admin/accounts-and-roles.md) · [日常运维](docs/admin/operations.md) |
| **开发者** | [从业务目标选路径](docs/developer/overview.md) · [让自己的 AI 协助接入](docs/developer/ai-tool-handoff.md) · [Java Starter](docs/developer/java-starter.md) · [Java 定义 Agent/Workflow](docs/developer/java-definitions.md) · [C# / Python / Node / Go / PHP](docs/developer/other-sdks.md) · [零代码导入 OpenAPI / HAR](docs/developer/openapi-import.md) · [Workflow 编排](docs/developer/first-workflow.md) · [嵌入助手](docs/developer/embed-chat.md) · [嵌入文档工作台](docs/developer/embed-documents.md) · [芋道 ERP 实战](docs/developer/yudao-example.md) |
| **架构与治理** | [产品概念](docs/product.md) · [架构边界](docs/architecture.md) · [开放协议与双 MCP](docs/protocols.md) · [身份与安全](docs/security.md) · [数据与模型](docs/data.md) · [当前边界](docs/status.md) · [安全政策](SECURITY.md) · [参与贡献](CONTRIBUTING.md) |

## License

- **平台服务端与管理工作台**：基于 [ReachAI Open Source License（Apache 2.0 含商业附加条款）](LICENSE) 开放源码，支持组织内部免费部署、代码审计与二次扩展；向第三方提供托管云服务 / 商业项目交付或移除品牌标识（白标 OEM）需获取商业授权。
- **业务系统接入 SDK 与示例**：六语言接入 SDK（Java / C# / Python / Node.js / Go / PHP）及页面桥接 SDK 独立采用宽松的 **MIT License**（详见 [LICENSE](LICENSE) 与各 SDK 目录），对接入方自有业务系统代码零传染、零附加限制。
