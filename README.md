<p align="center">
  <img src="ai-admin-front/public/reachai-logo-horizontal.svg" alt="ReachAI" width="300" />
</p>

<h1 align="center">助力企业业务系统快速用上 AI：<br />让 AI 以员工本人身份查数据、操作页面、办业务</h1>

<p align="center">
  面向 ERP、CRM、OA、eHR、工单、商城等系统的企业级智能体开发平台。平台开放源码，组织内部自用免费，商业交付需另行授权。<br />
  <strong>开箱即用的前后端开发组件 · 显式操作业务页面 · 沿用原系统权限 · 管理者全局可监管</strong>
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
  <a href="README.en.md"><strong>English</strong></a> ·
  <a href="https://reachai.w8123.com/"><strong>访问官网</strong></a> ·
  <a href="https://reachaiconsole.w8123.com:9443/"><strong>在线管理台</strong></a> ·
  <a href="https://yudao.w8123.com:9443/index"><strong>在线芋道 ERP</strong></a> ·
  <a href="#快速开始"><strong>快速开始</strong></a> ·
  <a href="docs/README.md"><strong>完整文档</strong></a>
</p>

<table>
  <tr>
    <td width="33%" align="center">
      <strong>了解 ReachAI</strong><br />
      <sub>产品全景、选型对比与文档中心</sub><br /><br />
      <a href="https://reachai.w8123.com/" target="_blank" rel="noopener noreferrer"><strong>访问 ReachAI 官网 →</strong></a>
    </td>
    <td width="35%" align="center">
      <strong>免安装在线体验</strong><br />
      <sub>直接体验管理台与已接好的芋道 ERP</sub><br /><br />
      <a href="https://reachaiconsole.w8123.com:9443/" target="_blank" rel="noopener noreferrer"><strong>打开管理台演示 →</strong></a><br />
      <a href="https://yudao.w8123.com:9443/index" target="_blank" rel="noopener noreferrer"><strong>体验芋道 ERP 助手 →</strong></a>
    </td>
    <td width="32%" align="center">
      <strong>学习交流群</strong><br />
      <a href="docs/images/readme-v2/ReachAI学习交流群.png">
        <img src="docs/images/readme-v2/ReachAI学习交流群.png" alt="ReachAI 学习交流群二维码" width="144" />
      </a><br />
      <sub>扫码交流接入与业务系统改造实践</sub>
    </td>
  </tr>
</table>

---

## 一句话操作业务系统：改造完成后长什么样？

**不换原系统、不改员工习惯。** 一次开放业务能力，**原页面嵌入助手**与**员工自己的 AI 工具**（Codex、Claude Code、WorkBuddy 等）共用同一套员工身份、调用权限与审计记录：

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/26-erp-embedded-chat.png"><img src="docs/images/readme-v2/26-erp-embedded-chat.png" alt="ERP 产品页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>ERP · 查产品、查分仓库存与建单</strong>
    </td>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/32-oa-embedded-chat.png"><img src="docs/images/readme-v2/32-oa-embedded-chat.png" alt="OA 待办页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>OA · 汇总今日待办并跳转处理页</strong>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/33-ehr-embedded-chat.png"><img src="docs/images/readme-v2/33-ehr-embedded-chat.png" alt="eHR 异常考勤页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>eHR · 按当前权限筛选异常考勤</strong>
    </td>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/34-crm-embedded-chat.png"><img src="docs/images/readme-v2/34-crm-embedded-chat.png" alt="CRM 客户跟进页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>CRM · 总结客户动态并填写跟进计划</strong>
    </td>
  </tr>
</table>

---

## 为什么选 ReachAI？对比 Dify 与通用智能体

| 对比维度 | Dify / 扣子等编排平台 | 通用智能体（WorkBuddy / OpenClaw 等） | **ReachAI** |
| --- | --- | --- | --- |
| **与业务系统关系** | 外挂数据孤岛，只能调外部 HTTP 接口 | 游离在系统外围，难理解业务规则与事务 | **集成多语言 SDK，直连业务代码、权限与事务** |
| **操作业务页面** | 不支持操作原页面，停留在独立对话页 | 靠截图猜坐标 / 模拟点击，慢、改版易坏、难审计 | **内置 Page Bridge，显式注册筛选、跳转、填表动作** |
| **开发者改造效率** | 需在画布手工重拼接口、鉴权与提示词 | 缺少标准业务接入组件与工程验收闭环 | **开箱即用前后端组件库 + AI Coding 一句提示词自动改造** |
| **身份与安全边界** | 账号权限割裂，需逐项二次映射 | 偏个人工具视角，缺企业授权与写审批 | **透传员工真实身份，原系统保留最终鉴权，写操作可审批防重** |
| **管理者监管与演进** | 偏应用级日志，难按部门/员工/工具统管 | 个人本地执行，企业看不见、管不住 | **统一运营中心全局可查；Agent 探新 → Workflow 固化 → Skill 沉淀** |

