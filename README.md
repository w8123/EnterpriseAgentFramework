<p align="center">
  <img src="ai-admin-front/public/reachai-logo-horizontal.svg" alt="ReachAI" width="320" />
</p>

<h1 align="center">快速、安全完成业务系统智能化改造：<br />让 AI 能查数据、填表单、办业务</h1>

<p align="center">
  <strong>适用于 OA、ERP、CRM、eHR、采购、工单、合同等已有业务系统。</strong>
</p>

<p align="center">
  <strong>ReachAI · 面向企业业务系统的智能体开发与运行底座</strong>
</p>

<p align="center">
  <a href="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/ci.yml"><img src="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/ci.yml/badge.svg" alt="CI" /></a>
  <a href="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/codeql.yml"><img src="https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/codeql.yml/badge.svg" alt="CodeQL" /></a>
  <a href="https://scorecard.dev/viewer/?uri=github.com/w8123/EnterpriseAgentFramework"><img src="https://api.scorecard.dev/projects/github.com/w8123/EnterpriseAgentFramework/badge" alt="OpenSSF Scorecard" /></a>
  <a href="https://www.bestpractices.dev/projects/17501"><img src="https://www.bestpractices.dev/projects/17501/badge" alt="OpenSSF Best Practices" /></a>
  <a href="SECURITY.md"><img src="https://img.shields.io/badge/Security-Policy-blue" alt="Security Policy" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/w8123/EnterpriseAgentFramework" alt="MIT License" /></a>
</p>

<p align="center">
  <strong>ReachAI 学习交流群</strong><br />
  扫码加入，交流接入、使用与实践经验<br />
  <a href="docs/images/readme-v2/ReachAI学习交流群.png">
    <img src="docs/images/readme-v2/ReachAI学习交流群.png" alt="ReachAI 学习交流群二维码" width="240" />
  </a>
</p>

## 官网与在线体验

<table>
  <tr>
    <td width="50%" align="center">
      <h3>了解 ReachAI</h3>
      <p>了解产品功能、应用场景和接入方式。</p>
      <p><a href="https://reachai.w8123.com:9443/" target="_blank" rel="noopener noreferrer"><strong>访问 ReachAI 官网 →</strong></a></p>
    </td>
    <td width="50%" align="center">
      <h3>体验 ReachAI 工作台</h3>
      <p>进入工作台，探索平台功能。</p>
      <p><a href="https://reachaiconsole.w8123.com:9443/" target="_blank" rel="noopener noreferrer"><strong>打开在线体验工作台 →</strong></a></p>
    </td>
  </tr>
</table>

## 改造完成后，业务系统能做什么

ReachAI 将 AI 助手嵌入 OA、eHR、采购、CRM 等现有业务页面。员工无需切换系统，即可通过自然语言查询数据、填写表单、办理业务：

| 业务系统 | AI 可执行的业务任务 |
| --- | --- |
| OA | “汇总我今天的待办，并打开最紧急的一项。” |
| eHR | “查询本月异常考勤，筛出还没有处理的记录。” |
| 采购 | “帮我创建办公用品采购申请，提交前给我确认。” |
| CRM | “根据本周客户动态生成跟进计划。” |

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/26-erp-embedded-chat.png"><img src="docs/images/readme-v2/26-erp-embedded-chat.png" alt="芋道 ERP 产品页面中的 ReachAI 助手查询示例" width="100%" /></a><br />
      <strong>ERP · 产品信息查询</strong>
    </td>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/32-oa-embedded-chat.png"><img src="docs/images/readme-v2/32-oa-embedded-chat.png" alt="OA 待办页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>OA · 今日待办汇总</strong>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/33-ehr-embedded-chat.png"><img src="docs/images/readme-v2/33-ehr-embedded-chat.png" alt="eHR 异常考勤页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>eHR · 异常考勤查询</strong>
    </td>
    <td width="50%" align="center">
      <a href="docs/images/readme-v2/34-crm-embedded-chat.png"><img src="docs/images/readme-v2/34-crm-embedded-chat.png" alt="CRM 客户跟进页面中的 ReachAI 助手" width="100%" /></a><br />
      <strong>CRM · 客户跟进总结</strong>
    </td>
  </tr>
</table>

