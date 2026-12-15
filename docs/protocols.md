# 开放协议

## MCP 开放

MCP 开放将已接纳的业务方法与已发布 Workflow 组成平台提供的 MCP 服务，供员工自己的 AI 工具或授权第三方客户端调用。“开放”不代表匿名公开；平台对入站 MCP 消费实施严格的版本快照、风险下限与身份校验（Workflow 出站调用外部受控 MCP 工具见 [Workflow `MCP_CALL` 节点](workflow.md#执行交互和恢复)）。

管理端提供 MCP 服务、员工连接、写操作审批和调用记录。Publication 发布产生不可变修订（发布名称支持中文），外部可见工具列表是发布快照与调用方授权范围的交集；凭证轮换、吊销或暂停服务立即影响新调用。

| 调用方 | 使用方式与约束 |
| --- | --- |
| 应用 / 第三方客户端 | 使用绑定单个服务的客户端凭证，受工具 scope、有效期和发布状态约束 |
| 企业员工 | 在业务系统 AI 面板或员工个人页选择系统、生成个人连接，将配置粘贴到自己的 Claude Code / Codex / WorkBuddy 等工具 |

公共协议采用 JSON-RPC 2.0 与 Streamable HTTP，实际版本协商、路径和开启状态以 [MCP 实现](../reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/)及[公共路由](contracts/public-routes.md)为准。业务方法从 owner 派生协议定义；HTTP API 通过固定 API owner 的已发布单步或多步 Workflow 暴露，不复制为第二套通用 Tool 资产。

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
5. 员工通过 `reachai_approval_status` 或个人页查询进度。断开连接、停用账号、凭据过期或权限收回立即阻止后续调用。
6. 员工个人连接默认提供网页协同内置工具：`reachai_my_systems` 列出该员工有权访问的业务系统、网址、已登记页面路由及 Page Bridge 动作契约；`reachai_page_action_dispatch` 仅向同一租户与员工账号当前打开的活动 Embed 页面会话下发受控动作，并按动作 `submit_policy`（`PAGE_CONFIRM` / `AUTO` / `DRAFT_APPROVAL`）执行确认或阻断；在未接入 Page Bridge 的遗留网页由浏览器插件直接点击完成提交后，客户端通过 `reachai_browser_action_report`（幂等去重并剥离 URL 敏感票据）将记录归入员工「任务记录」与管理端「AI 使用情况」。

调用记录与 Run/Trace 完整关联员工、工具、业务系统和执行结果。成功运行经验可按 [Agent Skill 流程](agent.md) 脱敏沉淀并审核发布，员工仅能下载当前系统允许的已发布 Skill 包，操作指南见 [在自己的 Codex / Claude Code 里办业务](business/own-ai-tool.md)。

## 平台 AI 连接

平台用户可在管理端「AI 工具接入」（`/me/ai-connections`）创建和断开自己的平台 AI 连接，供 Codex、Claude Code 等编码智能体通过 `/mcp/platform` 协助管理其获授权的平台资源。该连接属于真实平台账号，不与员工业务连接、项目 AI Coding Key 或浏览器登录 Cookie 互换。

### 统一安全与执行协议

- **永久固定网关外壳与动态目录（免客户端刷新升级）**：`/mcp/platform` 的 `tools/list` 固定暴露 **8 个稳定网关工具**，使 TRAE、Cursor、WorkBuddy、Codex、Claude Code 等客户端无需随服务端迭代频繁刷新缓存，也不受 IDE 工具数与描述长度上限截断：
  1. **导航与规范（2 个）**：`reachai_context`（查看连接身份、可访问项目、目录修订 `catalogRevision`、权限快照落后提醒及可选项目接入体检）与 `reachai_guide`（读取 `ai-assist/guides/` 操作规范，默认自动附带该场景关联底层工具当前最新的 `inputSchema`，兼容原 `reachai_integration_guide`）。
  2. **动态模块目录与契约（2 个）**：`reachai_catalog`（按 `project_onboarding`、`capability_api`、`workflow`、`agent`、`skill`、`knowledge_index`、`model`、`mcp_a2a`、`run_eval_automation`、`governance_me` 10 大动态模块浏览、关键词检索或 `module="all"` 分页拉取，少量命中直带 Schema）与 `reachai_tool_schema`（批量查询 1–20 个底层工具最新 `inputSchema`、执行器及审批配对工具）。
  3. **四级安全执行器（4 个）**：按副作用边界隔离为 `reachai_read`（纯平台只读）、`reachai_trial`（外部请求/模型连通与沙箱只读试运行）、`reachai_write_draft`（工作区草稿与安全写入）、`reachai_approval`（高影响变更本人审核状态机 `REQUEST | STATUS | LIST | EXECUTE`）。`tools/call` 同时向后兼容直接传入全部底层工具名；通过网关执行时若参数与服务端最新契约不符或走错执行器，服务端仅对已获授权工具在 `MCP_GATEWAY_*` 响应中附带最新 `inputSchema` 供 AI 当场自愈，且写入意图与调用审计穿透记录真实底层工具名。
- **最小交集授权与原 Token 在线同步权限**：连接最多拥有快照记录的角色与权限范围，且每次调用都与账号**当前实时授权**取交集；账号停用、连接断开、过期或全局会话撤销立即阻断调用。当平台升级引入新权限码或账号获授新权限时，AI 不可自行扩权；账号本人可在控制台「AI 工具接入 → 访问凭据」点击「**同步最新权限**」（`POST /api/me/ai-connections/{id}/sync-permissions`）原位更新有效凭据的权限快照，**保持原 Token 不变**且记录 `PLATFORM_AI_CONNECTION_PERMISSIONS_SYNCED` 审计事件。
- **乐观修订校验**：编辑 Agent 草稿、Workflow 工作副本、知识库设置与业务能力分类时，必须先读取上下文中的当前修订（`baseRevision` 或 `expectedRevision`），服务端在行锁内校验修订与项目归属；冲突时保留线上数据并返回 `409` 或 `*_CHANGED`，AI 必须重新读取合并，严禁盲目覆盖。旧版无修订写入口已关闭。
- **本人审核与单次消费**：高影响管理写操作由 AI 提交 `request_*` 审核申请，服务端使用独立密钥（`REACHAI_PLATFORM_AI_APPROVAL_KEY_*`）加密冻结变更前后快照、资源归属与当前修订（有效期 30 分钟）；连接所属本人在「**待办与审核**」核对批准后，仅允许原连接调用对应的 `execute_approved_*` 单次消费执行，执行前再次读取比对，期间发生任何变更即拒绝执行。
- **密钥指纹护密与脱敏**：读取接口始终返回脱敏连接与掩码（`******` 表示沿用原密钥）；涉及新密钥（模型连接、提供商账号、业务系统注册凭据、Workflow 凭据）的审批单**只保存加盐 SHA-256 指纹**，不落盘明文密钥，执行审批时须由同一连接再次传入同一明文并通过指纹核验。
- **未知结果不重发与意图审计**：所有平台工具调用只审计连接、账号、操作与结果状态（不记录参数与响应正文），写入派发前先持久化审计意图，审计不可用时拒绝派发。网络超时或响应未确认时统一返回 `UNKNOWN`，AI 必须按原 `invocationId`、`trialId` 或业务编码查询实际状态，严禁换号重发。
- **受控大文件上传**：超出 JSON-RPC 请求体限制的知识库文档或 Skill ZIP 包，先由原连接向 `POST /mcp/platform/uploads?fileName=…` 上传原始文件（最大 20 MB，每连接最多 5 个待用 `uploadId`，1 小时过期，存于 Control 本机临时目录），再交由导入工具单次消费（调用前即删除临时文件，结果 `UNKNOWN` 时先核对目标再重新上传）。

### 平台 AI 已开放能力矩阵

目前平台 AI 连接已覆盖 **353 / 463** 项管理端请求链路，各领域工具分工如下：

| 领域 | 只读查看与直接执行（草稿 / 沙箱 / 安全动作） | 需本人审核后单次执行（`request_*` → `execute_approved_*`） |
| --- | --- | --- |
| **项目、接入工作台与项目资源** | 读取授权项目配置与阻塞项、注册实例列表/改状态/清理离线、重扫项目、SDK 接入自检与同步扫描、手工登记页面与标记分析发现、AI Coding 任务读取/新建/取消/答复、项目接入模块检查点读取/汇报与双端决策轮询（`reachai_onboarding_checkpoint*` / `reachai_onboarding_await_decision`）；查看项目资源别名授权、读写与混合检索项目实体存储（`ReachStore`） | 业务系统新建、基本信息修改、删除（`BUSINESS_SYSTEM_CHANGE`）；注册凭据替换（只存指纹）；保存或删除项目资源别名授权；项目模块正式确认开放仍仅限人在控制台执行 |
| **业务方法与 HTTP API** | 读取能力与 API 目录、引用影响面、变更列表；只读试调用（项目测试身份/配置连接）；新建/重命名分组、分类替换；接纳观察到的 HTTP API、批量上传手工 HTTP 接口（`reachai_http_apis_upload`，单次 ≤200 条） | 业务方法与 HTTP API 写入试调用；能力变更采纳、忽略与回滚（`CAPABILITY_CHANGE_REVIEW`）；HTTP API 连接保存与覆盖移除（`HTTP_API_CONNECTION_CHANGE`） |
| **Workflow 与凭据** | 搜索与读取详情/版本/Agent 引用、创建空草稿、结构化 Patch 预览与保存、发布前校验、运行时校验、整稿只读试运行（`trialId` 幂等去重）与状态查询、读取/取消调试会话、读取打码凭据与新建未引用 Workflow 凭据、从运行记录检查并创建候选 Workflow 任务 | Workflow 版本发布（冻结固定后的 GraphSpec 与依赖）、回滚历史版本、同步页面助手到项目页面副驾驶、页面 Workflow 工程交付（`PAGE_WORKFLOW_DELIVERY`）、修改或停用 Workflow 凭据（新密钥只存指纹） |
| **提示词库（Prompt Registry）** | 浏览与检索提示词模板、查看版本历史与双版本 Diff、创建与保存提示词草稿、在线变量渲染预览测试 | 发布不可变提示词版本、切换环境标签（如 `production` / `staging` / `canary`）与生产灰度分流权重、归档或删除提示词 |
| **Agent 与标准 Skill** | 读取 Agent 列表/上下文/统计、创建 Agent 身份、保存配置草稿与复制历史版本、准备不挂载的知识问答 Workflow；浏览 Skill 目录/版本/审核记录/包内文件、探查并钉住提交导入外部 Skill 市场版本、上传检查并导入待评审 Skill ZIP、从运行记录预览并生成待评审 Skill 草稿 | Agent 配置发布（固定 Workflow 白名单版本）、更新至最新 Workflow 版本或挂载知识问答发布（`AGENT_WORKFLOW_PUBLISH`）、Agent 启用/停用/删除（`AGENT_LIFECYCLE_CHANGE`）；Skill 版本评审通过/驳回、发布/设默认/弃用/撤销 |
| **知识库与业务索引** | 读取授权知识库目录/文件/切片/统计/命中记录与依赖状态、新建知识库、检索测试（≤20 库）、上传文件提交导入任务（停在待入库）、读取/重试失败导入任务、重新解析未提交文件、切片重新向量化；读取/搜索业务索引、新建空业务索引与触发重建 | 知识库设置原子保存（校验模型授权并提示检索范围扩大影响）、导入任务正式入库与取消、切片内容改写与启停（`KNOWLEDGE_CHUNK_CHANGE`）、删除知识库或文件（`KNOWLEDGE_DELETE`）；业务索引修改与删除（`BUSINESS_INDEX_CHANGE`） |
| **模型中心与 API 市场** | 查看模型模板、提供商账号（脱敏）、模型实例与目录状态；对已保存实例做连接测试、用未保存草稿测试连接或发现模型（禁止携带已有实例 ID 防密钥外泄）、更新模型目录设置与触发同步；浏览 API 市场、登记“配置中”接入与停用接入 | 模型实例新建/修改/归档（`MODEL_INSTANCE_CHANGE`）、提供商账号新建/修改/删除与批量接入模型（`MODEL_PROVIDER_ACCOUNT_CHANGE`，要求平台级模型管理权限，密钥只存指纹） |
| **MCP 开放与 A2A Hub** | 查看 MCP 概览/用量/调用日志、发布列表/修订/预览/预检/客户端前缀/员工接入配置、编辑未发布 MCP 草稿、查看并直接断开员工个人连接、只读查看员工写操作审批；只读查看 A2A 概览/发布/远程 Agent/任务/信任/凭据指纹及审计载荷 | MCP 服务发布（含不可逆工具显式确认）、暂停、恢复、归档、回滚修订、修改员工接入、修改或吊销客户端（`MCP_PUBLICATION_CHANGE`） |
| **运行、评测、流程进化与自动化** | 查看运行中心对话与原始 Trace、诊断与对比、等待人工确认步骤列表、读取步级检查点（Time-Travel 快照）与运行反馈并沉淀为评测集；浏览流程进化（轨迹聚类热力与候选路径指标）并一键固化为 Workflow 草稿或忽略噪声路径；直接创建评测数据集、数据集版本（含从 Trace 生成）、创建与取消只读沙箱评测实验；查看自动化列表/就绪度/运行记录、暂停、立即运行、重试与取消单次运行 | 运行重放与步级检查点状态修补回放（`RUN_REPLAY`，冻结原版本快照并受副作用保护）；自动化新建、修改、恢复与归档（`AUTOMATION_CHANGE`） |
| **账号、权限、身份与个人空间** | 查看 Tool ACL 规则/角色/判定解释；平台管理员只读查看平台账号、角色、权限码与审计事件；查看运行时用户映射、业务用户与账号身份；查看/重试记忆合规擦除请求；读写连接所属本人的个人记忆与分组、导出记忆、查看与吊销本人平台 AI 连接 | Tool ACL 单条增删改与批量授权（`TOOL_ACL_CHANGE`）；平台账号修改/强制下线/角色替换与自定义角色新建修改（`ACCOUNT_CHANGE`，禁止修改本人账号或本人持有角色）；运行时用户映射与业务身份保存（`IDENTITY_MAPPING_CHANGE`，禁止映射本人）；嵌入式对话接入策略修改与删除登记页面（`EMBED_CHANGE`）；新建记忆合规擦除请求（`MEMORY_ERASURE_REQUEST`） |

### 仅限人操作的红线与未开放项

`scripts/report-platform-ai-coverage.mjs` 对其余 110 个未生成平台 AI 工具的前端请求逐项维护原因分类并由自动化测试守卫：

- **秘密生成与登录凭据（绝不经手 AI）**：新建平台账号、重置用户密码、修改平台登录认证方式、新建平台 AI 连接、新建 MCP 客户端与轮换客户端 API Key、在控制台录入 HTTP API 原始凭据或补齐 API 市场密钥。
- **人类最终把关与合规签署**：批准或拒绝平台 AI 审核单、批准或拒绝员工业务写操作审批、处理工作流运行中的「人工确认」待办、发放 AI Coding 外部接入包、启动托管执行并处理其审批与最终验收、提交记忆擦除人工合规证据、一键清空个人全部记忆。
- **调试与冻结边界**：新建不受只读限制的 Studio 交互式调试会话及单节点调试、读取嵌入对话聊天正文、页面动作真实调试、业务索引记录推送（仅限业务系统项目 Key），以及随产品范围冻结的 A2A 写操作。
- **待后续迁移的少量管理项**：见 [当前边界](status.md)。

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
