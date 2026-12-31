# 公共路由

## 路由规则

Control 是浏览器、业务系统和开放协议的公共边界。浏览器不直连 Runtime / Capability / Document，也不直接访问 `/internal/**`。受保护的 Knowledge / Model 管理请求先通过 Control，再进入对应 owner。

公共入口按凭证域分别认证，不能靠路径、请求 metadata 或转发字段冒充调用方。运行中的兼容入口由路由检查器约束；新消费者只使用当前规范路径，不增加另一套维护 API。

页面动作效应审核使用 `/api/registry/projects/{projectCode}/page-workbench/pages/{pageKey}/actions/{actionKey}/effect-review`；预览、批准和撤销均要求受验平台会话以及该项目的 `workflow:publish`、`embed:manage` 权限。批准需提交预览得到的目录摘要和当前审核版本，并由管理员声明实现版本、业务目标及与输入字段一一对应的可读名称；撤销需提交已批准记录的 ID、版本与摘要，并发变化返回 409。审核是业务方对宿主实现的责任声明，不证明浏览器代码实际行为。

Model 服务除健康探针外均验证服务间 HMAC，管理入口仅接受 Control，执行入口接受 Control / Runtime / Knowledge 的对应请求；浏览器只能经 Control 的会话与权限检查进入。签名包含原始路径、查询参数和精确 body，nonce 持久化到 Model 自有的 `model_internal_auth_nonce` 表。该表已纳入[数据库基线](../../sql/README.md#新环境)。

嵌入对话的同步消息与交互提交遇到已分类的规划失败时，通过 `data.metadata.code` 返回受控原因码。用量达到上限返回 422，规划响应或展示无效、生成最终答复时再次请求工具返回 502，规划连接不可用返回 503，规划超时返回 504。已建立的流式请求以终止事件为准。失败可能发生在业务调用之后，客户端应先核对业务回执，避免自动重放整轮。

| 业务入口 | 公共路径 | Owner | 凭证 |
| --- | --- | --- | --- |
| 审批卡片配对 | `POST /api/me/ai-connections/{id}/review-session` 签发，`DELETE` 断开 | Control | 原交互登录与本人连接，Cookie 请求保留 CSRF 验证。一次性码只展示给本人 |
| 对话内本人审批 | `/api/ai-review` 下均为 POST。配对用 `/exchange`，平台申请用 `/preview`、`/approve`、`/reject`，托管命令用 `/managed/preview`、`/managed/approve`、`/managed/reject` | Control | 仅配置的隔离来源，配对使用 Authorization 的 Pair，预览和决定使用 Review。每次校验连接、本人、登录会话与期限。拒绝 Cookie、平台 AI 凭据和普通 Bearer，禁止在 URL 和工具参数中传递秘密。详见[审批卡片](../protocols.md#对话审批卡片) |
| 嵌入对话办理 | `/api/embed/chat/sessions/{sessionId}/business-writes` 下的 `GET /options`、根路径 `POST`、`GET /{id}`、`POST /{id}/actions` | Control | 受验嵌入令牌、有效业务登录、同一人员及会话。目标写授权须覆盖项目入口或获准宿主。独立宿主须另有写入范围。只允许本人操作，不接受审批人或用户身份覆盖 |
| 个人工作 | `GET /api/me/work/summary`、`GET /api/me/work/items`、`GET /api/me/work/items/{id}`、`POST /api/me/work/read-state` | Control | 交互登录，每次重验来源权限。项目、会话、步骤只缩小结果，已读仅针对本人的指定汇报版本，不执行审批 |
| 个人简报 | `GET /api/me/work/brief`、`GET /api/me/work/brief/models`、`POST /api/me/work/brief/generate` | Control | 交互登录，以当前可见工作计算。仅主动整理时使用本人获授 `MODEL / USE` 的公共模型，发送四个计数和预设建议。调用后复核个人工作范围 |
| 汇报设置 | `GET /api/me/work/report-preferences`、`PUT /api/me/work/report-preferences` | Control | 交互登录，读写当前账号的站内提醒偏好，写入校验版本。项目筛选只缩小范围，不授予权限 |
| 个人对话 | `GET /api/me/conversations`、`GET /api/me/conversations/{id}`、`POST /api/me/conversations/{id}/resume` | Control | 交互登录并验证 `X-ReachAI-Employee-Sessions` 对应的业务身份、绑定和有效会话。续聊需复核助手授权、会话代次与最新修订，查看历史不会发消息 |
| 接入批次接手 | `POST /api/registry/projects/{projectCode}/onboarding-checkpoint/take-over` | Control | 校验项目权限及当前批次，显式变更跟进人，不授予业务或发布权限 |
| 个人应用业务写入 | `GET /api/me/business-writes/options`、`GET/POST /api/me/business-writes`、`GET /api/me/business-writes/{id}`、`POST /api/me/business-writes/{id}/actions` | Control | 仅交互登录。创建只预检，按当前办理单返回的 `nextAction` 和原修订提交动作。不能从个人入口派发宿主单。审批人须同时具备目标系统的员工工具查看和写审批权，禁止自批，按目标裁剪参数与回执 |
| 内部工具授权预览 | `POST /api/registry/projects/{projectCode}/internal-tools/preview` | Control | 项目 `platform:write`。预览操作名称、风险和版本。启用并保存目录操作时需带回确认摘要，来源或授权范围变化后须重新核对。停用无需预览。 |
| 业务系统写授权预览 | `GET/POST /api/registry/projects/{projectCode}/internal-tools/write-preview` | Control | 目标系统管理权。GET 校验候选可见性与目标写声明，仅列出该版本所绑定的连接、操作 ID 和修订。POST 必传 `candidateVersion`、`policy`、`channels`，可选 `condition` 指定数值路径与只读来源。市场来源 `MARKET_API` 只接受固定连接 ID，不允许参数映射。逐项复核授权与契约，返回候选摘要和各来源版本。员工不能覆盖条件。预览不派发 |
| 宿主入口授权 | `GET/POST /api/agents/{agentId}/host-grants`、`POST /api/agents/{agentId}/host-grants/{grantId}/revoke`、`GET /api/registry/projects/{projectCode}/host-grants`、`POST /api/registry/projects/{projectCode}/host-grants/{grantId}/decision` | Control | 应用管理者申请并由宿主管理者确认，按渠道、来源、受众、系统范围和版本执行 |
| 员工入口应用目录 | `GET /api/employee-portal/assistant/apps` | Control | 已验证员工会话，仅显示该入口允许使用的目标。换令牌和调用时复核 |
| 个人应用 | `GET /api/me/apps`、`POST /api/me/apps/{kind}/{id}/run` | Control → Runtime | 平台会话、本人或团队使用授权和当前发布状态。运行只接受消息或工作流输入，返回文本前再次核对实际发布版本与当前账号的使用权 |
| 独立资源授权 | `/api/platform/resource-access/**` | Control | 资源管理权。预览不写库，保存使用修订号，委托连接不能代改。应用的 `GET /{kind}/{id}/inspection?userId=…` 只核对已保存的有效授权，不执行应用或读取业务数据。仅全局平台管理员的交互会话可以查询 `GET /impacts` 与提交 `POST /{kind}/{id}/transfer`。交接校验原负责人、修订号和接任权限 |
| 独立提示词 | `/api/prompts/resources/templates/**` | Control | 按模板稳定 ID 检查创建、编辑和发布动作 |
| 个人文档工作台 | `GET /api/me/documents/status`、`POST /api/me/documents/commands` | Control → Document | 登录用户自己的平台空间 |
| 个人文档通用对话 | `POST /api/me/documents/execute` | Control → Document、Runtime | 登录用户自己的草稿，校验归属和版本。只转发 message、workspace 和可选 sessionId，不接受模型或权限配置 |
| 业务系统文档工作台 | `POST /api/embed/chat/sessions/{sessionId}/documents/commands` | Control → Document | 嵌入令牌及匹配的活动会话，限当前租户、用户和项目 |
| 沙箱环境选择 | `GET /api/sandbox/options` | Control 从 Runtime 概览提取环境、已安装的组件 ID、支持语言、匹配规则和可用状态 | 平台登录会话及平台、Agent、Workflow 或 Skill 对应读取权限。指定环境、批准脚本、授权自主编程分别判断，响应不含 Worker 地址、操作人或任务历史 |
| 沙箱管理 | `GET /api/sandbox/overview`、`POST /api/sandbox/check`、`POST /api/sandbox/probe-image`、`PUT /api/sandbox/policy`、`POST /api/sandbox/environments`、`DELETE /api/sandbox/environments/{environmentId}` | Control，委托 Runtime | 平台登录会话和全局 `platform:admin`，由服务端确定操作人 |
| 执行器选项 | `GET /api/sandbox/executor-options` | Control 返回提供方、当前版本、可用状态、环境名和原因 | 平台登录会话，提交任务时另行校验项目与用户身份 |
| 执行器版本 | `GET /api/sandbox/executors`、`POST /api/sandbox/executors`、`POST /api/sandbox/executors/import` | Control 转交 Runtime 管理可信单文件版本。导入请求使用 `application/octet-stream`，版本变更核对修订号 | 平台登录会话和全局 `platform:admin` |
| 沙箱离线镜像导入 | `GET /api/sandbox/image-import`、`POST /api/sandbox/image-import` | Control 查询导入配置或将单镜像 tar 流式导入预设仓库，返回带摘要的引用 | 平台登录会话和全局 `platform:admin`，默认关闭，导入后需另行检测 |
| 平台登录与账号 | `/api/platform/**`、`/WW_verify_*.txt` | Control | 平台会话 / 管理权限；`/api/platform/auth/login`、`/api/platform/auth/sso/**` 与 `/api/platform/auth/im-sso/**` 为带 `state`/防重放保护的公开登录入口，`/WW_verify_*.txt` 仅响应管理员已配置的企业微信可信域名校验文本 |
| SDK 接入令牌 | `POST /api/platform/registry-enrollments` | Control，委托 Capability | 平台会话与项目写权限。签发和首次注册见 [SDK 接入协议](sdk-protocol.md#生命周期和来源) |
| 项目、SDK 与来源 | `/api/registry/**`、`/api/scan-projects/**`、`/api/capability-review/**` | Capability，Control 编排 | 项目签名或平台会话，按精确路由区分。删除预检和执行均由 Control 核对依赖，只有通过检查才向 Capability 签发移除命令 |
| 项目业务资源 | `GET /api/registry/projects/{projectCode}/business-resources`、`POST /api/registry/projects/{projectCode}/business-resources/modules`、`PUT /api/registry/projects/{projectCode}/business-resources/modules/{moduleKey}`、`PUT /api/registry/projects/{projectCode}/business-resources/assignments`、`POST /api/registry/projects/{projectCode}/business-resources/module-suggestions/confirm` | Control 校验项目并汇总，页面归属写入 Control，正式模块和能力归属经内部接口写入 Capability。每批最多 100 项，页面和能力分批 | 平台会话和该项目的 `platform:read`，修改还需 `platform:write` |
| 项目业务语义 | `GET /api/registry/projects/{projectCode}/semantics`、`GET/PUT /api/registry/projects/{projectCode}/semantics/cards`、`PUT /api/registry/projects/{projectCode}/semantics/glossary`、`POST /api/registry/projects/{projectCode}/semantics/disputes/{disputeId}/resolve` | Control 经[业务语义内部接口](internal-apis.md#项目业务语义)访问 Capability。查卡片时可传 `projection=directory` 读取精简目录，可重复传 `qualifiedName`，或传 `module=project-module:<moduleKey>` 筛选主归属与引用，`project-module:unclassified` 筛选未归类。普通模块参数仍按原业务语义板块处理 | 平台会话与该项目的 `platform:read` 或 `platform:write`，裁决和人工锁仅允许控制台维护 |
| 项目 AI 改造记录 | `GET /api/registry/projects/{projectCode}/retrofit-records`、`GET/PATCH /api/registry/projects/{projectCode}/retrofit-records/{recordCode}`、`POST /api/registry/projects/{projectCode}/retrofit-records/sdk-sync` | Control（实时对账经 Capability 与 MCP 发布） | 平台会话与所属项目的 `platform:read` / `platform:write` 权限 |
| 项目接入检查点与开放确认 | `GET /api/registry/projects/{projectCode}/onboarding-checkpoint`、`PUT /api/registry/projects/{projectCode}/onboarding-checkpoint/module-selection`、`POST /api/registry/projects/{projectCode}/onboarding-checkpoint/risk-decisions`、`POST /api/registry/projects/{projectCode}/onboarding-checkpoint/open` | Control（页面目录与员工 MCP 开放编排） | 平台会话与所属项目的 `platform:read` / `platform:write` 权限。GET 默认实时核验，`view=workbench` 在等待发布时返回清单摘要，可传 `knownRevision` 检查变化。`view=exclusions` 按 `revision` 和从 1 开始的 `page` 读取排除操作，每页 50 项。摘要不能作为发布凭据 |
| 代码 Agent 草稿登记 | `POST /api/registry/projects/{projectCode}/agents/sync` | Control 验证项目与资源，Runtime 登记 | 项目精确正文签名 |
| 代码 Agent 待完成登记 | `GET /api/agents/sdk-registration-attempts?projectId=…&projectCode=…` | Control 返回待完成或失败的修订，并核对模型当前授权 | 平台会话须具备所属项目的 `agent:read` 和 `platform:read` |
| Java Workflow 草稿登记 | `POST /api/registry/projects/{projectCode}/agent-graphs/sync` | Runtime 校验代码来源与修订 | 项目精确正文签名 |
| JVM Workflow 运行记录 | `POST /api/registry/projects/{projectCode}/workflow-run-events` | Runtime 保存宿主上报的运行与节点状态 | 项目精确正文签名 |
| 业务方法与 API | `/api/business-methods/**`、`/api/apis/**`、`/api/business-capabilities/**` | Capability / Runtime | 平台权限、项目范围与调用 ACL |
| 独立应用的可选业务系统 | `GET /api/agents/business-systems?kind=…&id=…` | Control 按已保存应用列出已授权的来源 | 需要对应的 Agent 或 Workflow 读取权限与该资源的查看权 |
| Agent 业务能力目录 | `POST /api/agents/business-catalog` | Control 汇总已对员工开放的接口、页面和动作，只读且禁止缓存 | 独立应用须验证资源查看权与目标系统的内部授权。项目助手需要所属项目 `agent:read`，查看流程引用另需项目 `workflow:read`，预览员工另需项目 `agent:debug` 和全局 `identity:business-user:read` |
| Agent 配置 | `/api/agents/**` | Control 核对项目与业务目录，Runtime 管理配置版本 | 平台会话与项目授权。项目能力发布须核对服务端返回的 `businessReview`，提交相同的 `businessDigest`，目录变化时重新核对 |
| 代码 Agent 接入状态 | `GET /api/agents/{agentId}/sdk-readiness` | Control 聚合 Runtime 的代码依赖、Capability 的接纳进度和项目模型授权 | 平台会话须同时具备所属项目的 `agent:read`、`workflow:read`、`platform:read` |
| Agent 执行 | `/api/runtime/agents/execute/**` | Runtime | 当前入口的可信执行身份 |
| Workflow 与 Studio | `/api/workflows/**` | Runtime | 平台会话；AI Coding 子资源使用项目 Key |
| 运行与交互 | `/api/runops/**`（含 `GET /api/runops/overview` 运营概览全量窗口聚合、`/api/runops/workflow-executions/{executionId}/**` 步级检查点、时间旅行状态修补/分叉、断点续跑、OTLP Span 与人工评估反馈）、`/api/traces/**`、`/api/runtime/interactions/**` | Runtime；对话与控制台代理签名由 Control 编排 | 平台会话与项目资源授权 |
| 流程改进 | `GET /api/flow-evolution/overview`、`POST /api/flow-evolution/crystallize`、`PUT /api/flow-evolution/projects/{projectCode}/auto-draft` | Control → Runtime | 平台会话与项目 `agent:read` 核对统计范围。起草还需 `agent:write` 和 `workflow:write`，提交项目、助手、时间窗、能力链和 `evidenceId` 供服务端复核。提炼结果只保存草稿。项目策略与总览统一使用 `autoDraftReadonlyFlows`，调整策略需 `agent:publish` 和 `workflow:publish`。仅允许高频只读单步请求自动起草 |
| 改进草稿 | `POST /api/flow-evolution/sop/{preview,analyze,apply,effects}` | Control → Runtime、Model | 核对项目的 `agent:read` 和 `workflow:read`。分析另核对模型读取和使用范围。保存需 `workflow:write`、明确确认、预览标识和草稿修订匹配。不能发布 |
| 企业执行经验 | `GET /api/flow-evolution/experience`、`POST /api/flow-evolution/experience/propose`、`POST /api/flow-evolution/experience/{id}/review` | Control → Runtime | 查询限项目 `agent:read`，提议还需 `agent:write`，启用或撤销还需 `agent:publish`。审核要求项目、记录 ID 和当前修订匹配，操作者来自平台会话 |
| 改进评测 | `GET /api/runtime/evals/v2/{datasets,experiments}`、`POST /api/runtime/evals/v2/{datasets,experiments}` | Control → Runtime | Control 按目标类型和项目核对评测权限，工作流还需 `workflow:read`。创建实验携带 `workflowDraftRevision`，新流程单独验证草稿，已有流程对比来源版本。服务端固定待发布图的能力契约和修订。有审批时服务端启用隔离演练。用例提供 `input.params`、`metadata.rehearsal.toolOutputs`、`expected.success=true`、`expected.answerEquals` 和 `expected.rehearsal` 下的 `toolInputs`、`rejectAnswers`。工具和拒绝答复分别按工具节点和审批节点 ID 填写。演练计划和通过状态由服务端生成。发布时重新核对当前基线、修订、契约与最新评测结果，详见[流程改进](../manager/evolution.md#评测发布与观察) |
| 评测与自动化 | `/api/runtime/evals/**`（支持 `AGENT` 与 `WORKFLOW` 目标、`LLM_JUDGE` 裁判套件及 `POST /api/runtime/evals/v2/datasets/{datasetId}/versions/from-feedback` 执行反馈一键沉淀评测集版本）、`/api/automations/**`（含分页、预览、`:review`、`:rotate-webhook-secret`） | Control → Runtime | 读取、维护与操作权限分开校验项目范围。预览需要维护权限，核对需要操作权限 |
| 自动化入站 Webhook | `POST /api/v1/webhooks/automations/{automationKey}` | Control → Runtime | 独立协议入口；由自动化固定版本校验 Bearer Token（`Authorization: Bearer` / `X-Webhook-Secret`）或 HMAC-SHA256（`X-ReachAI-Signature` + `X-ReachAI-Timestamp` ±300s 防重放），必须提供 `X-Delivery-Id` 或 `X-Idempotency-Key`。HMAC 覆盖秒时间戳、投递编号和原始正文，三段以英文句点相连。同一事件重发应保持投递编号与正文不变 |
| 外部 IM 审批回调 Webhook | `POST /api/v1/webhooks/approvals/{interactionId}` | Control → Runtime | 独立协议入口；由 Runtime 按该审批会话加密存储的回调密钥校验时间戳 HMAC-SHA256 签名（`X-ReachAI-Timestamp` ±300s + `X-ReachAI-Signature: sha256=...`），兼容飞书交互卡片/钉钉/企业微信/标准 JSON 审批载荷并幂等记录批准或拒绝决定 |
| 知识与模型 | `/api/knowledge/**`、受保护 `/model/**` | Knowledge / Model（经 Control 鉴权与签名转发） | Control 平台会话与资源范围权限，后端均强制服务间 HMAC 与持久化 nonce 防重放 |
| 项目资源调用 | `POST /api/project-resources/{projectCode}/model/generate`、`POST /api/project-resources/{projectCode}/model/capabilities`、`POST /api/project-resources/{projectCode}/model/files`、`POST /api/project-resources/{projectCode}/model/media`、`POST /api/project-resources/{projectCode}/model/chat`、`POST /api/project-resources/{projectCode}/model/chat/stream`、`POST /api/project-resources/{projectCode}/model/embed`、`POST /api/project-resources/{projectCode}/model/rerank`、`POST /api/project-resources/{projectCode}/knowledge/search`、`POST /api/project-resources/{projectCode}/prompts/get`、`POST /api/project-resources/{projectCode}/prompts/render`、`POST /api/project-resources/{projectCode}/store/{put,get,delete,search,namespaces}` | Control → Model / Knowledge / Prompt Registry / ReachStore | 项目精确正文签名、项目 ID，模型与知识库直调须持有别名的 `direct` 授权；Model 按实例类型（`LLM` / `EMBEDDING` / `RERANKER` / `OCR` / `TTS` / `ASR`）与归属复核并支持 `fallbackAliases` 容灾降级，`/model/chat` 支持工具调用、视觉图片与 JSON Schema 校验自愈重试，`/model/chat/stream` 透传实时 SSE，`/knowledge/search` 支持 `queries` 多查询 RRF 融合与 `contextWindowChunks` 相邻段落父上下文扩展，`/prompts/*` 支持按版本或环境标签读取与变量校验渲染，`/store/*` 提供项目隔离跨会话层级实体存储（1–6 级命名空间、≤64 KB JSON、TTL、点路径元数据过滤及可选 `embeddingAlias` 向量混合检索）。[Java 用法](../developer/java-resources.md) |
| 项目实体存储管理 | `POST /api/project-stores/{namespaces,items,search}`、`POST /api/project-stores/items/delete` | Control | 平台会话与所属项目的 `platform:read` / `platform:write` 权限；按项目浏览命名空间树、混合检索键值与清理实体记录 |
| 独立版本化提示词库 | `/api/prompts/**`（含 `POST /api/prompts/{promptKey}/render` 在线变量校验渲染预览） | Control | 平台会话与项目范围权限；管理项目级提示词模板、不可变版本、版本 Diff、在线变量渲染预览与环境标签指针（`production` / `staging` / `canary`） |
| SDK 资源动态授权 | `GET/PUT/DELETE /api/platform/project-resource-grants/{projectCode}` | Control | 平台会话与对应项目的平台读/写权限；动态清单完整覆盖 YAML 并记审计，模型和本地知识库分别授权代码定义和直调 |
| 项目工作流执行与驱动 | `POST /api/project-workflows/{projectCode}/run`、`POST /api/project-workflows/{projectCode}/stream`、`POST /api/project-workflows/{projectCode}/start`、`GET /api/project-workflows/{projectCode}/executions/{executionId}`、`GET /api/project-workflows/{projectCode}/executions/{executionId}/trace`、`POST /api/project-workflows/{projectCode}/executions/query`、`POST /api/project-workflows/{projectCode}/executions/{executionId}/signal`、`POST /api/project-workflows/{projectCode}/executions/{executionId}/cancel`、`GET /api/project-workflows/{projectCode}/executions/{executionId}/checkpoints`、`GET /api/project-workflows/{projectCode}/executions/{executionId}/checkpoints/{checkpointId}`、`POST /api/project-workflows/{projectCode}/executions/{executionId}/state`、`POST /api/project-workflows/{projectCode}/executions/{executionId}/recover`、`POST/GET /api/project-workflows/{projectCode}/executions/{executionId}/feedback`、`POST /api/project-workflows/{projectCode}/executions/{executionId}/spans` | Control → Runtime | 项目精确正文签名；仅执行本项目已发布 Workflow 版本，支持实时 Token SSE、动态断点（`interruptBefore` / `interruptAfter`）、步级检查点与 Time-Travel 状态修补/分叉、崩溃续跑（`recover`）、执行反馈与客户端 OTLP Span 上报、跨实例幂等去重、业务单号查询、签名回调 Webhook、人工审批/交互挂起恢复与硬中断取消 |
| Workflow 对外 API 配置 | `GET/PUT /api/workflows/{workflowId}/external-api`、`GET/POST /api/workflows/{workflowId}/external-api/keys`、`DELETE /api/workflows/{workflowId}/external-api/keys/{keyId}` | Control | 平台会话；读取与列举 Key 需项目范围 `workflow:read`，启停、签发与吊销 Key 需 `workflow:publish`；秘钥仅存 SHA-256 摘要，创建命名 Key 时明文仅展示一次，开启总开关不会生成密钥。同一工作流的签发、启停、吊销与删除按工作流 ID 串行执行，取得锁后核对当前资源权限。删除成功后清除开关和所有 Key，延迟请求不能恢复访问。Runtime 在删除事务中记录回执，Control 每 30 秒拉取一批，补偿响应丢失或清理中断 |
| Workflow 对外 API 执行 | `POST /api/v1/workflows/{workflowId}/files/upload`、`GET /api/v1/workflows/{workflowId}/parameters`、`POST /api/v1/workflows/{workflowId}/run`、`POST /api/v1/workflows/{workflowId}/stream`、`POST /api/v1/workflows/{workflowId}/start`、`GET /api/v1/workflows/{workflowId}/executions/{executionId}`、`GET /api/v1/workflows/{workflowId}/executions/{executionId}/trace`、`POST /api/v1/workflows/{workflowId}/executions/{executionId}/cancel` | Control → Runtime / Knowledge | 路径 `workflowId` + 请求头 `Authorization: Bearer <secret>` 或 `X-Workflow-Secret`（使用命名 API Key，禁止 URL 查询参数）；支持 ≤12MB 临时文件对象存储上传（返回 `reachai-file://` 引用，24h TTL）、参数/Schema 发现、可选 `conversationId` 多轮对话态持久化、OTLP 链路查询、按 Key 隔离的滑动窗口限流（`429` + `Retry-After`）、可选 `versionId`、幂等键与 Webhook 回调，不支持人工交互/审批挂起 |
| 业务数据索引声明、同步与检索 | `/api/knowledge-ingress/**` | Knowledge | 项目精确 body 签名 |
| 主动感知上报 | `/api/activity-ingress/**` | Control | 项目精确 body 签名 |
| 嵌入对话与页面 | `/api/embed/**`、`/embed/**` | Control，执行经 Runtime | 项目换令牌；业务接口使用 Embed 身份 |
| 员工个人页 | `/api/employee-portal/**` | Control | 由已验证业务身份换取的短期员工会话；共享记忆按当前有效关联校验 |
| 本人记忆 | `/api/me/memories/**`、`/api/employee-portal/memories/**`、`/api/embed/memories/**` | Control | 分别使用平台会话、员工个人页会话、Embed 令牌。按[本人记忆操作](#本人记忆操作)管理，入口凭证不可互换 |
| 合规擦除 | `/api/compliance/**` | Control | 单独校验平台权限，涉及其他数据域时见[跨域擦除](../data.md#个人记忆) |
| 查询默认值声明 | `GET/PUT /api/projects/{projectCode}/input-default-policy` | Control 经内部接口访问 Capability | 平台会话与该项目的 `platform:read` 或 `platform:write`，仅管理来源允许项 |
| 本人查询默认值 | `/api/me/memories/input-defaults`、`/api/employee-portal/memories/input-defaults`、`/api/embed/memories/input-defaults` | Control | 各入口原有本人凭证。GET 列出设置与可选项，PUT 保存本人值，DELETE 在路径末加记录 ID 并提供修订。只在能验证当前业务身份与来源授权的入口提供可选项 |
| 平台用户 AI 连接 | `/api/me/ai-connections/**`、`/api/me/ai-approvals/**`、`/api/me/ai-access/**`、`/mcp/platform` | Control，资源查询经 owner 服务 | 管理端会话管理连接并审核本人请求；独立平台用户 AI 密钥调用 MCP |
| 项目 AI Coding | `/api/ai-coding/projects/**` | Control，委托 owning service | `X-ReachAI-AiCoding-Key` |
| AI Coding 任务 | `/api/ai-coding-console/**`、`/mcp/platform` | Control | 控制台验证平台会话与项目权限，任务领取使用平台 MCP。领取后绑定当前平台连接，见 [AI Coding](../ai-coding.md#入口和身份) |
| API 市场 | `/api/api-market/**` | Control → Capability / Runtime | 应用列表、连接清单与保存需要全局平台写权限和登录会话。连接选项只接受具体应用类型和 ID。项目 Agent 按实际归属检查项目编辑权，独立应用按资源编辑权过滤。授权范围见[市场连接](../developer/openapi-import.md#给应用挂载市场-api) |
| 内部工具授权对象 | `GET /api/registry/projects/{projectCode}/internal-tools/applications` | Control | 项目 `platform:write`，按可见范围列出项目智能体和独立应用，登记授权时复核对象 |
| 内部工具 | `/api/registry/projects/{projectCode}/internal-tools` | Control | 按系统授权内部应用使用操作，员工 ACL 仍生效，两个 MCP 渠道另行发布。保存写授权必须核验候选摘要。缺少摘要的授权不生效，须重新核对候选后授权 |
| Skill | `/api/skills/**`、`/api/ai-assist/skills/**` | Control / Capability | 控制台目录、在线创建（`POST /api/skills/author`）、编辑元信息（`PATCH /api/skills/{id}`）、编辑包内文件发新版（`POST /api/skills/{id}/versions/{vid}/edit`）、一键审核发布、活跃 Agent 绑定查询与整包 ZIP 下载（`GET /api/skills/{id}/versions/{vid}/package`）使用平台会话；`/api/ai-assist/skills/**` 为内置 AI Coding Skill 公开读取入口 |
| 插件中心 | `/api/plugins`、`/api/plugins/**` | Control | 平台会话。持有 `platform:read`、`agent:read` 或 `workflow:read` 可查看已启用插件的目录摘要。读取扩展原文、签名市场目录及按修订运行已启用的插件页面（`POST /api/plugins/{id}/pages/{key}/run`）需要全局 `platform:read` 或全局 `platform:admin`。全局 `platform:admin` 可查看停用项、预检、安装、变更状态及试运行。市场预览和安装只接收标识和摘要，安装另核对当前修订。导入资产仍走原模块权限检查 |
| 插件开发与企业发布 | `/api/plugins/studio/**` | Control | 平台会话。全局 `platform:read` 可通过 `POST /check` 校验草稿，通过 `GET /releases` 和带修订的详情接口读取企业已发布版本与本人提交。调试 `POST /test` 和提交 `POST /submit` 还需全局 `platform:write`，校验原文件及摘要，调试另需代码确认。全局 `platform:admin` 可执行上述操作、读取所有提交及通过 `POST /releases/{id}/{version}/review` 按修订和摘要审核或下架。发布不修改安装状态 |
| SDK 制品 | `GET /api/ai-assist/artifacts/manifest`、`GET /api/ai-assist/artifacts/**` | Control | 公开分发元数据与制品，可在首次注册前读取，不含项目凭据 |
| AI 使用情况 | `/api/mcp/usage/**` | Control | 管理端通过 `GET /api/mcp/usage/query` 查询用量。平台 MCP 在服务内部调用 `report`，按调用者身份和请求范围检查权限。员工明细、采集、证据及审计导出需要 `mcp-hub:read`，查看费用、决策路径及纳入对话运行记录需要 `runops:read`，范围选项接受任一权限，按人员分组的费用明细需要同时具备两项权限。导出登录记录还需全局 `platform:read` 且选择全部系统。修改采集和管理建议另需同项目的写审批或员工连接管理权限。 |
| 员工写操作审批 | `/api/mcp/write-approvals`、`/api/mcp/write-approvals/**` | Control | 列表和详情需要项目的 `mcp-hub:read`。审批、驳回与待办角标 `pendingCount` 还要求同项目的 `mcp-hub:write-approval:manage`。 |
| 员工工具集接入进度 | `GET /api/mcp/employee-access/by-project?projectCode=…` | Control | 管理端会话和所选项目的 `mcp-hub:read`，只返回该项目绑定的员工工具集及可见性统计 |
| MCP | `/api/mcp/**`、`/mcp/**` | Control，执行经 Runtime | 管理端会话、客户端凭证或员工连接 |
| A2A | `/api/a2a-hub/**`、`/.well-known/agent-card.json`、`/a2a/v1/**` | Control，执行经 Runtime | 平台权限或 A2A Principal |
| 内部接口 | `/internal/control/**`、`/internal/runtime/**`、`/internal/capability/**`、`/internal/knowledge/**`、`/internal/model/**` | 各服务 | 服务间签名与可信执行信封，浏览器禁用 |

项目接入任务通过平台 MCP 绑定连接。领取码由控制台 `POST /api/ai-coding-console/tasks/{taskId}/claim-codes` 签发。

`POST /api/embed/token/exchange` 的已签名请求正文可携带顶层 `sdkInstanceId` 和 `sdkLanguage`。业务后端从当前注册实例取得这两个字段，禁止透传浏览器参数。Control 核验项目签名、正文和换票策略后，用项目、语言和实例标识的摘要关联本系统助手的新会话。该摘要仅用于核对接入证据，不改变身份或权限。换票未提供实例来源时仍可对话，但无法满足[实例级接入验收](../ai-coding.md#任务协议)。

`/api/embed/chat/sessions/{sessionId}/files` 支持 GET 列表与 POST 上传（multipart 的 `file` 字段），追加 `/{fileId}` 后支持 GET 附件下载与 DELETE 删除。POST `/{fileId}/share` 接收 `recipientId`。GET `/{box}` 列表、POST `/{box}/{fileId}/receive` 接收、DELETE `/{box}/{fileId}` 忽略，`box` 取 `inbox` 或 `reports`。每次校验 Embed Token、活动会话与上下文代次。普通消息和流式消息可传 `officeFileIds`，省略时不启用工作区，空数组表示只生成产物。客户端无权指定文件归属、路径或代次。详见[办公文件](../agent.md#办公文件)。

`POST /api/embed/chat/sessions/{sessionId}/context/clear` 使用当前 Embed Token 清除已验证会话的 Runtime 上下文；它保留 Embed 会话及审计记录，并透传 Runtime 的冲突等失败状态。

Agent 调试、嵌入对话消息和交互提交的 JSON 与流式请求可在请求体顶层声明 `a2uiVersion` 为字符串 `"1.0"`。仅已验证的控制台和 Embed 会话可协商，Control 将版本写到内部签名信封顶层，`body` 与 `metadata` 中的同名字段不能授权。旧客户端沿用原回复。非阻塞的 `AGENT_DISPLAY` 仅展示，`metadata.code=AGENT_INPUT_REQUIRED` 表示等待输入。二者均通过 `uiRequest.extension.a2ui.messages` 传递标准消息。

在新消息的顶层可带 `a2uiCapabilities`。`catalogs` 最多 8 项，须包含 `https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json`。额外声明 `urn:reachai:result-view:1` 时可带 `components`，最多 32 个宿主已注册的点分名称。未知目录不加载，不赋予业务权限。不声明时保持原有 1.0 客户端语义。

同时声明 Basic Catalog 和 `urn:reachai:typed-input:1` 时，Control 将已协商的输入能力写入内部签名信封。只读补参卡片可在 `uiRequest.extension.typedInput` 返回 `version="1.0"` 和 `fields`。这些提示用于渲染[日期、选项和条件字段](../agent.md#补齐只读查询参数)，不改变提交路由或授权。选项使用仅对当前交互有效的引用。已知参数、候选映射和目标版本由服务器保存。恢复待填卡片时继续使用原有绑定。客户端不得以自报控件、业务值或文件路径替换绑定。

`extension.a2ui.messages` 保留完整快照。续查成功可同时返回 `extension.surfaceDelta`，包含 `surfaceId`、`baseRevision`、`revision` 和标准消息数组 `messages`。本轮从版本 1 更新至 2，界面沿用待办的 ID，结果消息拥有独立交互 ID。仅对本会话匹配版本应用更新，重复帧去重，缺失前序时使用快照。取消在 `metadata.surfaceDelta` 中携带 `deleteSurface`。普通选择事件名支持 `submit` 及原按钮声明的 `select` 加大写字母开头的名称。后者仅允许绑定已有候选，外层动作仍为 `submit`。

现有 [Workflow 交互](../workflow.md#等待用户与恢复)可在原 `uiRequest` 上附带 `extension.a2ui.messages`，旧客户端可忽略。原交互 ID、类型、动作和 `values` 契约不变。客户端将操作映射回原表单字段或单选值，沿用 Workflow 提交与恢复。经 Agent 返回的 Workflow 卡片也遵循版本协商与项目开关，未开放时只传原有交互。续办时若配置了项目清单但无法从已验证身份确认项目，保留原表单。独立 Workflow 调试沿用原流程。普通 Agent 的补参提交使用下述 `values.a2ui` 格式。

Control 默认开启普通 Agent 新卡片，可设置 `eaf.a2ui.enabled=false` 暂停创建。要按项目逐步开放，在 Runtime 设置 `eaf.a2ui.project-codes`，用逗号分隔项目编码，留空表示不限制。调试和 Embed 都按 Runtime 解析出的目标 Agent 所属项目判断，调用方自报的项目编码无效。关闭或缩小范围后，原有待填卡片仍可在有效期内按原身份和版本回查、提交或取消。

嵌入端沿用 `POST /api/embed/chat/sessions/{sessionId}/interactions/{interactionId}/submit` 或其 `/stream` 路由。两种入口都要求显式提交卡片上的 `action`。动作缺失或空白时返回 HTTP 400，交互保持等待。本人审批须明确选择 `confirm` 或 `reject`，仅填写 `values` 不代表同意。

新输入的 ID 使用 `aui_` 前缀，提交 `action=submit` 时将标准 `action` 消息放在 `values.a2ui`，取消可传 `action=cancel` 与空 `values`。调试端将同样的动作和字段放入 `uiSubmit`。提交时继续声明版本，并为同一次尝试保留 `idempotencyKey`。`AGENT_INPUT_INVALID` 表示本次输入校验未通过，可修改后再提交。响应丢失后，原身份可在同一会话代次内用原键和内容重试。完成后只取回原回执，不再运行或写入重复消息。内容不匹配返回冲突。清空上下文后拒绝旧交互。已知查询失败在 JSON 入口返回 HTTP 422，在流式入口返回 `error`。结果不确定时请先核对业务记录。

`GET /api/embed/chat/sessions/{sessionId}/history` 使用当前页面的 Embed Token 读取同一会话的可见消息。消息列表仅返回角色、文本、事件 ID 和时间。`limit` 限制为 1–100，`beforeId` 和 `nextBeforeId` 用于向前分页，续页必须携带首响应的 `expectedEpoch`，代次变化时返回 409 并丢弃整次恢复。消息 ID、下一页游标和 `epoch` 以十进制字符串返回。清除上下文后，旧消息和清除前任务的迟到结果不再显示。清除结果不确定时暂时拒绝读取和新消息，重新清除成功后恢复。为避免恢复过去已清除的内容，首次启用历史读取前的遗留审计记录不进入可见历史。

首屏请求可加 `?a2uiVersion=1.0`。仅当最近一轮的 `AGENT_INPUT` 经 [Runtime 回查](internal-apis.md)仍在等待，且回查后会话、代次和提交次数一致时，响应顶层另带 `pendingUiRequest`。历史审计载荷、已结束表单和旧审批不会恢复成可操作按钮。

首屏恢复或申请页面迁移票据时，若 Runtime 明确确认输入在认领前已过期，Control 复核同一会话、上下文代次、轮次、交互 ID 和提交次数后，才结束该等待。迁移前也会检查被新消息遮住的旧等待，单次请求最多回查四条，每次重新核验身份和空闲条件。回查失败、找不到记录或已认领后超时均不会自动解除等待。

普通手动页面切换可用 `POST /api/embed/chat/sessions/{sessionId}/page-transfers` 在空闲的当前页面签发一次性短期迁移票据；目标页面使用新的 Embed Token 调用同路径下 `POST /claim`，提交 `transferTicket`、`bridgeActions` 和 `sdkVersion`。服务端校验业务身份、同源、目标页面目录和路径，并在事务内消费票据及更新页面绑定；同一目标实例重试是幂等的。会话正在执行、等待或结果不确定，以及签发后有新对话或清空时，迁移将被拒绝。旧会话没有可验证的运行跟踪时，须重新创建会话或成功清空上下文后才能使用该能力。票据是短期敏感值，宿主不应记录或跨标签共享。

### 嵌入对话选项

`GET /api/embed/chat/options` 只从已验证的 Embed 令牌确定助手和账号，无需先创建会话。响应禁止缓存。成功时 `data` 包含 `personalMemoryEnabled`、`modelSelectionMode`、`defaultModelInstanceId` 和 `models`。每个候选只返回 `id` 和 `name`。固定模式返回空列表。默认模型不可用时，可选模式的默认值可为空。

同步和流式新消息可在顶层传 `modelInstanceId`。省略时使用发布版默认值。客户端不能修改策略或候选范围。Runtime 根据当前授权复核，拒绝时返回 `AGENT_MODEL_UNAVAILABLE`，应刷新选项，由用户决定下一步，不自动重发。交互提交不接受替换模型。

### 本人记忆操作

在上表对应的本人记忆前缀下使用以下相对路径。所有者取自当前已验证会话，客户端不提交所有者标识。

- `GET /preferences` 返回账号、身份域、开关及有效待确认项。`PUT /preferences` 提交完整的布尔值 `readEnabled`、`writeEnabled`、`sharingEnabled`。保存时有任一关闭会取消待确认项。
- `POST /proposals/{id}` 提交 `{"confirm":true}` 确认原变更，或用 `false` 拒绝。不得附带替换内容。发生冲突时刷新待确认项和原记录。
- 平台个人空间和员工个人页的 `GET /tree` 返回分组来源 `origin`。`DEFAULT` 和 `PINNED` 是系统分组，后者所在项目由本人主动添加。`USER` 是自建或用户编辑过的分组。列表参数 `scope=project` 汇总当前账号有权访问的项目，`project:<编码>` 选择具体项目。此汇总仅用于本人管理列表，不改变助手检索范围。
- 这两个入口新增记忆时，可传已有的 `groupId`，也可用 `projectCode`（省略时为个人层）和可选的 `defaultGroupKind` 指定默认分组。`defaultGroupKind` 取 `PREFERENCE` 或 `NOTE`，与 `groupId` 互斥。记录本身的 `type` 决定使用方式。
- 对支持编辑的入口，更新正文带 `expectedRevision`，删除时通过同名查询参数传回记录版本。跨层移动必须提供版本。嵌入面板不提供通用文本编辑接口。
- 先 `GET /erase-preview` 核对账号、域、记录总数（含查询默认值）、默认值数和分组数，再 `POST /erase-all` 提交 `confirmation="ERASE_ALL_PERSONAL_MEMORIES"` 和预览的 `revision` 作为 `expectedRevision`。预览过期或范围变化时重新核对。仅处理当前账号，不随关联清空其他账号。

员工个人记忆关联由 `/api/employee-portal/memory-identities` 下的一次性码签发、确认及解除接口处理，确认需要两个独立的有效员工会话。管理员可通过 `/api/platform/personal-memory-identity-links` 代办关联或解除，须拥有全局业务用户管理权限并记录核验依据。仅在有效关联且双方允许共享时开放个人层记忆。

员工个人页工作流应用由 `/api/employee-portal/workflows`（列表）及 `/api/employee-portal/workflows/{workflowId}/{parameters,run,files/upload}` 提供；服务端校验当前员工会话，并仅放行员工有权接入的业务系统中已开启对外应用且存在已发布 `ACTIVE` 版本的工作流，单员工限流并记录审计，执行经 Control 签名转发至 Runtime，文件上传经 Knowledge 对象存储返回 `reachai-file://` 引用。

精确路径、方法、代理与授权由 `check-physical-service-route-contracts.mjs`、`check-frontend-public-api-routes.mjs`、`check-internal-api-contracts.mjs` 以及 Control 路由策略验证。详细服务间清单见[内部 API](internal-apis.md)，凭证语义见[安全](../security.md)。

## 企业目录同步

平台管理入口 `/api/platform/personnel/**` 要求全局 `platform:admin`。人员详情的权限检查与平台会话共用实际授权计算。项目成员入口 `/api/platform/project-members` 返回可管理项目，`GET /detail` 和 `POST /change` 在该前缀下对项目编码执行 `project:member:manage` 校验，写入时同时核对修订号、目标人员和可委派角色。

企业 IAM 可通过 HTTPS 向 Control 的 `POST /api/iam/personnel/preview` 推送目录。默认关闭。为可信的目录同步服务配置独立随机令牌，至少 32 个字符，在 Control 环境设置该令牌 UTF-8 字节的 SHA-256 十六进制摘要 `REACHAI_IAM_SYNC_TOKEN_SHA256`。原令牌仅由同步端保管，请求携带 `Authorization: Bearer <同步令牌>`。目录任职能触发项目授权，只允许受信任的人事目录使用此接口。

```json
{"rows":[{"employeeNo":"000217","name":"陈琳","orgPath":"运营中心/一部","position":"工程师","team":"质量改进"}]}
```

响应 `rows[].action` 为 `CREATE`、`UPDATE`、`SKIP` 或 `ERROR`，另有 `revision`。检查无误后将原 `rows` 与返回的 `revision` 一起提交到 `POST /api/iam/personnel/confirm`。每批最多 500 行，异常或过期时整批拒绝。工号是单一企业的唯一人员键，IAM 不接管其他来源的既有工号。缺失行不触发离职，单独在目录处理停用。此入口只同步档案，无法创建本地登录凭据或指定角色。