ReachAI 会结合当前登录身份、页面状态与业务上下文理解需求，仅调用已授予当前用户的业务能力。页面筛选、跳转与表单操作由已注册的页面动作执行；真实数据查询与写入仍由后端 Capability 或业务 API 完成。涉及写入、提交和审批等关键操作时，必须经用户确认后执行。

### 从一个界面掌握智能体运营状态

智能体运营中心按项目汇总 Agent、运行样本、可识别用户、Token、技术完成率、风险待办和业务系统贡献，让管理者先看到真实使用效果，再进入具体项目、版本或运行记录排查。

<p align="center">
  <a href="./docs/images/readme-v2/01-operations-dashboard.png">
    <img src="./docs/images/readme-v2/01-operations-dashboard.png" alt="ReachAI 智能体运营中心" width="1200" />
  </a>
</p>

## 从现有系统到上线使用

<p align="center">
  <strong>连接业务系统并接入智能运行底座 → 扫描页面、接口和能力 → 推荐改造项 → AI Coding 实施 → 发布与验收 → 原系统使用 AI</strong>
</p>

ReachAI 覆盖业务系统接入、系统盘点、改造实施、能力发布、业务验收和上线运行：

| AI主动完成          | ReachAI 做什么 | 交付结果 |
|-----------------| --- | --- |
| 1. 添加AI运行底座     | 识别项目技术栈，生成标准接入任务，由 AI Coding 集成后端连接、网关通信、页面助手、身份传递和安全校验组件 | 业务系统与 ReachAI 建立受控连接，获得能力注册、智能调度、页面交互与运行治理的统一支撑 |
| 2. 扫描业务系统       | 主动识别页面、路由、组件、接口和已有业务能力 | 形成系统能力地图，明确业务资源的位置、实现方式和调用关系 |
| 3. 推荐改造项        | 对选定页面进行只读分析，区分已确认事实、技术推断和待确认问题 | 自动推荐最多 3 个候选改造项，并提供代码证据、实现参考和验收标准 |
| 4. AI Coding 实施 | 将业务目标、代码上下文、技术约束和验收条件组织为标准化工程任务 | AI Coding 在真实代码仓库中完成接入、修改和测试，并回传实施证据 |
| 5. 组装并发布智能能力    | 同步 Capability，编排并发布 Workflow，挂载 Agent 和页面助手 | 形成可版本化、可授权、可复用、可追踪的企业智能能力 |
| 6. 真实业务验收       | 核验代码、服务、SDK 回调、浏览器会话、运行轨迹和业务结果 | 验收通过后，业务人员可在原业务系统中使用 AI |

业务系统继续沿用原有页面、身份、权限、接口和业务规则；ReachAI 在平台侧统一提供智能体调度、工作流执行、模型接入、操作确认和运行追踪。完成基础接入后，后续新增 AI 场景可以持续复用同一套智能运行底座。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/02-project-management.png"><img src="./docs/images/readme-v2/02-project-management.png" alt="ReachAI 项目管理" width="100%" /></a><br />
      <strong>项目管理</strong><br /><sub>统一查看 SDK、API 和扫描接入状态</sub>
    </td>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/03-project-overview.png"><img src="./docs/images/readme-v2/03-project-overview.png" alt="ReachAI 项目详情" width="100%" /></a><br />
      <strong>项目详情</strong><br /><sub>从接入上报到 Agent、Workflow 编排与发布</sub>
    </td>
  </tr>
</table>

### 三类角色，形成持续改造闭环

> AI 主动扫描与推荐 → 开发者确认并实施 → 用户在原系统使用 → 系统识别新的改造机会 → 管理者制定计划 → 进入下一轮改造

| 角色 | 在持续改造闭环中的作用 |
| --- | --- |
| 开发者 | AI 主动扫描系统的页面、接口和业务能力并推荐改造项；开发者确认后，平台生成标准工程任务，协同 AI Coding 完成接入、改造和测试 |
| 用户 | 无需改变原有使用习惯，在原业务系统中即可通过 AI 查询数据、填写表单和办理业务 |
| 管理者 | 系统持续分析真实使用中的高频问题、耗时环节和异常记录，主动推荐高价值改造点，为制定下一步改造计划提供依据 |

## ReachAI 与 Dify、OpenClaw 有什么不同