> **一句话总结**：Dify 等偏外挂孤岛，通用智能体缺业务约束与企业监管；**ReachAI 与业务系统一体**，给开发者开箱组件、让 AI 真正能操作页面、让管理者看得清也管得住。

---

## 为开发者封装的全栈 AI 组件：极速改造业务系统

ReachAI 把智能体内核、模型网关、知识检索、隔离沙箱、身份透传、写操作审批与页面操控全部封装为标准组件，开发者不用从零拼装 AI 基础设施：

| 组件层 | 为开发者提供什么 | 适用场景 |
| --- | --- | --- |
| **后端接入 SDK（6 语言 · MIT）** | Java（Spring Boot 2/3 Starter）、C#、Python、Node.js、Go、PHP；老系统支持 OpenAPI / Postman / HAR 零代码导入 | 一行注解暴露原业务方法，直接复用原系统登录态、数据权限与事务 |
| **统一业务客户端 `ReachAiClient`** | 一行代码调大模型（对话 / 结构化 JSON / 流式 / OCR / 语音）、查知识库（RAG）、跑工作流、读写长期记忆（`ReachStore`）、渲染提示词库 | 在现有业务代码里快速嵌入 AI 能力，无需自建模型鉴权与 RAG 管道 |
| **前端嵌入与页面操控组件** | `Embed Chat SDK` 几行代码挂载右下角助手并感知当前页面；`Page Bridge` 显式注册筛选、跳转、填表动作；支持嵌入[文档工作台](docs/developer/embed-documents.md) | 不改原页面布局、不靠截图模拟点击，精准驱动业务页面交互 |
| **AI Coding 自动改造** | 通过平台 MCP 对接 Codex、Claude Code、Cursor、TRAE，自动扫描页面与接口、生成改造代码并回传验收证据 | 存量业务系统批量提速改造，从天级压缩到小时级 |

### 几行代码，原生写进业务系统

**后端（Java 示例）** — 注解暴露原业务能力，用组件直接定义智能体或调用模型、知识库与工作流（详见 [Java Starter](docs/developer/java-starter.md)、[代码定义 Agent/Workflow](docs/developer/java-definitions.md)、[调用模型与知识库](docs/developer/java-resources.md) 与 [其他五语言 SDK](docs/developer/other-sdks.md)）：

```java
// 1. 一行注解开放原业务方法，直接沿用当前员工的数据权限与事务
@ReachCapability(name = "order.refund.quote", title = "核算可退金额",
        sideEffect = ReachSideEffectLevel.READ, businessIdentityRequired = true)
public RefundQuote quote(@ReachParam(name = "orderId") String orderId) {
    return orderService.quoteRefundForCurrentEmployee(orderId);
}

// 2. 几行代码定义智能体，把模型、固定流程、Skill 与托管执行器全部封装
ReachAgent.define("after-sales")
        .model("customer-service")                    // 统一模型网关与容灾
        .workflow(refundQuote)                        // 绑定版本固定的工作流
        .skill("company/after-sales-reply", "1.2.0")  // 复用团队审核过的 Skill
        .build();
```

**前端（JS / TS 示例）** — 挂载嵌入式助手，并显式注册允许 AI 执行的页面动作（详见 [嵌入业务页面](docs/developer/embed-chat.md)）：

