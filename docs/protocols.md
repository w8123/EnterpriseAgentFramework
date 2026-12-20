# 开放协议

## MCP 开放

MCP 开放将已接纳的业务方法与已发布 Workflow 组成平台提供的 MCP 服务，供员工自己的 AI 工具或授权第三方客户端调用。“开放”不代表匿名公开；平台对入站 MCP 消费实施严格的版本快照、风险下限与身份校验（Workflow 出站调用外部受控 MCP 工具见 [Workflow `MCP_CALL` 节点](workflow.md#节点配置)）。

Publication 发布产生不可变修订。应用与员工连接列出业务工具时，先核对快照、风险与连接范围，再按业务角色和项目批量校验 Tool ACL。未明确允许的工具不返回名称、描述或参数。调用时重新检查权限，之前读到的清单不能作为调用凭证。

| 调用方 | 使用方式与约束 |
| --- | --- |
| 应用 / 第三方客户端 | 使用绑定单个服务的客户端凭证，受工具 scope、有效期和发布状态约束 |
| 企业员工 | 在业务系统 AI 面板或员工个人页选择系统、生成个人连接，将配置粘贴到自己的 Claude Code / Codex / WorkBuddy 等工具 |

公共协议采用 JSON-RPC 2.0 与 Streamable HTTP，实际版本协商、路径和开启状态以 [MCP 实现](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp)及[公共路由](contracts/public-routes.md)为准。业务方法从 owner 派生协议定义；HTTP API 通过固定 API owner 的已发布单步或多步 Workflow 暴露，不复制为第二套通用 Tool 资产。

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
4. 审批人在「待办与审核」或「员工连接与审批」通过后，服务端重新校验全部执行条件，再以该员工本人身份（及配置的员工业务令牌策略）单次派发；并发批准不会重复执行，契约漂移或权限失效记为失败。
5. 员工可在个人页查询进度。个人连接列出 `reachai_approval_status` 时也可用它查询。嵌入式助手只返回审批单号和状态，不提供此查询工具。断开连接、停用账号、凭据过期或权限收回立即阻止后续调用。
6. 员工个人连接默认提供网页协同内置工具：`reachai_my_systems` 列出该员工有权访问的业务系统、网址、已登记页面路由及 Page Bridge 动作契约；`reachai_page_action_dispatch` 仅向同一租户与员工账号当前打开的活动 Embed 页面会话下发受控动作，并按动作 `submit_policy`（`PAGE_CONFIRM` / `AUTO` / `DRAFT_APPROVAL`）执行确认或阻断；在未接入 Page Bridge 的遗留网页由浏览器插件直接点击完成提交后，客户端通过 `reachai_browser_action_report`（幂等去重并剥离 URL 敏感票据）将记录归入员工「任务记录」与管理端「AI 使用情况」。

调用记录与 Run/Trace 完整关联员工、工具、业务系统和执行结果。成功运行经验可按 [Agent Skill 流程](agent.md) 脱敏沉淀并审核发布，员工仅能下载当前系统允许的已发布 Skill 包，操作指南见 [在自己的 Codex / Claude Code 里办业务](business/own-ai-tool.md)。

## 平台 AI 连接

平台用户可在管理端「AI 工具接入」（`/me/ai-connections`）创建和断开自己的平台 AI 连接，供 Codex、Claude Code 等编码智能体通过 `/mcp/platform` 协助管理其获授权的平台资源。该连接属于真实平台账号，不与员工业务连接、项目 AI Coding Key 或浏览器登录 Cookie 互换。

### 统一安全与执行协议

`/mcp/platform` 的 `tools/list` 只返回下表中的 8 个网关。`tools/call` 的 `params.name` 仅接受这些网关名。服务端按连接权限提供操作目录和参数契约。执行目录操作时，用 `executor` 作为网关名，操作的 `name` 填入 `params.arguments.tool`，操作参数填入 `params.arguments.arguments`。接入代码见 [McpPlatformGatewayTools](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/application/platform/McpPlatformGatewayTools.java)。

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

按 `inputSchema` 指定项目。声明 `oneOf` 的操作在 `projectCode` 和 `projectId` 中只填一个。创建智能体、创建工作流、查 Agent SDK 登记尝试和选择 API 市场接入时，可单传项目编码，同时提供编号时须一致。平台只从当前账号可见的项目中精确匹配，非唯一或不可见时先核查范围，禁止去掉项目参数重试。

普通任务、指南的推荐列表和常规搜索省略审批执行工具。`module=all`、`mode=APPROVAL`、按工具名检索和显式查参数仍支持完整的授权目录。平台审批查询统一走 `reachai_read`。用 `reachai_platform_approvals_list` 找回申请，用 `reachai_platform_approval_status` 和原 `approvalId` 查进度。只有本连接已获批准、当前有权且可唯一确定执行操作时才附带 `approvedTool`。核对后由原连接调用 `reachai_approval`，填写 `stage=EXECUTE`、`tool=approvedTool.name`，在内层 `arguments` 提供原 `approvalId` 和契约要求的其他参数。执行阶段不接受申请操作名。结果未知时回查原申请，不能重放。员工业务写审批另按[员工身份和写审批](#员工身份和写审批)处理。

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

### 授权、写入与结果

- **权限**取连接快照和账号实时授权的交集。账号停用、连接断开、过期或会话撤销会阻止调用。新增权限须由账号本人通过「同步最新权限」更新快照，`POST /api/me/ai-connections/{id}/sync-permissions` 保留原 Token 并记录审计。
- **并发编辑**先读取草稿、知识库设置或分类的当前修订，按契约提交 `baseRevision` 或 `expectedRevision`。发生 `409` 或 `*_CHANGED` 时重新读取、比较、合并，不能只换修订号重放。
- **高影响操作**申请时冻结前后快照、归属和修订，使用独立密钥加密，有效期 30 分钟。本人在「待办与审核」批准后，原连接才能调用对应的执行工具一次。执行前重新比对，发生变化则拒绝。
- **敏感参数**读取时脱敏。`******` 表示沿用原密钥。需要新密钥的审批单只保存加盐指纹，执行时原连接须提供相同值通过校验。
- **结果不明**时按原 `invocationId`、`trialId` 或业务编码查询实际状态，不能换号重发。写入派发前须持久化审计意图。审计记录连接、账号、操作和结果，避免存储参数与响应正文。
- **上传大文件**使用原连接向 `POST /mcp/platform/uploads?fileName=…` 上传原始文件。单个最多 20 MiB，每连接最多 5 个待用 `uploadId`，1 小时过期，按导入流程单次消费。[上传存储](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/application/platform/McpPlatformUploadStore.java)优先使用数据库，缺少映射或表时回退到本机临时目录。多实例部署见[当前边界](status.md#平台-ai-连接与-ai-coding)。

### 怎么判断一项操作能不能交给 AI

检查当前账号的目录与实时权限，再核对目标资源和执行器。例如读 Workflow 工作副本、试跑、保存与发布申请分别属于不同执行模式。看到页面按钮、源码里有工具或收到成功的申请响应，都不能证明发布已完成。

创建连接和领取一次性秘密、最终批准或拒绝审核、处理人工确认、提交合规签署等环节由人完成。业务系统项目签名、员工业务身份和平台 AI 连接不能相互替代。工具缺失时查明原因，不能改走 SQL 或借其他账号绕过权限。

[平台 AI 覆盖报告](ai-coding.md)用于查找前端请求与工具的对应关系。它不判断当前调用者是否有权使用，也不证明一次真实任务已经完成。

## A2A

A2A 连接已发布的本地 Agent 与受信任远端 Agent，Control 管理 Publication、Revision、Principal、Trust、Credential、Task / Event / Artifact，Runtime 执行固定的 Agent 配置与真实取消。

管理端在「A2A 互联中心」下设「总览 / 对外发布 / 外部 Agent / 协作任务」，并从「管理工具」提供「信任与策略」与「开发与诊断」：

| 主线 | 方向与操作边界 |
| --- | --- |
| 对外发布（`INBOUND`） | 外部 Agent → 本平台 Agent。选择已有 Agent 的已发布配置版本，配置开放契约和访问权限，检查并确认发布；不复制另一份 Agent |
| 外部 Agent（`OUTBOUND`） | 本平台 Agent → 外部 Agent。通过 Agent Card 接入、验证并审核固定版本，再由本地 Agent 的协作配置显式绑定与授权委派 |

Agent Card 使用 Host-based `/.well-known/agent-card.json`，协议使用 `/a2a/v1/**`、`A2A-Version: 1.0` 和 JSON。入站身份来自协议认证，metadata 不授予租户、用户、角色或 scope；出站委派固定远端修订与信任策略。载荷按策略加密，传输审计只留安全摘要，Task 与 outbox 持久化防止完成或取消事件丢失。新增扩展方向受 [当前边界](status.md) 与 [运维门禁](operations.md) 约束。

## API 市场

API 市场属于 Capability 服务，维护外部公开 API 目录、固定版本、Operation 和项目接入意图。项目内实际消费仍进入正式 HTTP API owner、Runtime 生效连接、受控验证与 Workflow 发布链。收录、配置中、凭证就绪和验证通过分别表达状态；Operation 或来源变化不静默恢复旧引用，浏览器从市场选择条目不直接获得任意 URL 出站调用权。