| 平台类型 | 主要解决什么 | ReachAI 的不同 |
| --- | --- | --- |
| Dify 等 AI 应用编排平台 | 创建和发布 AI 应用、Agent 与 Workflow | ReachAI 面向已有业务系统，覆盖系统扫描、改造推荐、AI Coding 实施、能力接入、真实业务验收和上线治理 |
| OpenClaw 等个人智能体 | 从聊天入口连接工具和服务，帮助个人跨应用完成任务 | ReachAI 面向企业多用户、多系统和生产业务，让 AI 在原业务系统中受控调用已授权能力，关键操作需确认，全程可追踪 |

**一句话：Dify 侧重创建 AI 应用，OpenClaw 侧重个人智能体的跨应用执行，ReachAI 侧重已有业务系统的快速、安全智能化改造与生产级治理。**

## 技术优势：ReachAI 解决的七个关键问题

### 1. 对存量系统做有证据的智能化盘点

许多存量企业系统缺少完整接口文档，页面、路由、组件、后端接口和权限逻辑分散在代码中。ReachAI 将系统资产识别与改造分析拆分为两个可验证阶段：

- 页面地图首先识别页面、路由、组件和 API 依赖，扫描阶段不依据名称推断业务价值。
- 开发者选定页面后再进行只读分析，推荐最有价值的改造候选项。
- 每个候选项分别记录 `confirmedFact`、`technicalInference`、`openQuestion`、`codeReferences`、`implementationReference` 和 `acceptanceCriteria`。

最终输出可由开发者复核并直接进入实施的改造清单，而不是缺少代码依据的概念性建议。


### 2. 将改造需求转化为可验收的 AI Coding 工程任务

ReachAI 将任务范围、仓库上下文、修改约束、结构化输出和验收条件封装为标准化工程任务，交付给 Codex、Trae、Cursor 或 Claude Code 执行。AI Coding 工具持续回传进度、问题和交付证据；只有代码、服务与真实业务验收全部通过，任务才会闭环。

平台持续核验：

- 客户端是否连接、任务处于什么状态；
- 代码是否接入、服务是否运行、SDK 回调是否闭环；
- Embed 对话、页面动作和真实业务结果是否通过验收；
- 本次验收对应的会话、Trace、Workflow 与发布版本是否一致。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/04-page-access-center.png"><img src="./docs/images/readme-v2/04-page-access-center.png" alt="ReachAI 页面接入中心" width="100%" /></a><br />
      <strong>页面接入中心</strong><br /><sub>按真实状态推进页面扫描、实施与验收</sub>
    </td>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/06-ai-coding-acceptance.png"><img src="./docs/images/readme-v2/06-ai-coding-acceptance.png" alt="ReachAI AI Coding 实施与验收" width="100%" /></a><br />
      <strong>AI Coding 实施与验收</strong><br /><sub>保留任务进度、交付材料和人工验收结论</sub>
    </td>
  </tr>
</table>

### 3. 将业务接口和方法沉淀为可治理的 Capability

对于可修改的业务系统，Java SDK / Spring Boot 2 Starter、C# ASP.NET Core SDK、Python FastAPI SDK、Node.js Express SDK、Go SDK 与 PHP SDK（原生 / Laravel / ThinkPHP）可以主动注册项目、实例和业务能力；对于暂不具备代码改造条件的历史系统，可上传 Swagger / OpenAPI 文档导入接口。平台不读取服务器上的源码目录。

```java
import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel;

import java.util.List;

@ReachCapability(
    name = "purchase.createApplication",
    title = "创建采购申请",
    description = "创建采购申请草稿，提交前需要用户确认",
    domain = "purchase",
    module = "application",
    sideEffect = ReachSideEffectLevel.WRITE,
    requiredRoles = {"PURCHASE_APPLICANT"}
)
public PurchaseApplication create(
        @ReachParam(name = "reason", description = "采购事由", required = true)
        String reason,
        @ReachParam(name = "items", description = "采购明细", required = true)
        List<PurchaseItem> items) {
    // 继续复用原业务系统的领域服务、权限和事务
}
```

Starter 自动扫描 `@ReachCapability` 业务方法和 Spring MVC 接口，完成实例心跳与签名上报。平台保存能力快照，计算字段级 diff，再由开发者执行 apply / ignore，最终沉淀为 Capability Catalog。


### 4. 智能体应对新需求，Workflow 稳定执行成熟业务