```javascript
// 1. 显式注册当前页面允许 AI 执行的动作（精准可控、改样式不失效）
const bridge = ReachAI.createEafPageBridge({ route: '/erp/product/product' })
bridge.registerAction('erp.product.filterByName', async ({ name }) => {
  queryParams.name = name
  await getList()
  return { status: 'SUCCESS' }
})

// 2. 将助手嵌入业务系统右下角，由业务后端签发当前员工的短期令牌
await ReachAI.createEafChat({
  mount: '#reachai-chat', agentId: 'erp-assistant', apiBase: REACHAI_URL,
  pageAwareness: true, bridge, tokenProvider: fetchBusinessEmbedToken
})
```

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-sdk-access.webp"><img src="docs/images/manual/dev-sdk-access.webp" alt="项目接入工作台与 AI Coding 交接" width="100%" /></a><br />
      <strong>AI Coding 一键改造</strong> · 交给 Codex / Claude Code / Cursor 自动接入并自检
    </td>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-page-assistant.webp"><img src="docs/images/manual/dev-page-assistant.webp" alt="页面接入中心与页面动作治理" width="100%" /></a><br />
      <strong>页面接入中心</strong> · 扫描业务页面、审核显式动作契约与发布管理
    </td>
  </tr>
</table>

---

## 演进闭环 + 管理者全局监管：用得顺，更管得住

### 1. 打破“动态不稳、固定死板”两难：Agent 探新 · Workflow 固化 · Skill 沉淀

- **Agent 探新需求**：在授权边界内自主理解意图、组合已接入能力，新需求不用提前画图。
- **Workflow 改进**。在[流程改进](docs/manager/evolution.md)中复查已有流程的调整，或从重复调用中提炼新流程。先核对样本，再用业务用例验证草稿，由人决定是否发布和更新助手引用。
- **Skill 沉淀复用**：将验证过的成功经验审核打包为标准 `SKILL.md` 资产，全团队一键复用。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/dev-workflow-studio.webp"><img src="docs/images/manual/dev-workflow-studio.webp" alt="ReachAI Workflow Studio 编排与 AI 辅助构建" width="100%" /></a><br />
      <strong>Workflow Studio</strong> · AI 辅助编排、沙箱调试、导入 Dify/n8n 与版本发布
    </td>
    <td width="50%" align="center">
      <strong><a href="docs/manager/evolution.md">流程改进</a></strong><br /><br />
      <a href="docs/manager/evolution.md#核对流程改进建议">改进已有流程</a> · 助手常把列表从 10 条改为 5 条，是否值得调整默认值？<br /><br />
      <a href="docs/manager/evolution.md#提炼新流程">提炼新流程</a> · 查商品后再查库存，怎样确认两步使用了同一个商品编号？
    </td>
  </tr>
</table>

### 2. 管理者视角：谁在用、高频办什么、安不安全，一张视图全部看清

- **全量使用态势**：按业务系统、按员工、按 AI 工具（页面助手 + Codex / Claude Code 等）统一统计对话、调用成功率、Token 费用与沉淀 Skill。
- **看见高频需求**：脱敏感知员工在原系统的高频操作与痛点，洞察真实需求，指导下一轮智能化改造。
- **权限、审批与全链路可查**：透传员工真实身份，最终数据权限与事务仍由原业务系统校验；关键写操作支持**参数冻结 + 人工审批 + 幂等防重**，全程 Trace 可回溯。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/manual/manager-dashboard.webp"><img src="docs/images/manual/manager-dashboard.webp" alt="ReachAI 智能体运营中心" width="100%" /></a><br />
      <strong>智能体运营中心</strong> · 实时掌握运行态势、Token 分布与风险待办
    </td>
    <td width="50%" align="center">
      <a href="docs/images/manual/manager-usage.webp"><img src="docs/images/manual/manager-usage.webp" alt="按人与按工具统计 AI 使用情况" width="100%" /></a><br />
      <strong>AI 使用情况监管</strong> · 按员工、按工具统计调用、写审批与审计导出
    </td>
  </tr>
</table>

<details>
<summary><strong>查看安全实证：芋道 ERP 写操作审批与防重实测（v0.1.0）</strong></summary>

