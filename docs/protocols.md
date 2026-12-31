# 开放协议

## MCP 开放

MCP 开放将已接纳的业务方法、已接纳的 HTTP API 与已发布 Workflow 组成平台提供的 MCP 服务，供员工自己的 AI 工具或授权第三方客户端调用。“开放”不代表匿名公开；平台对入站 MCP 消费实施严格的版本快照、风险下限与身份校验（Workflow 出站调用外部受控 MCP 工具见 [Workflow `MCP_CALL` 节点](workflow.md#节点配置)）。

Publication 发布产生不可变修订。应用与员工连接列出业务工具时，先核对快照、风险与连接范围，再按业务角色和项目批量校验 Tool ACL。未明确允许的工具不返回名称、描述或参数。调用时重新检查权限，之前读到的清单不能作为调用凭证。

| 调用方 | 使用方式与约束 |
| --- | --- |
| 应用 / 第三方客户端 | 使用绑定单个服务的客户端凭证，受工具 scope、有效期和发布状态约束 |
| 企业员工 | 在业务系统 AI 面板或员工个人页选择系统、生成个人连接，将配置粘贴到自己的 Claude Code / Codex / WorkBuddy 等工具 |

公共协议采用 JSON-RPC 2.0 与 Streamable HTTP，实际版本协商、路径和开启状态以 [MCP 实现](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp)及[公共路由](contracts/public-routes.md)为准。业务方法与已接纳的 HTTP API 均直接从各自 owner 派生协议定义并固定契约摘要发布到 MCP（多步编排也可通过已发布 Workflow 暴露），不复制为第二套通用 Tool 资产；运行时按已配置的 HTTP 连接或已确认的 Starter MVC 在线实例受控路由与验签执行。

### 风险下限与类型化调用

新 MCP 修订按能力 owner 声明与固定 Workflow 版本计算风险下限：

- 代码节点与列表处理按只读计；知识写入按写操作计；子流程读取其固定的已发布版本并将风险向上合并（最多 3 层）。
- 旧修订若缺少可信风险契约则不列出、不执行，须重新校验来源并重新发布 MCP 服务；业务方法风险不明的旧 Workflow 也须先重新发布。
- 含原始 `HTTP_REQUEST`、外部 `MCP_CALL` 或页面动作节点的自由编排 Workflow 暂不开放到 MCP（已接纳 HTTP API 的固定单步流程除外）。

Java SDK 的类型化 Workflow 调用使用扩展方法 `reachai/workflows/call`。应用和员工入口在同一次请求内按当前授权与固定发布快照核验 `workflowCode`、`inputContract`、`outputContract`（对输入/输出 JSON Schema 递归按键排序后取 UTF-8 SHA-256 的无填充 Base64URL 指纹），再执行或提交写审批。请求可用 `projectCode` 与工具名 `name` 缩小范围，`arguments` 只含业务参数；多系统员工连接必须指定项目。普通 MCP 客户端继续使用标准 `tools/list` 与 `tools/call`，详见 [Java 定义与调用](developer/java-definitions.md)。

## 员工身份和写审批

员工连接绑定平台业务用户和允许访问的业务系统；每次调用重新核验用户状态、外部身份、创建连接时的来源账号有效性、业务角色与服务范围。配置中的显示名称不代表身份，个人连接默认不开放不可逆能力。

1. 管理人员在服务的「接入与使用 → 员工使用」中开通对应业务系统，并配置写操作审批开关。
2. 员工从业务系统 AI 面板或「我的个人页」（`/my/ai-tools`）生成连接；个人连接密钥仅在创建时明文展示一次，服务端只保存摘要。
3. 需要审批的非只读调用冻结员工、连接、工具、发布修订与参数，生成审批单（相同请求幂等复用，不重复建单）。
4. 审批人在「消息与待办」或「MCP 开放」通过后，服务端重新校验全部执行条件，再以该员工本人身份（及配置的员工业务令牌策略）单次派发；并发批准不会重复执行，契约漂移或权限失效记为失败。
5. 员工可在个人页查询进度。个人连接列出 `reachai_approval_status` 时也可用它查询。嵌入式助手只返回审批单号和状态，不提供此查询工具。断开连接、停用账号、凭据过期或权限收回立即阻止后续调用。
6. 员工个人连接默认提供网页协同内置工具：`reachai_my_systems` 列出该员工有权访问的业务系统、网址、已登记页面路由及 Page Bridge 动作契约；`reachai_page_action_dispatch` 仅向同一租户与员工账号当前打开的活动 Embed 页面会话下发受控动作，并按动作 `submit_policy`（`PAGE_CONFIRM` / `AUTO` / `DRAFT_APPROVAL`）执行确认或阻断；在未接入 Page Bridge 的遗留网页由浏览器插件直接点击完成提交后，客户端通过 `reachai_browser_action_report`（幂等去重并剥离 URL 敏感票据）将记录归入员工「任务记录」与管理端「AI 使用情况」。

调用记录与 Run/Trace 完整关联员工、工具、业务系统和执行结果。成功运行经验可按 [Agent Skill 流程](agent.md) 脱敏沉淀并审核发布，员工仅能下载当前系统允许的已发布 Skill 包，操作指南见 [在自己的 Codex / Claude Code 里办业务](business/own-ai-tool.md)。

### 员工连接的指标分析

员工通过自己的 AI 工具连接时，若当前授权里存在已绑定指标的只读能力，工具列表中会出现 `reachai_analyze_metrics`。指标路径随业务工具说明列出。同名发布工具优先。分析使用[相同的计算规则](agent.md#业务指标分析)，一次请求中的 `current` 和可选 `baseline` 均传 `tool`、`arguments`、`path`。例如 `{"operation":"TREND","current":{"tool":"monthlySales","arguments":{"year":2026},"path":"items[].amount"}}`。请使用当前连接列出的真实名称及字段。

每次分析按员工当前身份在同一业务系统中重新执行一至两组只读查询，完全相同的查询只取一组。工具不接受其他请求的结果引用、外部传入的观测值、未登记路径或写操作。条件来自外部客户端，属于明确传入的比较条件或假设，不代表已核实的企业规则。返回来源回执和分析结果，不回传整份业务记录。

分页查询应从第 1 页开始，按已发布输入契约提供整数页码和页大小。如 `arguments` 为 `{"body":{"region":"北区","pageNo":1,"pageSize":50}}`，工具只递增 `body.pageNo`，对每页重新检查员工调用权限。自动补查沿用[分页校验规则](agent.md#直接查询的条件分页和统计)，每组最多 8 页、每页最多 100 行、合计最多 800 行。多页来源的运行标识列在 `sourcePageRuns`。无法核实完整性时返回 `METRIC_INCOMPLETE_READ`，应核对分页参数或缩小范围。遇到撤权立即停止。

### 员工连接的记忆工具

员工个人连接初始化时不下发个人记忆正文。工具可用时按任务调用，范围受连接覆盖的系统和本人开关限制。以下工具只管理当前员工身份的记忆，平台管理连接使用独立的凭证和协议。

| 工具 | 调用与结果 |
| --- | --- |
| `reachai_memory_search` | 按 `query` 查询个人层，可用 `projectCode` 同时查询一个已接入的项目。保存返回的 `memoryId` 和 `revision` 供本次变更使用 |
| `reachai_memory_save` | 提交 `content`，可附 `title`、`kind` 和 `projectCode`。未指定项目时提议保存到个人层 |
| `reachai_memory_update`、`reachai_memory_forget` | 使用原记录的 `memoryId`，更新另传 `revision` 和 `content`。共享命中不能在此作为本人记录修改 |
| `reachai_memory_status` | 原连接用 `pendingId` 查询确认结果，不能代为确认 |

写操作返回 `PENDING` 时，请员工在[我的记忆](business/memory.md)核对并确认。确认前不会变更长期记忆。确认时复核账号、连接、项目、本人设置和目标记录。过期或状态不明时先回查原记录，避免重复提交。这一确认不代替业务写审批。

### 平台管理连接的个人记忆

平台管理连接通过 `reachai_my_memory_save`、`reachai_my_memory_update`、`reachai_my_memory_forget` 或 `reachai_my_memory_group_change` 提议变更。收到 `PENDING` 时，需由本人在管理台「我的记忆」查看原值、目标范围和变更，再确认或拒绝。连接没有自行确认的接口。读取、导出和变更受本人开关及原连接授权约束。

## 平台 AI 连接

平台用户可在管理端「平台 AI 接入」（`/me/ai-connections`）创建和断开自己的平台 AI 连接，供 Codex、Claude Code 等编码智能体通过 `/mcp/platform` 协助管理其获授权的平台资源。该连接属于真实平台账号，不与员工业务连接、项目 AI Coding Key 或浏览器登录 Cookie 互换。

### 统一安全与执行协议

`/mcp/platform` 默认提供下表中的 8 个网关。可选的[对话审批卡片](#对话审批卡片)增加独立只读工具。服务端按连接权限提供操作目录和参数契约。执行目录操作时，用 `executor` 作为网关名，操作的 `name` 填入 `params.arguments.tool`，操作参数填入 `params.arguments.arguments`。接入代码见 [McpPlatformGatewayTools](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/application/platform/McpPlatformGatewayTools.java)。

| 目的 | 调用方式 |
| --- | --- |
| 确认身份 | `reachai_context` 返回平台身份、项目、`catalogRevision` 与权限快照提醒。传 `task` 可同时发现操作。未传 `task` 时，指定 `projectCode` 会附带项目体检 |
| 找操作说明 | `reachai_guide` 不传 `topic` 获取目录，传 `goal` 筛选。指定 `topic` 后读取步骤，`recommendedTools` 默认仅附带已授权的关联工具契约。未指定项目时省略 `projectCode` |
| 找可用操作 | `reachai_catalog` 可按 `module`、`query`、`mode` 检索。`module=all` 支持 `offset` 与 `limit` 分页。按返回的 `executor` 选择执行器 |
| 核对参数 | `reachai_tool_schema` 的 `names` 一次接收 1–20 个底层工具名。核对 `inputSchema`、必填字段、执行器和配对审批工具 |
| 只读查询 | `reachai_read` 接收 `tool` 和 `arguments`，限平台内部查询 |
| 试运行 | `reachai_trial` 使用相同参数结构。可发起外部请求或模型调用，须先核对试运行范围和成本 |
| 写入平台 | `reachai_write_draft` 使用相同参数结构。按 `writeEffect` 和描述核对影响。`DRAFT` 保存草稿，`IMMEDIATE` 直接生效，`TRIGGER` 启动处理，`REVOKE_OR_DELETE` 撤销或删除 |
| 申请与执行 | `reachai_approval` 接收 `stage`、`tool` 和 `arguments`。`REQUEST` 使用申请操作名，`EXECUTE` 使用已获批准的执行操作名 |

在自己的 Codex 里说「给订单项目新建智能体，只保存草稿」时，可用 `reachai_context(task="新建智能体，只保存草稿")` 同时核对身份和操作。按 `task.items` 中的权限和参数执行，先查重，创建身份后读修订再保存。任务模式默认省略授权明细和项目列表，项目不明时加 `includeProjects=true`。传入的项目编码只用于填写指南，不能代替后续调用的目标参数。若返回 `partial=true`，先核对缺少的必要权限。

短指南随 `task.guide` 返回。需要完整步骤时把 `guideTopic` 传给 `reachai_guide` 的 `topic`，已有参数定义时传 `includeSchemas=false`。未命中任务时用 `reachai_catalog` 按单个目标或模块查找。常见任务未指定 `limit` 时，首页只列出相关操作和参数。返回顺序表示相关性，不规定执行顺序。

按 `inputSchema` 指定项目。声明 `oneOf` 的操作在 `projectCode` 和 `projectId` 中只填一个。在业务系统中创建智能体、创建工作流或查 Agent SDK 登记尝试时，可单传项目编码，同时提供编号时须一致。平台只从当前账号可见的项目中精确匹配，非唯一或不可见时先核查范围，禁止去掉项目参数重试。

普通任务、指南的推荐列表和常规搜索省略审批执行工具。`module=all`、`mode=APPROVAL`、按工具名检索和显式查参数仍支持完整的授权目录。平台审批查询统一走 `reachai_read`。用 `reachai_platform_approvals_list` 找回申请，用 `reachai_platform_approval_status` 和原 `approvalId` 查进度。只有本连接已获批准、当前有权且可唯一确定执行操作时才附带 `approvedTool`。核对后由原连接调用 `reachai_approval`，填写 `stage=EXECUTE`、`tool=approvedTool.name`，在内层 `arguments` 提供原 `approvalId` 和契约要求的其他参数。执行阶段不接受申请操作名。结果未知时回查原申请，不能重放。员工业务写审批另按[员工身份和写审批](#员工身份和写审批)处理。

待审的 `REQUEST` 和状态查询返回 `data.id` 及 [`decision` 处理入口](ai-coding.md#在对话或工作台做决定)。状态查询可传 `waitSeconds`（0–20 秒，默认 0）。同一项目同次同步的新增方法接纳申请可用 `reachai_platform_approval_group` 传 2–20 个不同的 `approvalIds` 集中查询。分组沿用原单，不另建审批。状态变化或等待结束时逐项查看 `items[].data.status` 与 `items[].approvedTool`。只有待处理的项会出现在审核链接中。繁忙时可能提前返回当前状态。

目录缓存按连接隔离。`catalogRevision` 跟踪网关描述、模块及工具契约，包括嵌套参数、枚举和执行模式。它不代表当前用户的授权版本，权限变化后需重新发现。项目清单或体检调用失败时，对应的 `projectsStatus` 或 `projectDoctorStatus` 为 `UNAVAILABLE`，不能据此判断没有项目。

分页结果中 `nextOffset` 指向下一页。当页的 `schemaCount` 表示带参数定义的条目数，`schemasTruncated=true` 表示当页仅部分条目带定义。按名称向 `reachai_tool_schema` 补查所需契约，翻页不会补齐当前页的定义。

检查 Workflow 草稿时，先用 `reachai_catalog` 查询 `workflow` 模块，核对 `reachai_workflow_working_copy` 的参数和执行器。以下是替换真实 ID 前的完整请求示例。

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "method": "tools/call",
  "params": {
    "name": "reachai_read",
    "arguments": {
      "tool": "reachai_workflow_working_copy",
      "arguments": { "workflowId": "<当前项目的工作流 ID>" }
    }
  }
}
```

把操作名直接填入 `params.name` 会在分发前被拒绝。若收到 `MCP_GATEWAY_*` 契约或执行器错误，核对返回的最新 schema、操作名、执行器与审批阶段。

### 对话审批卡片

在 Control [启用对话审批](admin/operations.md#开启-ai-coding-对话审批)后，平台连接公布资源能力和两个顶层只读工具。均不接收选择、凭据或执行指令。项目 Key 和员工连接看不到卡片工具和资源。

| 工具 | 定位与回读 |
| --- | --- |
| `reachai_review` | 支持卡片的平台申请附带 `decision.card`，按其中的 `tool` 与 `arguments` 调用，传 `{"approvalIds":["原申请的 UUID"]}`。单张申请沿用状态查询，同批 2–20 张新增方法接纳申请沿用分组查询 |
| `reachai_managed_review` | 只传 `{"taskId":"原 AI Coding 任务编号"}`，查看本人发起的托管 Codex 执行。返回任务定位信息和执行状态，不含命令。等待审批时按 `decision.resume` 回读同一任务。执行器直接接收决定，无需调用 `reachai_approval` |

兼容 [MCP Apps](https://modelcontextprotocol.io/extensions/apps/overview) 的宿主通过工具的 `_meta.ui.resourceUri` 发现 `ui://reachai/approval-v1.html`，经 `resources/read` 读取 `text/html;profile=mcp-app`。按资源 CSP 限制网络，使用独立的安全源与隔离存储，完成 `ui/initialize` 后发送 `ui/notifications/tool-result`。已配对的卡片通过[审批专用接口](contracts/public-routes.md)取回实际内容。决定信息不经过工具，宿主通知只用于提醒重新查询。无法展示卡片时使用返回的 `reviewPath` 或在工作台打开原申请、原任务。

托管卡片以 `connectionId`、`taskId`、`executionId`、`interactionId` 预览本次命令。提交决定还需携带预览返回的 `expectedDigest`。Control 复核执行发起人、连接和当前账号对项目的 `platform:write` 或 `workflow:write` 权限、原任务与执行绑定、等待状态、期限及展示内容。只支持可完整核对的 `COMMAND`。其他类型或参数被遮蔽、截断时回工作台。内容变化或决定结果不明时先回读原任务，勿重发。

### 授权、写入与结果

- **权限**取连接快照和账号实时授权的交集。账号停用、连接断开、过期或会话撤销会阻止调用。新增权限须由账号本人通过「同步最新权限」更新快照，`POST /api/me/ai-connections/{id}/sync-permissions` 保留原 Token 并记录审计。
- **并发编辑**先读取草稿、知识库设置或业务资源的当前修订，按契约提交 `baseRevision` 或 `expectedRevision`。发生 `409` 或 `*_CHANGED` 时重新读取、比较、合并，不能只换修订号重放。
- **高影响操作**申请时冻结前后快照、归属和修订，使用独立密钥加密。新申请待审期为 1 小时，重复查询和重新配对均不续期。本人在「消息与待办」或已配对的对话审批卡片批准后，原连接才能调用对应的执行工具一次。批准时将 `expiresAt` 取为原截止时间与批准后 30 分钟两者中的较早时间。执行前重新比对，发生变化则拒绝。
- **敏感参数**读取时脱敏。`******` 表示沿用原密钥。需要新密钥的审批单只保存加盐指纹，执行时原连接须提供相同值通过校验。
- **结果不明**时按原 `invocationId`、`trialId` 或业务编码查询实际状态，不能换号重发。写入派发前须持久化审计意图。审计记录连接、账号、操作和结果，避免存储参数与响应正文。
- **上传大文件**使用原连接向 `POST /mcp/platform/uploads?fileName=…` 上传原始文件。单个最多 20 MiB，每连接最多 5 个待用 `uploadId`，1 小时过期，按导入流程单次消费。[上传存储](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/application/platform/McpPlatformUploadStore.java)优先使用数据库，缺少映射或表时回退到本机临时目录。多实例部署见[当前边界](status.md#平台-ai-连接与-ai-coding)。

### 怎么判断一项操作能不能交给 AI

检查当前账号的目录与实时权限，再核对目标资源和执行器。例如读 Workflow 工作副本、试跑、保存与发布申请分别属于不同执行模式。看到页面按钮、源码里有工具或收到成功的申请响应，都不能证明发布已完成。

创建连接和领取一次性秘密、最终批准或拒绝审核、处理人工确认、提交合规签署等环节由人完成。业务系统项目签名、员工业务身份和平台 AI 连接不能相互替代。工具缺失时查明原因，不能改走 SQL 或借其他账号绕过权限。

[平台 AI 覆盖报告](ai-coding.md)用于查找前端请求与工具的对应关系。它不判断当前调用者是否有权使用，也不证明一次真实任务已经完成。

## A2A

A2A 连接已发布的本地 Agent 与受信任远端 Agent，Control 管理 Publication、Revision、Principal、Trust、Credential、Task / Event / Artifact，Runtime 执行固定的 Agent 配置与真实取消。

管理端在「A2A 互联中心」提供「对外发布」「外部 Agent」「协作任务」和「信任与策略」。生产发布须通过内部预检、信任策略校验并明确确认。未执行外部一致性验证也可发布，修订会保留“未执行”状态。若已有明确失败记录，应修复并创建新修订。发布成功不代表外部调用已验证。

| 主线 | 方向与操作边界 |
| --- | --- |
| 对外发布（`INBOUND`） | 外部 Agent → 本平台 Agent。选择已有 Agent 的已发布配置版本，配置开放契约和访问权限，检查并确认发布；不复制另一份 Agent |
| 外部 Agent（`OUTBOUND`） | 本平台 Agent → 外部 Agent。通过 Agent Card 接入、验证并审核固定版本，再由本地 Agent 的协作配置显式绑定与授权委派 |

Agent Card 使用 Host-based `/.well-known/agent-card.json`，协议使用 `/a2a/v1/**`、`A2A-Version: 1.0` 和 JSON。入站身份来自协议认证，metadata 不授予租户、用户、角色或 scope；出站委派固定远端修订与信任策略。载荷按策略加密，传输审计只留安全摘要，Task 与 outbox 持久化防止完成或取消事件丢失。新增扩展方向受 [当前边界](status.md) 与 [运维门禁](operations.md) 约束。

## API 市场

Capability 服务维护公开 API 目录、版本、操作和验证记录。各类 Agent 与独立工作流可以[挂载市场 API](developer/openapi-import.md#给应用挂载市场-api)。Control 核验管理人和接收对象，Runtime 按应用解析实际授权，核对操作来源、连接修订和参数后发送请求。

Control 核实会话和目标应用。Runtime 保存连接与授权，调用时向 Capability 复核当前契约和主机，拒绝已停用、撤权或过期的绑定。目录查询和 AI 编程工具不授予出站权限，浏览器与模型不能提供任意目标地址。