固定 Workflow 稳定，却难以覆盖不断出现的新需求；全部依赖 AI 动态规划虽然灵活，但成本、速度和结果一致性难以控制。

**ReachAI 让智能体负责理解需求、规划任务和选择路径，让 Workflow 按已验证、已授权的步骤稳定执行。**

- **未知需求灵活处理**：智能体理解意图，并选择合适的执行路径。
- **已有业务稳定复用**：高频任务直接运行已发布 Workflow，执行更快、结果更稳定、全程可追溯。
- **成功经验持续沉淀**：新路径留下 Trace；高频稳定模式可生成 Workflow 草稿，经人工审核后发布。

<details>
<summary><strong>查看运行机制与代码依据</strong></summary>

```text
Agent → 已发布配置版本 → AgentScope Supervisor
      → 选择 0 / 1 / 多个已授权 Workflow-as-Tool
      → Runtime 执行版本固定的 GraphSpec
      → 汇总结果并记录 Trace
```

- AgentScope Supervisor 负责意图理解、任务规划、Workflow 选择和有限重规划。
- Workflow 的 `GraphSpec` 保存可执行语义；`canvas_json` 只保存画布布局。
- Workflow Studio、AI 编排与发布校验共用 Runtime 节点能力注册表，并在发布前检查执行器支持，避免“画布能画、运行时不能跑”。
- Agent 只能选择白名单中的 Workflow-as-Tool，Runtime 始终执行对应的已发布版本。

</details>


<table>
  <tr>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/07-agent-overview.png"><img src="./docs/images/readme-v2/07-agent-overview.png" alt="ReachAI Agent 配置概览" width="100%" /></a><br />
      <strong>Agent 配置</strong><br /><sub>查看模型、使用范围与 Workflow 配置；截图中尚未配置模型与 Workflow</sub>
    </td>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/08-workflow-studio.png"><img src="./docs/images/readme-v2/08-workflow-studio.png" alt="ReachAI Workflow Studio 与 GraphSpec 编排" width="100%" /></a><br />
      <strong>Workflow Studio</strong><br /><sub>AI 辅助编排、校验、调试和发布 GraphSpec</sub>
    </td>
  </tr>
</table>

### 5. 通过显式协议接入业务页面，不依赖截图识别和鼠标模拟

ReachAI Embed 将对话入口嵌入原业务系统，Page Bridge 则将当前页面允许执行的筛选、跳转、读取和表单操作显式注册为 AI 可用动作。跨页面操作采用可观测的导航与目标页面就绪协议；修改真实业务数据时，仍调用后端 Capability 或业务 API。

因此，页面自动化依赖已登记的动作契约、页面上下文和后端能力，而非通过 Computer Use 推断坐标并模拟鼠标键盘。