在 [芋道 ERP 示例](docs/developer/yudao-example.md) 中，新建客户开启了写操作审批。审核人可核对发起员工、来源工具、业务方法和提交时固定的参数，原 ERP 的 `@PreAuthorize` 仍执行最终权限校验（完整实测记录见 [v0.1.0 Release](https://github.com/w8123/EnterpriseAgentFramework/releases/tag/v0.1.0)）：

| 在芋道演示环境中执行的操作 | ERP 中的客户记录 |
| --- | --- |
| 无权限员工尝试新建客户 | 0 条，ReachAI 拦截并记录拒绝原因 |
| 有权限员工在待审批期间重复提交相同请求 | 0 条，自动去重，仅对应同一张审批单 |
| 管理员批准且复核与 ERP 执行成功 | 1 条，创建人记录为发起申请的员工本人 |
| 再次批准同一张审批单 | 重复审批被拒绝，仍为 1 条 |

<p align="center">
  <img src="docs/images/manual/manager-approval-dialog.webp" alt="芋道 ERP 写操作审批弹窗" width="760" />
</p>

</details>

---

## 快速开始

### 方式一：一条命令部署（推荐 · 预构建镜像）

无需编译源码，几分钟拉起整套 ReachAI 平台（支持 MySQL 8 与[达梦 DM8](docs/admin/install.md#使用达梦-dm8)）：

```bash
# Linux 服务器部署（团队使用）
curl -fsSL https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.sh | sudo bash -s -- --server

# Linux / macOS 本机试用
curl -fsSL https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.sh | bash
```

```powershell
# Windows（需先启动 Docker Desktop）
irm https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.ps1 | iex
```

装好后通过 `reachai status / doctor / logs / backup / upgrade` 运维管理，详见 [安装部署指南](docs/admin/install.md) 与 [日常运维](docs/admin/operations.md)。

新装使用专用空库或空模式。已有部署先用目标版本做[数据库检查](sql/README.md#版本检查与升级)。如果原库使用旧版本链或已有表但未登记，请保留原库，另建新环境。`reachai upgrade` 不会迁移已有库。

### 方式二：本机体验完整芋道 ERP 接入示例

以前运行过体验环境时，请先按[数据卷说明](deploy/quickstart/README.md#启动)保留原配置和数据，核对版本。

同时拉起 ReachAI 与已接入演示数据的开源芋道 ERP（打开 `http://localhost:48080` 与 `http://localhost:18080`，本地演示账号 `admin / admin123`）：

```bash
git clone --depth 1 https://github.com/w8123/EnterpriseAgentFramework.git
cd EnterpriseAgentFramework/deploy/quickstart
cp .env.example .env          # 可选：填 LLM_PROVIDER 和 LLM_API_KEY（Windows 用 Copy-Item）
docker compose up -d --build
```

> 首次从源码构建示例约需 15–30 分钟（建议 8 GB 可用内存）。只想先看效果可直接访问顶部**在线管理台**与**在线芋道 ERP**；详见 [本机体验指南](docs/start/try-in-10-minutes.md) 与 [芋道联测说明](deploy/quickstart/README.md)。

<details>
<summary><strong>方式三：开发者从源码启动（JDK 17 + Maven + Node.js 20+）</strong></summary>

```bash
./dev.sh up          # Windows PowerShell：.\dev.ps1 up
```

脚本默认启动 MySQL 8。首次在专用空库启动时，服务会初始化数据库并生成本机密钥。脚本会编译并启动后端服务与管理端（`http://localhost:5200`，本地账号 `admin / admin123`）。Milvus、Docling、MinIO / S3、Redis 均按需启用。详见 [构建与启动](docs/development.md#构建与启动)。

</details>

---

## 架构速览与文档导航

```mermaid
flowchart LR
    subgraph DEV[1. 开发者接入组件]
        SDK[6 语言 SDK & ReachAiClient<br/>Java / C# / Python / Node / Go / PHP]
        PAGE[前端 Embed Chat + Page Bridge<br/>页面感知 / 显式动作 / 文档工作台]
        LEGACY[存量系统零代码接入<br/>OpenAPI / Postman / HAR]
    end

    subgraph ENTRY[2. 统一使用入口]
        UI[原业务页面助手]
        TOOL[员工 Codex / Claude Code / 个人页]
        AUTO[业务代码 / 对外 API / Cron 自动化]
    end

    subgraph CORE[3. ReachAI 企业 AI 底座]
        CTRL[Control / Embed Gateway<br/>身份认证 · 权限 · 写审批 · 双 MCP / A2A]
        RUN[Runtime & Capability<br/>Agent 探新 · Workflow 固化 · 沙箱 · Skill]
        DATA[Model & Knowledge<br/>多模型网关 · RAG / 外部知识库 · 长期记忆]
        OPS[运营中心 & 监管治理<br/>按人按工具统计 · 费用 · Trace · 自动评测]

        UI & TOOL & AUTO --> CTRL --> RUN
        RUN --> DATA
        RUN -- 透传员工身份 / 签名回调 --> SDK & LEGACY
        RUN -. 显式动作契约 .-> PAGE
        RUN -. 运行轨迹与使用洞察 .-> OPS
    end
```

<details>
<summary><strong>查看服务模块清单与核心技术栈</strong></summary>

| 服务模块 | 默认端口 | 职责定位 |
| --- | ---: | --- |
| `reachai-control-service` | 18603 | Control / Embed Gateway：认证与员工身份令牌、页面接入、双 MCP / A2A、Skill 与审批治理 |
| `reachai-runtime-service` | 18604 | Runtime Host：AgentScope Supervisor、GraphSpec v2 工作流内核、沙箱、Trace、评测与自动化 |
| `reachai-capability-service` | 18605 | Capability Catalog：SDK 注册心跳、业务方法与 HTTP API 契约快照、Diff 评审与 API 市场 |
| `reachai-knowledge-service` | 18602 | Knowledge / Retrieval：本地 Milvus + Docling 知识库、外部库对接、业务索引与记忆检索（`/ai`） |
| `reachai-model-service` | 18601 | Model Gateway：模型目录、提供商账号、Chat / Vision / Embedding / Rerank / OCR / 语音（`/model`） |
| `reachai-document-service` | 18609 | Document Workspace：在线文档协作与版本管理（按需部署） |

- **技术栈**：Java 17（核心 SDK、Boot 2 Starter 支持 Java 8，Workflow JVM 需要 Java 17）、Spring Boot 3.5、Spring Cloud、AgentScope、LangGraph4j、Vue 3 + TypeScript + Element Plus；数据库支持 MySQL 8 与达梦 DM8（单库严格按[表所有权](docs/contracts/tables.md)隔离，详见[数据库安装与版本检查](sql/README.md)）。

</details>

| 角色 / 主题 | 推荐文档 |
| --- | --- |
| **新手入门** | [ReachAI 是什么](docs/start/what-is-reachai.md) · [一句话怎么变成一次 ERP 操作](docs/start/how-it-works.md) · [本机体验](docs/start/try-in-10-minutes.md) |
| **开发者接入** | [从业务目标选路径](docs/developer/overview.md) · [让 AI 协助接入](docs/developer/ai-tool-handoff.md) · [Java Starter](docs/developer/java-starter.md) · [代码定义 Agent/Workflow](docs/developer/java-definitions.md) · [嵌入页面助手](docs/developer/embed-chat.md) · [六语言 SDK](sdks/README.md) · [芋道实战](docs/developer/yudao-example.md) |
| **业务与管理** | [在原系统用助手](docs/business/use-assistant.md) · [连接个人 AI 工具](docs/business/own-ai-tool.md) · [管理人员工作台](docs/manager/workspace.md) · [流程改进](docs/manager/evolution.md) · [调用权限](docs/manager/permissions.md) · [审批操作](docs/manager/approvals.md) · [使用情况](docs/manager/usage.md) |
| **部署与架构** | [安装部署](docs/admin/install.md) · [日常运维](docs/admin/operations.md) · [源码验签](docs/release-source.md) · [产品概念](docs/product.md) · [服务架构](docs/architecture.md) · [身份与安全](docs/security.md) · [当前边界](docs/status.md) |

> **交流与贡献**：欢迎扫码加入顶部学习交流群，或在 [Issues](https://github.com/w8123/EnterpriseAgentFramework/issues) 分享你的业务系统接入场景；参与开发请看 [CONTRIBUTING.md](CONTRIBUTING.md) 与 [AGENTS.md](AGENTS.md)，安全问题请走 [SECURITY.md](SECURITY.md)。

---

## License

- **平台服务端与管理工作台**：基于 [ReachAI Open Source License（Apache 2.0 含商业附加条款）](LICENSE) 开放源码，**支持组织内部免费自主部署、源码审计与二次扩展**；向第三方提供托管云服务、商业项目交付或移除品牌标识（白标 OEM）需另行获取商业授权。
- **业务系统接入 SDK 与页面桥接组件**：六语言后端接入 SDK（Java / C# / Python / Node.js / Go / PHP）、前端嵌入与页面桥接 SDK 及示例独立采用宽松的 **MIT License**（详见 [LICENSE](LICENSE)），对接入方自有业务系统代码零传染、零附加限制。
