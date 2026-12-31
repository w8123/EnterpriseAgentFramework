# AI Coding

AI Coding 将接入和改造目标交给外部编码工具，并在平台中保留任务、交付物与真实验收。页面识别、只读分析、代码实施和业务验收分别建模，不把提交文字或任务完成消息当作上线证据。

## 一次交接中 AI 看到什么

| 阶段 | 维护位置与检查方法 |
| --- | --- |
| 页面生成需求 | [场景模板](../ai-admin-front/src/components/ai-access/prompts)传递任务和页面数据。未指定的项目不作为指南参数，页面错误和示例不授予写入权限 |
| 连接发现能力 | [平台 MCP](protocols.md) 提供身份、主题和工具目录。[指南](../services/reachai-control-service/src/main/resources/ai-assist/guides)说明如何选择操作，输入参数与权限以本次连接为准 |
| 员工办理业务 | [员工连接](business/own-ai-tool.md)使用业务身份。写入可能直接生效，也可能提交审批。嵌入式助手按 [Agent 本轮配置](agent.md#每一轮怎么选工具)提供工具 |
| 变更后核对 | `node --test scripts/evaluation/inventory-human-api-operations.test.mjs scripts/evaluation/report-platform-ai-coverage.test.mjs` 检查请求分类、关联工具、前端引用和服务端指南注册。运行时可见性另由 MCP、Supervisor 测试核对 |

`node scripts/evaluation/inventory-human-api-operations.mjs --json` 提取前端请求、浏览器存储与事件绑定位置。`node scripts/evaluation/report-platform-ai-coverage.mjs --json` 只统计管理端请求，区分同一请求位置的不同路径，保留不能静态解析的表达式。嵌入 SDK 和员工门户单列。命中关联工具只能说明有相关操作，不能证明完整业务流程已开放或验收。

## 入口和身份

| 通道 | 身份与用途 |
| --- | --- |
| 管理端任务控制台 | 平台会话与项目权限，创建任务、查看进度和验收 |
| 平台 MCP 任务连接 | 人在控制台为已有任务生成一次性领取码；AI 使用本人平台连接领取，任务权限绑定该连接。项目接入和 AI 发起的改造任务可按各自流程绑定创建者连接 |
| 项目级 API | `X-ReachAI-AiCoding-Key`，读取 manifest、操作项目内 Agent / Workflow |

平台会话、项目 Key 与任务所属的 MCP 连接各有权限范围。领取码不写入日志或 Artifact，只能使用一次；任务调用还会重新核验项目权限与连接归属。Key 不进入 URL query、生成代码、浏览器运行时代码或 Artifact；完整端点从 `/api/ai-coding/projects/{projectId}/manifest` 发现。

用平台 MCP 领取后，后续任务操作使用同一连接。领取结果不会返回可转交的任务令牌。

## 任务协议

任务内核由 Control 的 [aicoding](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/aicoding)实现，任务种类通过 Provider 注册；页面工作台、项目接入和托管执行分别接入，不能把每种任务复制成另一套状态机。

| 状态事实 | 说明 |
| --- | --- |
| 连接 | 客户端是否在线、会话是否可通信 |
| 技术交付 | 文件、构建、测试、事件和 Artifact 是否完整 |
| 业务验收 | 目标服务、SDK 回调、页面动作和真实业务结果是否符合要求 |

事件、问题与 Artifact 绑定任务和发送身份，遵守幂等与顺序约束。重连或迟到回传不能覆盖终态，也不能把其他任务的证据移入本任务。未完成验收时任务保留明确缺口，不用新的会话授权或执行提示词绕过。

### 基础接入任务与资源批次

`reachai_project_onboarding_start` 创建或续接 `PROJECT_ONBOARDING`，只处理系统连接。默认验收 `CODE_READY`（SDK 配置与实例注册）和 `RUNTIME_READY`（有效在线心跳）。项目检查里的 `SDK_CALLBACK_READY` 单列同步回调证据。没有业务资源时也可完成基础接入。新报告保留项目识别、后端 SDK、网关、嵌入换票、最终检查五步，未选择嵌入时将 `EMBED_TOKEN` 标为 `SKIPPED`。历史六步报告中的 `BUSINESS_API` 仅保留作记录。

需要嵌入助手时，创建任务传 `embedChat=true`。首次配置使用空工具列表，已有线上版本沿用，未发布草稿保留。续接时按原任务范围执行。选中嵌入和升级前已包含嵌入的任务还要通过 `E2E_READY`。用授权账号在业务系统助手中新建会话、发送消息并等待回复。平台核对任务启动后同一会话内按顺序记录的消息。Python、Node.js、Go 和 PHP 还要把[签名换票](contracts/public-routes.md)和同项目唯一在线 SDK 实例的语言与实例标识对应起来。若 Capability 旧版本没有返回在线实例数，仍需已有的唯一实例签名回调证据，建议配套升级。截图与 `browserVerification` 供人工复核，无法代替平台证据。

用户要求[接入业务资源](developer/capabilities.md#接入业务资源)时，AI 可在同一对话继续，单独走 `business-resources` 指南与资源批次检查点。系统在线不会自动创建资源批次。批次发布不会结束基础接入任务，消息与待办分别显示两者的进度。

浏览器验收报告已应用、但有多条符合条件的页面 Workflow Trace 时，可用新的 `artifactKey` 回传同一报告并指定 `traceId`；除 `traceId` 外的报告内容必须与已应用版本一致。平台仍独立核验该 Trace 的页面会话、任务时间及精确 Workflow 版本，不因 AI 报告而跳过验收。

## 在对话或工作台做决定

编码工具与工作台共用任务、检查点和[原审批申请](protocols.md#统一安全与执行协议)。待处理项的 `decision` 提供相对当前 ReachAI 工作台的 `reviewPath` 和回读操作 `resume`。路径仅用于定位，打开链接不会提交决定。对于普通选择，可按 `submit.requiredInput` 补充用户明确给出的答案。没有 `submit` 时不能根据工具名猜测写入操作。

| 待处理项 | 如何继续 |
| --- | --- |
| 编程任务的普通问题 | `reachai_ai_coding_task_ask` 省略 `questionId` 时按任务与 `clientEventId` 生成。用原连接读 `reachai_ai_coding_task_questions`，只对仍为 `OPEN` 的问题提交明确回答。回答与任务验收相互独立 |
| 业务资源接入范围 | 对话与业务资源管理均可提交。平台记录来源和实际选择，推荐值不能代替用户决定 |
| 敏感接口、确认开放 | 由有权限的人核对本批内容。原连接短等并回读检查点，等待选择、审核或开放时不因缺少心跳判为断线 |
| 页面动作 | 用 `reachai_page_action_effect_review_get` 读取指定页面和动作。无有效审核时可从返回路径直接定位，审核后回读同一动作的契约摘要、实施版本和有效审核。业务资源接入批次还可集中审核符合条件的只读查询 |
| 平台 AI 申请 | 本人通过[已配对的对话卡片](developer/ai-tool-handoff.md#怎么处理-ai-提交的申请)或已登录工作台处理同一申请。模型转述、普通选择框和宿主消息都不能作为审批结果。原连接回读后按批准内容执行 |
| 托管执行授权 | 发起人可用[对话卡片](protocols.md#对话审批卡片)核对本次命令，也可在原任务处理。批准后由原 Worker 继续执行，AI 工具只需回读进度 |

等待超时表示尚未得到新结果。可先做不依赖决定的工作。会话中断后按[接入任务交接步骤](developer/ai-tool-handoff.md#接入任务怎么交接)读取最新状态，不要求用户复述已处理的决定。

## 页面改造

页面扫描识别路由、组件与接口，不凭名称推断价值。分析结果区分 `confirmedFact`、`technicalInference`、`openQuestion`，给出代码引用、实施参考与验收标准。资源绑定必须关联真实项目和页面，发布与回放能回到同一业务对象。

明确要接入业务资源时，按所需能力核对 SDK 与全局 Page Bridge 宿主配置，用 `reachai_onboarding_checkpoint_report` 汇报候选模块，排除登录鉴权、菜单字典和物理删除等底层接口。在 `SELECTING_MODULES` 阶段用 `reachai_write_draft` 调用 `reachai_onboarding_modules_select`，提供 `projectCode`、已选模块编码数组 `selectedModuleKeys` 和当前 `expectedRevision`。本次对话已明确范围且候选一致时可沿用。增量接入从 `OPENED` 选择新模块，保留既有发布。提交后回读 `selectionConfirmed`、`selectionSource` 和 `modules[].selected`。遇到冲突先核对另一端的选择。

用 `reachai_onboarding_await_decision` 短等工作台决定。AI 只能上报待确认的敏感接口，不能将跳过或保留伪装成本人结论。全部所选模块就绪后，由人在工作台点击「核对并发布」，核对提交类操作确认方式，点击「下一步，确认范围」。只有点击「确认并发布」后，才会同步页面动作策略（`submit_policy`）并将所选模块的已接纳方法发布到员工 MCP。页面助手需单独授权。

确认开放时，[业务资源管理](developer/capabilities.md#接入业务资源)将候选与正式模块对齐。检查点的 `formalModuleKey` 由平台写回，后续上报不能指定或替换此绑定。日常调整归属使用[平台 MCP](developer/ai-tool-handoff.md)，无需重新开放项目。

确认开放会核对检查点修订、所选方法的来源契约和员工发布草稿。Control 在同一事务内保存页面归属、员工发布和检查点。Capability 创建模块和调整方法归属的操作独立生效。若出现冲突（HTTP 409）或结果未知，请先回读检查点和业务资源，核对已生效的变更后再确认。模块进入归档预占后，Control 会等待该项目已经开始提交的归属变更完成，再核查引用。后续提交时若仍使用归档前的状态，系统会拒绝请求。

## 业务语义

项目接入前和开放后，可用 `reachai_guide` 读取 [business-resources](../services/reachai-control-service/src/main/resources/ai-assist/guides/business-resources.md) 主题。用 `reachai_read` 选择 `reachai_project_business_resources_get` 核对正式模块与归属。授权的创建、改名和资源调整走 `reachai_write_draft`，写入立即生效，冲突或结果未知时先回读。所有项目只维护正式模块，不通过原分类接口另建分组。Agent 模块选择使用 `project-module:<moduleKey>`，跨模块引用不授权。归档由管理端确认。

手动新增页面可用 `primaryModuleKey` 直接指定主归属。补充动作先回读页面，再传 `expectedPageId` 核对目标。SDK 页面上的动作须使用未被来源占用的键。接入检查点、改造报告和登记时间都不能证明动作已在浏览器成功执行。

在 **项目详情 → 业务资源管理 → 业务语义** 中点击 **提取业务语义**，参照示例在已连接的编程工具中发起提取。编程工具用 `reachai_guide` 读取 `business-semantics` 主题，限定本次模块，核对页面和代码证据。上报后由项目维护人员[核对业务语义](developer/capabilities.md#核对业务语义)。

使用平台 MCP 时，通过 `reachai_read` 选择 `reachai_project_semantics_get`，传项目编码，可按板块或能力标识分页查看地图、词典、分歧与已登记的卡片。核对代码与页面证据后，用 `reachai_write_draft` 选择 `reachai_project_semantics_upsert` 分批上报。复用项目词条用 `termKeys`，已登记页面按 `pageKey` 关联。操作会直接更新项目语义，保留已锁定的人工编辑和已裁决分歧。结果未知时先回读。能力发布、权限、执行参数契约和审批保持原有规则。详见[语义数据契约](contracts/internal-apis.md#项目业务语义)。

## AI 改造记录

项目的智能化改造采用「**外部 AI 编程工具主场协作 + 平台改造账本留档与实时事实对账**」模式，入口为项目详情「AI 改造记录」（`/registry/projects/{projectCode}/retrofit-records`），内置 Skill 为 `reachai-capability-retrofit`。不设网页前置派单或阻塞打勾工单，适用全部项目（SDK 代码声明项目、OpenAPI / HTTP API 导入项目及混合改造项目）。

| 层次 | 事实来源与治理规则 |
| --- | --- |
| 工具连接与身份溯源 | 开发者通过已授权的平台连接（WorkBuddy、Codex、Claude Code、Cursor、TRAE 等任意 MCP 客户端）调用 `reachai_retrofit_records`（只读）与 `reachai_retrofit_record`（汇报 / 更新）。提交人、`connectionId`、`toolLabel` 与 `toolKind` 由 Control 从认证连接提取；更新记录正文仅限创建人本人，支持 `clientRecordKey` 幂等去重与 `expectedRevision` 乐观并发校验，服务端自动拦截含明文令牌/密钥的文本 |
| 汇报快照（Reported Claim） | 存于 Control 拥有的 `control_project_retrofit_record`（`reachai.retrofit-record.v1`）：区分 `stage=PLANNED`（仅保存只读盘点方案）与 `stage=IMPLEMENTED`（已完成代码或接口改造），记录 `objective`、`planSummary`、`capabilities[]`、明确排除的不开放高危项 `excludedItems[]`、协同资产 `relatedAssets[]`、改动文件与本地测试记录 |
| 平台实时核验（Live Platform Truth） | Control 读取时动态向 Capability（`GET /internal/capability/projects/by-id/{projectId}/business-method-states` 与项目工具目录）及本地 `control_mcp_publication` 已发布快照对账，自动推导 `PLAN_ONLY` / `WAITING_SYNC` / `PENDING_REVIEW` / `READY_TO_OPEN` / `LIVE` 落地状态。若平台实际同步的 `sideEffect` 低于 AI 汇报预期（如汇报 `WRITE` 而代码同步为 `READ`），立即标记读写契约降级风险告警（`hasRiskDowngrade=true`） |
| 人工审核与上线 | AI 汇报文字绝不替代能力接纳或对外发布。团队成员可在控制台添加评审备注（`reviewerNote`）、归档作废记录、一键触发签名 `SDK_SYNC`，并在能力目录核对接纳后通过页面复用 MCP 发布权限将能力开放给员工 AI 工具 |

## Workflow API

| 操作 | 入口 |
| --- | --- |
| 创建工作副本 | `POST /api/workflows/ai-coding/workflows` |
| 上下文 | `GET /api/workflows/{workflowId}/ai-coding/context` |
| 校验 / Patch / 调试 / 发布 | `/api/workflows/{workflowId}/ai-coding/{validate|patch|run|publish}` |
| 页面助手资源与安全测试 | `/api/workflows/{workflowId}/ai-coding/page-assistant/**` |

先读取上下文与当前修订，再生成结构化 Patch，经服务端修改规则和 GraphSpec 校验后保存。补丁的 dry-run 不写入。资源绑定、项目范围和权限由服务端复核，不能直接写 Canvas 冒充流程。发布仍执行 [Workflow 发布契约](workflow.md)。

项目 REST 上下文的 `nodeTypes` 来自 [AgentGraphNodeType.catalog()](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/agent/graph/AgentGraphNodeType.java)，描述节点类型、画布映射、类别和重试属性。平台 MCP 的 `reachai_workflow_node_types` 与页面任务中的 `workflowAuthoring.nodeTypes` 还提供节点开放标志和 `enabledVariants`。按当前授权通道读取，结合[调用渠道与交互限制](workflow.md#等待用户与恢复)验证实际图，不从枚举名称推断可发布性。

页面助手冒烟测试由持有平台会话和项目 `workflow:debug` 权限的用户发起。业务页面的可信客户端将有效 Embed 令牌放在 `X-ReachAI-Embed-Token` 请求头，并在请求体的 `runtimeContext.embedSessionId` 指定该页面会话；令牌不得放入 AI 对话、Workflow 输入、日志或 Artifact。Control 核对令牌、会话与 Workflow 项目后，通过签名内部请求传递身份。页面动作尚无隔离沙箱：`dryRun` 缺省或为 `true` 时不会执行；明确设为 `false` 后会触发真实页面动作，每个动作都需业务页面用户确认。当前仅支持页面动作及安全的流程节点，包含 TOOL、HTTP_REQUEST 等外部执行节点的图会在执行前拒绝。源码和隔离测试不等于已部署或已通过业务验收，状态见 [status](status.md)。

## Agent API

项目能力随新版本固定。项目凭证可以准备草稿，包含真实写入选择时须转到控制台核对后发布。初次供给或复用助手时检查 `businessScopeStatus`。若为 `EMPTY`，助手已创建，但没有固定本项目的业务工具。缺少授权快照也按空范围处理。先在「内部应用工具」中[授权本系统助手](admin/accounts-and-roles.md#独立资源与应用受众)，按需审核页面动作，再到 Agent 能力管理按当前目录重新选择，保存并发布。重复供给不会刷新已发布范围。具体见[项目能力范围与加载](agent.md#项目能力范围与加载)。

项目 manifest 提供 Agent 创建、上下文、身份更新、配置草稿、发布和绑定入口。身份更新不顺带修改运行配置；上下文返回同一快照的 `mutableBase` 与 `baseRevision`，配置保存、发布和 Skill attach/detach 必须携带该修订，已有 DRAFT 时还须带其版本 ID。冲突后重新阅读并审阅修改，不能自动刷新修订重放旧请求。写结果返回下一次操作所需的 `baseRevision`；超时或结果未确认时先回读状态。

上述配置命令由 Control 验证项目 Key 后，以独立的 `PROJECT_CREDENTIAL` 签名通道转给 Runtime，校验真实项目归属和修订；原始 Key 不转发，`requestedBy` 不能指定发布审计身份。个人平台会话仍使用自己的签名入口。Agent 创建分步写入身份、配置和发布，后一步失败不代表前一步回滚。

项目页面副驾驶供给复用同一实现：控制台按原有 `PLATFORM_WRITE` 项目权限，AI Coding 按已验证的项目 Key，分别走各自签名通道。已有 ACTIVE 配置则复用；只有尚无配置时才创建并发布默认配置，已有未发布草稿时返回冲突，不能自动覆盖或激活人工草稿。保存与发布分步完成，超时或发布失败后先回读当前状态，不自动重发。

新建 Agent 固定在真实项目中，默认 STANDARD。可绑定的 Skill 只来自可见 PUBLISHED 精确版本，默认 `scriptPolicy=DENY`；添加与移除绑定不跳过平台治理，也不删除 Skill 包。

通用 Workflow-as-Tool attach 由 Control 验证项目 Key 后按原始请求字节签名，Runtime 只接收项目凭证身份，并重新校验 Workflow 与 Agent 的真实项目归属；调用方的 `publishedBy` 不决定审计身份。客户端先供给或创建 Agent，再读取其 context，并在绑定请求中提交明确的 `agentId` 或 `agentKeySlug` 及该 Agent 的 `baseRevision`。Runtime 在同一 Agent 行锁内比较修订，再从 ACTIVE 配置生成绑定版本并保留人工草稿；人工草稿或线上配置发生变化时返回 `409 AGENT_DRAFT_CHANGED`。冲突后先重新读取并审阅，成功后也须回读，不自动刷新修订重放旧请求。

## Managed Executor

Runtime 管理任务排队、租约、审批、取消、Artifact 和事件。Control 负责产品任务投影和用户权限。托管 Worker 支持 Codex app-server 和 OpenCode JSON 事件流。Docker 和 Kubernetes 使用固定的 Worker 镜像，OpenSandbox 可为单个任务加载独立的执行器版本，见[执行器版本与托管任务](operations.md#执行器版本与托管任务)。AI Coding 托管入口仍只支持 Codex。

仅交互式 `CODEX` 在等待命令执行或文件变更审批时暂停执行计时。无论从哪个入口决定，均以原任务的审批截止时间为准。重新配对不续期。例如，10 分钟的执行时限已用 8 分钟，即使等待审批 20 分钟，仍有约 2 分钟可用。

单次审批默认等待 30 分钟，创建托管执行时可用 `approvalTimeoutSeconds` 指定 30 至 1800 秒。同一任务累计最多等待 2 小时，单次期限受剩余等待时间限制。拒绝、过期、任务取消或租约失效时，待批操作不会获准执行。

执行配置必须明确 Profile、网络、凭据 Broker、资源、时限与留存；无人值守环境不继承用户电脑或平台主密钥。部署与攻击测试按[运维](operations.md)完成。目标环境的验收条件见[当前边界](status.md)。

平台分发的 onboarding、Workflow 与 Agent Skill 包是可执行交付物，按[版本规则](agent.md#内置包与来源)维护，不能当作普通说明文档随意改字节。