代码与说明：[eafPageBridge.ts](ai-admin-front/src/sdk/eafPageBridge.ts) · [嵌入式对话与页面动作](docs/integration.md#嵌入业务页面)

<p align="center">
  <a href="./docs/images/readme-v2/05-page-actions.png">
    <img src="./docs/images/readme-v2/05-page-actions.png" alt="ReachAI 页面可调用操作与真实页面调试" width="1100" />
  </a><br />
  <strong>页面可调用操作</strong> · 显式登记读取、筛选与写入动作，并在真实页面中调试
</p>

### 6. 在调用真实业务能力前后建立治理证据链

**让 AI 以当前业务用户的身份工作。** 业务后端为当前登录用户签发短期 Token，前端不保存 App Secret。ReachAI 将用户、Agent、项目和页面绑定到同一会话，调用真实业务能力时携带业务身份，并由原系统完成最终鉴权。

ReachAI 在模型与企业系统之间执行明确的运行策略：

- 继承企业用户、租户、项目、角色和权限上下文；
- 先按 Capability 白名单、Tool ACL、风险级别和页面意图过滤可用工具；
- `READ` 可自动执行，`PAGE_ACTION` 需要明确页面意图，`WRITE` 需要一次确认，`IRREVERSIBLE` 默认拒绝；
- 后端业务系统保留最终鉴权与业务校验；
- 理解、规划、Workflow、节点、工具调用、Guard 决策、耗时和异常进入 Trace / RunOps，可回放并关联发布版本。

### 7. 让上线后的智能体持续运行、测评和改进

ReachAI 不把“发布成功”当作结束。运营概览负责汇总价值和风险，自动化中心负责按时间运行指定 Agent 或 Workflow，EvalOps 使用版本化数据集、目标快照和评测器比较发布候选，RunOps 则保留每次理解、规划、调用、重规划和异常的完整证据。

- 自动化任务固定执行目标、发布版本、身份和输入快照，并关联运行记录；执行引擎可按环境显式启用。
- EvalOps 支持数据集版本、基线与候选实验、逐项评分、发布门禁和 Trace 回查。
- RunOps 聚合失败类型、发布版本表现、耗时、Token 与治理决策，支持从统计下钻到单次运行。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/14-automation-center.png"><img src="./docs/images/readme-v2/14-automation-center.png" alt="ReachAI 自动化中心" width="100%" /></a><br />
      <strong>自动化中心</strong><br /><sub>按计划运行 Agent 或 Workflow；截图环境的执行引擎尚未启用</sub>
    </td>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/15-runops-center.png"><img src="./docs/images/readme-v2/15-runops-center.png" alt="ReachAI RunOps 运行中心" width="100%" /></a><br />
      <strong>RunOps 运行中心</strong><br /><sub>查看失败聚类、版本表现与根运行记录</sub>
    </td>
  </tr>
</table>

## ReachAI 平台能力全景

| 能力域 | 作用 |
| --- | --- |
| 项目与页面工程 | 注册业务系统，扫描页面和接口，管理改造清单、AI Coding 任务和真实验收 |
| Capability Catalog | 管理 SDK 注册、历史扫描、能力快照、diff、评审、授权和语义文档 |
| Workflow Studio | AI 生成或可视化编排 GraphSpec，完成校验、调试、版本发布和回放 |
| Agent Runtime | 管理 Agent 身份与配置版本，由 Supervisor 调度白名单中的 Workflow-as-Tool |
| Agent Skill | 管理标准 Skill 包、版本、评审、发布、撤销和 Agent 绑定，不与 Capability 业务资产混用 |
| Page Embed / Bridge | 在原业务页面建立对话、页面上下文和显式动作通道 |
| Automation / EvalOps | 调度 Agent 或 Workflow，并通过版本化数据集、对比实验、发布门禁和 Trace 形成质量闭环 |
| RunOps / Governance | 汇总运行、失败、版本表现与治理决策，提供身份、ACL、Guard、审计、回放和诊断 |
| Integration / Open | 通过 API 市场、MCP Hub 和 A2A 互联中心发现、发布并治理外部能力与远程 Agent |
| Model / Knowledge | 统一管理 Chat、Embedding、Rerank、模型目录、知识库、文件、RAG 和业务索引 |

**开放协议连接外部工具与智能体。** ReachAI 通过 Gateway、MCP 和 A2A，将经过登记和授权的 Tool、Capability 与 Agent 提供给 IDE、自动化工具、其他业务系统和远程智能体调用。外部调用仍遵守能力可见范围、客户端白名单、身份权限和审计规则，不会绕开平台治理。

因此，ReachAI 不只是 Workflow 编辑器，更是企业 AI 能力的开放控制面与运行治理层。

三个核心对象具有明确边界：**Capability 是企业业务资产，Tool 是模型调用协议，Workflow 是 GraphSpec 编排。** ReachAI 对三者进行独立建模与治理，不将其合并为单一“插件”抽象。

### AI 资产与开放生态

<table>
  <tr>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/09-skill-management.png"><img src="./docs/images/readme-v2/09-skill-management.png" alt="ReachAI Skill 管理" width="100%" /></a><br />
      <strong>Skill 管理</strong><br /><sub>标准包、版本、评审与治理状态</sub>
    </td>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/10-api-market.png"><img src="./docs/images/readme-v2/10-api-market.png" alt="ReachAI API 市场" width="100%" /></a><br />
      <strong>API 市场</strong><br /><sub>发现、评估、验证并接入公开 API</sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/11-mcp-hub.png"><img src="./docs/images/readme-v2/11-mcp-hub.png" alt="ReachAI MCP 开放服务列表" width="100%" /></a><br />
      <strong>MCP Hub</strong><br /><sub>将 Capability 或已发布 Workflow 安全发布为 MCP Tool</sub>
    </td>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/12-a2a-hub.png"><img src="./docs/images/readme-v2/12-a2a-hub.png" alt="ReachAI A2A 互联中心" width="100%" /></a><br />
      <strong>A2A 互联中心</strong><br /><sub>统一管理本地发布、远程 Agent、任务、信任和诊断</sub>
    </td>
  </tr>
</table>

### 知识与模型资源

<table>
  <tr>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/13-knowledge-base.png"><img src="./docs/images/readme-v2/13-knowledge-base.png" alt="ReachAI 知识库文件与入库状态" width="100%" /></a><br />
      <strong>知识库</strong><br /><sub>统一管理知识源、文件、向量模型和检索状态</sub>
    </td>
    <td width="50%" align="center">
      <a href="./docs/images/readme-v2/16-model-center.png"><img src="./docs/images/readme-v2/16-model-center.png" alt="ReachAI 模型中心" width="100%" /></a><br />
      <strong>模型中心</strong><br /><sub>管理大语言模型、向量模型、测试状态与目录同步</sub>
    </td>
  </tr>
</table>

## 技术架构

```mermaid
flowchart LR
    subgraph BUILD[智能化建设阶段]
        SYS[现有 Java 业务系统]
        MAP[项目与页面工作台<br/>页面 / 路由 / 接口 / 能力地图]
        TASK[AI Coding Task Protocol<br/>范围 / 上下文 / 约束 / 验收]
        CODER[Codex / Trae / Cursor<br/>Claude Code]
        CATALOG[Capability Catalog<br/>快照 / Diff / 评审]
        STUDIO[Workflow Studio<br/>GraphSpec / 发布版本]

        SYS --> MAP --> TASK --> CODER --> SYS
        SYS -- SDK 注册与心跳 --> CATALOG --> STUDIO
    end

    subgraph RUN[上线运行阶段]
        PAGE[原业务页面<br/>ReachAI Embed + Page Bridge]
        CONTROL[Control / Embed Gateway<br/>身份与公共入口]
        SUPERVISOR[AgentScope Supervisor<br/>理解 / 规划 / 选择]
        WORKFLOW[版本固定的 Workflow<br/>GraphSpec Executor]
        POLICY[Tool ACL / Guard<br/>确认与风险策略]
        BIZ[真实业务 Capability / API]
        MODEL[Model Gateway]
        KNOWLEDGE[Knowledge / Retrieval]
        OPS[Trace / RunOps / Replay]

        PAGE --> CONTROL --> SUPERVISOR --> WORKFLOW --> POLICY --> BIZ
        SUPERVISOR --> MODEL
        WORKFLOW --> KNOWLEDGE
        SUPERVISOR -. 运行证据 .-> OPS
        WORKFLOW -. 节点轨迹 .-> OPS
        POLICY -. 调用与决策 .-> OPS
    end

    STUDIO -. 发布 .-> WORKFLOW
    CATALOG -. 授权能力 .-> POLICY
```

### 当前五服务拓扑

| 服务 | 默认端口 | 当前职责 |
| --- | ---: | --- |
| `reachai-model-service` | 18601 | Model Gateway：Chat、Embedding、Rerank 和模型实例管理 |
| `reachai-knowledge-service` | 18602 | Knowledge / Retrieval：知识库、文件、Chunk、RAG、向量检索和业务索引；context path 为 `/ai` |
| `reachai-control-service` | 18603 | Public API / BFF：项目与页面工程、身份、公共 `/api/**`、`/embed/**` 和 SDK 兼容入口 |
| `reachai-runtime-service` | 18604 | Runtime Host：Agent、Workflow、GraphSpec 执行、Trace、RunOps 和调试 |
| `reachai-capability-service` | 18605 | Capability Catalog：SDK 注册、快照、diff、评审、扫描目录和能力资产 |

第一阶段五个服务共用一个 MySQL 实例，但每张表有唯一 owning service；跨服务协作通过 internal API 或显式 client 完成。边界以 [服务表所有权](docs/contracts/tables.md) 为准。

### 主要技术栈

| 层次 | 技术 |
| --- | --- |
| 平台后端 | Java 17、Spring Boot 3.4.5、Spring AI 1.0.0、Spring AI Alibaba 1.0.0.2 |
| 智能体与工作流 | AgentScope 2.0.0、LangGraph4j 1.8.16、GraphSpec |
| 业务系统接入 | Java Capability SDK / Spring Boot 2 Starter、C# ASP.NET Core SDK、Python FastAPI SDK、Node.js Express SDK、Go SDK、PHP SDK、Embed Chat SDK、Page Bridge |
| 管理端 | Vue 3.5、TypeScript、Element Plus、Pinia、Vue Flow、Vite 6 |
| 基础设施 | MySQL 8；Milvus 2.4（知识库向量检索）、Docling（文档解析）、Redis（Runtime 生产多实例）按需 |

<details>
<summary><strong>当前实现边界</strong></summary>

- 项目处于快速迭代阶段；README 描述的是当前主路径，不代表所有能力都已经达到生产完备状态。
- 可修改的 Java、ASP.NET Core、FastAPI、Express、Go 和 PHP 系统可使用对应 SDK 主动注册；改不了代码的系统上传 OpenAPI 文档导入接口。
- Workflow 节点按 Runtime 能力注册表分级开放，部分节点仍处于 BETA；发布校验结果优先于画布显示。
- Tool ACL、Guard、人工确认、开放协议和治理面仍在持续产品化；真实业务系统保留最终鉴权与事务边界。
- 当前五服务共用一个 MySQL 库，但代码、表所有权和 internal API 必须遵守服务边界。

最新事实请以 [项目文档入口](docs/README.md)、当前代码和 [SQL 基线](sql/initV2.sql) 为准。

</details>

## 快速开始

### 一条命令安装（给自己或团队用）

不用编译源码，下载预构建镜像，装好后打印访问地址和随机生成的管理员密码：

```bash
# Linux 服务器（给团队用）
curl -fsSL https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.sh | sudo bash -s -- --server
# 自己电脑试用（Linux / macOS）
curl -fsSL https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.sh | bash
```

```powershell
# Windows（先装好 Docker Desktop）
irm https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.ps1 | iex
```

装好后用 `reachai status / doctor / logs / backup / upgrade` 管理。配置域名和 HTTPS 见 [安装 ReachAI](docs/admin/install.md)，备份恢复和升级见 [日常运维](docs/admin/operations.md)，常见问题见 [平台常见问题和排查](docs/admin/troubleshooting.md)。

### 10 分钟一键体验（Docker）

只想先看看效果：一条命令拉起 ReachAI 和一个已经接入的开源 ERP（芋道，带演示数据），在 ERP 页面里直接问 AI，或者让自己的 Claude Code / Codex 以员工身份查库存、建客户。

```bash
cd deploy/quickstart
cp .env.example .env          # 可选：填大模型 API Key
docker compose up -d --build
```

打开 http://localhost:48080（芋道）和 http://localhost:18080（ReachAI 管理台），账号都是 `admin / admin123`。详见 [一键体验说明](deploy/quickstart/README.md)。

下面是开发者从源码启动的方式。

### 环境要求

- JDK 17 和 Maven
- Node.js 20+ 和 npm
- Docker（只用来跑 MySQL；已有 MySQL 可以不装）

### 一条命令启动

```bash
./dev.sh up          # Windows PowerShell：.\dev.ps1 up
```

脚本会依次：生成配置文件 `reachai.env`（并随机生成本机数据库密码）→ 用 Docker 启动 MySQL → 第一次运行时编译后端 → 启动五个服务 → 启动管理端。打开 http://localhost:5200 ，账号 `admin / admin123`。登录后左侧的「开始使用」会带你连模型、接系统、开放能力、让员工连上自己的 AI 工具，旁边的「系统体检」列出服务、安全设置和可选组件的状态以及修复方法。

- 空数据库不用手动执行 SQL：第一个启动的服务会按内置的 `sql/initV2.sql` 自动建表。
- 内部签名、模型凭据加密等密钥不用配置：首次启动自动生成到 `.reachai/secrets.properties`（直接运行 jar 时默认在 `~/.reachai`），之后一直复用，请和数据库一起备份。
- Milvus、Docling、Redis 都不是启动必需的：没有 Milvus 时知识库向量检索不可用，没有 Docling 时知识库只能导入 txt / md / csv。

其他命令：`./dev.sh status` 查看状态，`./dev.sh logs control` 看日志，`./dev.sh down` 停止（`--all` 连 MySQL 一起停），代码改了用 `./dev.sh up --build` 重新编译。

### 用自己的 MySQL 或 IDE 启动

把 `reachai.env.example` 复制成 `reachai.env`，只需填写 `AI_MYSQL_*` 几项（数据库要事先建好、可以是空库）。五个服务启动时会自动读取当前目录或上一级目录的 `reachai.env`，所以在 IntelliJ IDEA 里用 `.run/00-reachai-five-services.run.xml` 一键启动、或分别执行 `mvn spring-boot:run` 都不需要再配环境变量。启动顺序与端口：

```text
reachai-model-service      18601
reachai-knowledge-service  18602  /ai
reachai-capability-service 18605
reachai-runtime-service    18604
reachai-control-service    18603
```

管理端单独启动：`cd ai-admin-front && npm ci && npm run dev`。

`admin / admin123` 只用于本地体验；对外部署前请修改 `REACHAI_BOOTSTRAP_ADMIN_PASSWORD`，正式环境设置 `REACHAI_LOCAL_AUTH_ENABLED=false` 并接入正式身份体系。更完整的说明见 [开发与验证](docs/development.md#构建与启动) 和 [运维](docs/operations.md)。

## 给 AI 编程工具的入口

Codex、Trae、Cursor、Claude Code 等工具进入仓库后，请按以下顺序读取事实源：

帮用户部署或排障时，只按 [安装 ReachAI](docs/admin/install.md#让-ai-编程工具帮你部署) 的命令操作（`deploy/install.sh`、`reachai doctor` 等），不自己改编排文件。开发时：

1. [AGENTS.md](AGENTS.md)：项目规则、模块边界、SQL 和验证要求。
2. [docs/README.md](docs/README.md)：当前五服务拓扑与权威文档导航。
3. [产品](docs/product.md)与[架构](docs/architecture.md)：产品定位、模块地图与当前事实。
4. [开发与验证](docs/development.md)：开发、SQL、验证和协作规则。
5. 与任务直接相关的真实代码、接口、SQL 和测试。

接入业务系统时，从 [SDK 与 Embed Chat 快速参考](docs/integration.md) 开始；开发 Workflow 时，从 [Workflow AI Coding](docs/ai-coding.md#workflow-api) 开始。不要根据旧截图、旧服务名或历史文档猜测当前实现。

## 安全与开源治理

ReachAI 同时关注**运行时业务安全**与**开源软件供应链治理**：

- **运行时安全边界**：多凭证域严格隔离、平台登录限流与 CSRF 防护、RBAC 权限码与 ACL（DENY 优先）、业务写操作人工确认/审批、已发布 Workflow 风险下限固定、内部服务请求体 HMAC + 持久化 nonce 防重放与出站 SSRF 校验。详见 [身份与安全](docs/security.md) 与 [当前实现边界](docs/status.md)。
- **供应链与工程治理**：开源仓库配置自动化 CI（含后端、管理端、多语言 SDK 与架构/SQL/文档检查）、CodeQL 静态安全分析、Dependabot 依赖更新、OpenSSF Scorecard 持续评估、容器镜像构建来源证明（Build Provenance Attestation）与最小权限工作流。
- **负责任漏洞披露**：发现安全漏洞请勿提交公开 Issue，请按 [安全政策（SECURITY.md）](SECURITY.md) 通过 GitHub Private Vulnerability Reporting 或安全联系邮箱上报。

## 继续阅读

| 文档 | 说明 |
| --- | --- |
| [平台定位与架构总览](docs/product.md) | 产品定位、核心主线和平台页面 |
| [项目注册与能力资产](docs/integration.md) | SDK、扫描、Capability 快照、diff 与评审 |
| [Workflow Studio 与 Runtime](docs/workflow.md) | Agent、Supervisor、GraphSpec、Page Bridge 和发布运行 |
| [运行治理与开放协议](docs/protocols.md) | Trace、RunOps、ACL、Guard、MCP、A2A 与 Gateway |
| [知识、模型与企业资产](docs/data.md) | Model Gateway、Knowledge / Retrieval 和企业资产 |
| [身份与安全](docs/security.md) | 凭证域、权限模型、执行保护与托管执行隔离 |
| [当前实现边界](docs/status.md) | 各模块当前可用范围、限制与目标环境验收要求 |
| [安全政策](SECURITY.md) / [参与贡献](CONTRIBUTING.md) | 漏洞披露机制、响应周期与贡献规范 |

## License

[MIT License](LICENSE)
