# 公共路由

## 路由规则

Control 是浏览器、业务系统和开放协议的公共边界。浏览器不直连 Runtime / Capability / Document，也不直接访问 `/internal/**`。受保护的 Knowledge / Model 管理请求先通过 Control，再进入对应 owner。

公共入口按凭证域分别认证，不能靠路径、请求 metadata 或转发字段冒充调用方。运行中的兼容入口由路由检查器约束；新消费者只使用当前规范路径，不增加另一套维护 API。

页面动作效应审核使用 `/api/registry/projects/{projectCode}/page-workbench/pages/{pageKey}/actions/{actionKey}/effect-review`；预览、批准和撤销均要求受验平台会话以及该项目的 `workflow:publish`、`embed:manage` 权限。批准需提交预览得到的目录摘要和当前审核版本，并由管理员声明实现版本、业务目标及与输入字段一一对应的可读名称；撤销需提交已批准记录的 ID、版本与摘要，并发变化返回 409。审核是业务方对宿主实现的责任声明，不证明浏览器代码实际行为。

Model 服务除健康探针外均验证服务间 HMAC，管理入口仅接受 Control，执行入口接受 Control / Runtime / Knowledge 的对应请求；浏览器只能经 Control 的会话与权限检查进入。签名包含原始路径、查询参数和精确 body，nonce 在 Model 自有表中持久化；已有环境升级条件见 [SQL 清单](../../sql/README.md)。

| 业务入口 | 公共路径 | Owner | 凭证 |
| --- | --- | --- | --- |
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
| 项目、SDK 与来源 | `/api/registry/**`、`/api/scan-projects/**`、`/api/capability-review/**` | Capability，Control 编排 | 项目签名或平台会话，按精确路由区分 |
| 项目 AI 改造记录 | `GET /api/registry/projects/{projectCode}/retrofit-records`、`GET/PATCH /api/registry/projects/{projectCode}/retrofit-records/{recordCode}`、`POST /api/registry/projects/{projectCode}/retrofit-records/sdk-sync` | Control（实时对账经 Capability 与 MCP 发布） | 平台会话与所属项目的 `platform:read` / `platform:write` 权限 |
| 项目接入检查点与开放确认 | `GET /api/registry/projects/{projectCode}/onboarding-checkpoint`、`PUT /api/registry/projects/{projectCode}/onboarding-checkpoint/module-selection`、`POST /api/registry/projects/{projectCode}/onboarding-checkpoint/risk-decisions`、`POST /api/registry/projects/{projectCode}/onboarding-checkpoint/open` | Control（页面目录与员工 MCP 开放编排） | 平台会话与所属项目的 `platform:read` / `platform:write` 权限 |
| 代码 Agent 草稿登记 | `POST /api/registry/projects/{projectCode}/agents/sync` | Control 验证项目与资源，Runtime 登记 | 项目精确正文签名 |
| 代码 Agent 待完成登记 | `GET /api/agents/sdk-registration-attempts?projectId=…&projectCode=…` | Control 返回待完成或失败的修订，并核对模型当前授权 | 平台会话须具备所属项目的 `agent:read` 和 `platform:read` |
| Java Workflow 草稿登记 | `POST /api/registry/projects/{projectCode}/agent-graphs/sync` | Runtime 校验代码来源与修订 | 项目精确正文签名 |
| JVM Workflow 运行记录 | `POST /api/registry/projects/{projectCode}/workflow-run-events` | Runtime 保存宿主上报的运行与节点状态 | 项目精确正文签名 |
| 业务方法与 API | `/api/business-methods/**`、`/api/apis/**`、`/api/business-capabilities/**` | Capability / Runtime | 平台权限、项目范围与调用 ACL |
| Agent 业务能力目录 | `POST /api/agents/business-catalog` | Control 汇总已对员工开放的接口、页面和动作，只读且禁止缓存 | 所属项目 `agent:read`，查看流程引用另需项目 `workflow:read`，预览员工另需项目 `agent:debug` 和全局 `identity:business-user:read` |
| Agent 配置 | `/api/agents/**` | Runtime | 平台会话 / 项目授权 |
| 代码 Agent 接入状态 | `GET /api/agents/{agentId}/sdk-readiness` | Control 聚合 Runtime 的代码依赖、Capability 的接纳进度和项目模型授权 | 平台会话须同时具备所属项目的 `agent:read`、`workflow:read`、`platform:read` |
| Agent 执行 | `/api/runtime/agents/execute/**` | Runtime | 当前入口的可信执行身份 |
| Workflow 与 Studio | `/api/workflows/**` | Runtime | 平台会话；AI Coding 子资源使用项目 Key |
| 运行与交互 | `/api/runops/**`（含 `/api/runops/workflow-executions/{executionId}/**` 步级检查点、时间旅行状态修补/分叉、断点续跑、OTLP Span 与人工评估反馈）、`/api/traces/**`、`/api/runtime/interactions/**` | Runtime；对话与控制台代理签名由 Control 编排 | 平台会话与项目资源授权 |
| 流程进化 | `GET /api/flow-evolution/overview`、`POST /api/flow-evolution/crystallize`、`PUT /api/flow-evolution/projects/{projectCode}/auto-enable` | Control → Runtime | 平台会话与项目范围权限：读取需 `agent:read` 并按项目过滤；结晶自动启用需 `agent:publish` + `workflow:publish`（服务端证明 `publishedBy`），仅生成草稿需 `agent:write` + `workflow:write`；切换项目自动结晶需 `agent:evaluate` |
| 评测与自动化 | `/api/runtime/evals/**`（支持 `AGENT` 与 `WORKFLOW` 目标、`LLM_JUDGE` 裁判套件及 `POST /api/runtime/evals/v2/datasets/{datasetId}/versions/from-feedback` 执行反馈一键沉淀评测集版本）、`/api/automations/**`（含分页、预览、`:review`、`:rotate-webhook-secret`） | Control → Runtime | 读取、维护与操作权限分开校验项目范围。预览需要维护权限，核对需要操作权限 |
| 自动化入站 Webhook | `POST /api/v1/webhooks/automations/{automationKey}` | Control → Runtime | 独立协议入口；由自动化固定版本校验 Bearer Token（`Authorization: Bearer` / `X-Webhook-Secret`）或 HMAC-SHA256（`X-ReachAI-Signature` + `X-ReachAI-Timestamp` ±300s 防重放），支持 `X-Delivery-Id`/`X-Idempotency-Key` 幂等去重与 JSON Payload 映射 |
| 外部 IM 审批回调 Webhook | `POST /api/v1/webhooks/approvals/{interactionId}` | Control → Runtime | 独立协议入口；由 Runtime 按该审批会话加密存储的回调密钥校验时间戳 HMAC-SHA256 签名（`X-ReachAI-Timestamp` ±300s + `X-ReachAI-Signature: sha256=...`），兼容飞书交互卡片/钉钉/企业微信/标准 JSON 审批载荷并幂等记录批准或拒绝决定 |
| 知识与模型 | `/api/knowledge/**`、受保护 `/model/**` | Knowledge / Model（经 Control 鉴权与签名转发） | Control 平台会话与资源范围权限，后端均强制服务间 HMAC 与持久化 nonce 防重放 |
| 项目资源调用 | `POST /api/project-resources/{projectCode}/model/generate`、`POST /api/project-resources/{projectCode}/model/capabilities`、`POST /api/project-resources/{projectCode}/model/files`、`POST /api/project-resources/{projectCode}/model/media`、`POST /api/project-resources/{projectCode}/model/chat`、`POST /api/project-resources/{projectCode}/model/chat/stream`、`POST /api/project-resources/{projectCode}/model/embed`、`POST /api/project-resources/{projectCode}/model/rerank`、`POST /api/project-resources/{projectCode}/knowledge/search`、`POST /api/project-resources/{projectCode}/prompts/get`、`POST /api/project-resources/{projectCode}/prompts/render`、`POST /api/project-resources/{projectCode}/store/{put,get,delete,search,namespaces}` | Control → Model / Knowledge / Prompt Registry / ReachStore | 项目精确正文签名、项目 ID 与资源别名授权（支持 Control 动态库配置叠加 YAML 基线）；Model 按实例类型（`LLM` / `EMBEDDING` / `RERANKER` / `OCR` / `TTS` / `ASR`）与归属复核并支持 `fallbackAliases` 容灾降级，`/model/chat` 支持工具调用、视觉图片与 JSON Schema 校验自愈重试，`/model/chat/stream` 透传实时 SSE，`/knowledge/search` 支持 `queries` 多查询 RRF 融合与 `contextWindowChunks` 相邻段落父上下文扩展，`/prompts/*` 支持按版本或环境标签读取与变量校验渲染，`/store/*` 提供项目隔离跨会话层级实体存储（1–6 级命名空间、≤64 KB JSON、TTL、点路径元数据过滤及可选 `embeddingAlias` 向量混合检索）。[Java 用法](../developer/java-resources.md) |
| 项目实体存储管理 | `POST /api/project-stores/{namespaces,items,search}`、`POST /api/project-stores/items/delete` | Control | 平台会话与所属项目的 `platform:read` / `platform:write` 权限；按项目浏览命名空间树、混合检索键值与清理实体记录 |
| 独立版本化提示词库 | `/api/prompts/**`（含 `POST /api/prompts/{promptKey}/render` 在线变量校验渲染预览） | Control | 平台会话与项目范围权限；管理项目级提示词模板、不可变版本、版本 Diff、在线变量渲染预览与环境标签指针（`production` / `staging` / `canary`） |
| 项目资源动态授权 | `GET/PUT/DELETE /api/platform/project-resource-grants/{projectCode}` | Control | 平台会话与对应项目的平台读/写权限；写入记录审计日志并叠加在 YAML 基线之上 |
| 项目工作流执行与驱动 | `POST /api/project-workflows/{projectCode}/run`、`POST /api/project-workflows/{projectCode}/stream`、`POST /api/project-workflows/{projectCode}/start`、`GET /api/project-workflows/{projectCode}/executions/{executionId}`、`GET /api/project-workflows/{projectCode}/executions/{executionId}/trace`、`POST /api/project-workflows/{projectCode}/executions/query`、`POST /api/project-workflows/{projectCode}/executions/{executionId}/signal`、`POST /api/project-workflows/{projectCode}/executions/{executionId}/cancel`、`GET /api/project-workflows/{projectCode}/executions/{executionId}/checkpoints`、`GET /api/project-workflows/{projectCode}/executions/{executionId}/checkpoints/{checkpointId}`、`POST /api/project-workflows/{projectCode}/executions/{executionId}/state`、`POST /api/project-workflows/{projectCode}/executions/{executionId}/recover`、`POST/GET /api/project-workflows/{projectCode}/executions/{executionId}/feedback`、`POST /api/project-workflows/{projectCode}/executions/{executionId}/spans` | Control → Runtime | 项目精确正文签名；仅执行本项目已发布 Workflow 版本，支持实时 Token SSE、动态断点（`interruptBefore` / `interruptAfter`）、步级检查点与 Time-Travel 状态修补/分叉、崩溃续跑（`recover`）、执行反馈与客户端 OTLP Span 上报、跨实例幂等去重、业务单号查询、签名回调 Webhook、人工审批/交互挂起恢复与硬中断取消 |
| Workflow 对外 API 配置 | `GET/PUT /api/workflows/{workflowId}/external-api`、`POST /api/workflows/{workflowId}/external-api/rotate-secret`、`GET/POST /api/workflows/{workflowId}/external-api/keys`、`DELETE /api/workflows/{workflowId}/external-api/keys/{keyId}` | Control | 平台会话；读取与列举 Key 需项目范围 `workflow:read`，启停、轮换、签发与吊销 Key 需 `workflow:publish`；秘钥仅存 SHA-256 摘要，生成或重置时明文仅展示一次 |
| Workflow 对外 API 执行 | `POST /api/v1/workflows/{workflowId}/files/upload`、`GET /api/v1/workflows/{workflowId}/parameters`、`POST /api/v1/workflows/{workflowId}/run`、`POST /api/v1/workflows/{workflowId}/stream`、`POST /api/v1/workflows/{workflowId}/start`、`GET /api/v1/workflows/{workflowId}/executions/{executionId}`、`GET /api/v1/workflows/{workflowId}/executions/{executionId}/trace`、`POST /api/v1/workflows/{workflowId}/executions/{executionId}/cancel` | Control → Runtime / Knowledge | 路径 `workflowId` + 请求头 `Authorization: Bearer <secret>` 或 `X-Workflow-Secret`（支持命名多 API Key 与默认单秘钥，禁止 URL 查询参数）；支持 ≤12MB 临时文件对象存储上传（返回 `reachai-file://` 引用，24h TTL）、参数/Schema 发现、可选 `conversationId` 多轮对话态持久化、OTLP 链路查询、按 Key 隔离的滑动窗口限流（`429` + `Retry-After`）、可选 `versionId`、幂等键与 Webhook 回调，不支持人工交互/审批挂起 |
| 业务索引写入 | `/api/knowledge-ingress/**` | Knowledge | 项目精确 body 签名 |
| 主动感知上报 | `/api/activity-ingress/**` | Control | 项目精确 body 签名 |
| 嵌入对话与页面 | `/api/embed/**`、`/embed/**` | Control，执行经 Runtime | 项目换令牌；业务接口使用 Embed 身份 |
| 员工个人页 | `/api/employee-portal/**` | Control | 由已验证业务身份换取的短期员工会话；共享记忆按当前有效关联校验 |
| 个人记忆与合规 | `/api/me/memories/**`、`/api/compliance/**`、`/api/runtime-user-mappings/**` | Control | 当前所有者或明确平台权限 |
| 平台用户 AI 连接 | `/api/me/ai-connections/**`、`/api/me/ai-approvals/**`、`/api/me/ai-access/**`、`/mcp/platform` | Control，资源查询经 owner 服务 | 管理端会话管理连接并审核本人请求；独立平台用户 AI 密钥调用 MCP |
| 项目 AI Coding | `/api/ai-coding/projects/**` | Control，委托 owning service | `X-ReachAI-AiCoding-Key` |
| AI Coding 任务 | `/api/ai-coding-console/**`、`/api/ai-coding/tasks/**`、`/api/ai-coding/handoffs/**` | Control | 平台会话与项目权限；已有旧任务令牌按原规则有效，任务领取和操作使用平台 MCP。旧交接入口默认关闭，兼容回退见 [AI Coding](../ai-coding.md#入口和身份) |
| Skill 与市场 | `/api/skills/**`、`/api/ai-assist/skills/**`、`/api/api-market/**` | Control / Capability | 控制台目录、在线创建（`POST /api/skills/author`）、编辑元信息（`PATCH /api/skills/{id}`）、编辑包内文件发新版（`POST /api/skills/{id}/versions/{vid}/edit`）、一键审核发布、活跃 Agent 绑定查询与整包 ZIP 下载（`GET /api/skills/{id}/versions/{vid}/package`）使用平台会话；`/api/ai-assist/skills/**` 为内置 AI Coding Skill 公开读取入口 |
| 插件中心 | `/api/plugins`、`/api/plugins/**` | Control | 平台会话。全局 `platform:read` 可列出已启用的插件、按安装修订读取扩展项和读取签名市场目录。全局 `platform:admin` 可查看停用项、预检、安装、变更状态、试运行及在管理端页面计算。市场预览和安装只接收标识和摘要，安装另核对当前修订。试运行和 `POST /api/plugins/{id}/pages/{key}/run` 只接收修订、审阅确认和输入参数，代码取自已启用的同包工具。导入资产仍走原模块权限检查 |
| 插件开发与企业发布 | `/api/plugins/studio/**` | Control | 平台会话。全局 `platform:read` 可通过 `POST /check` 校验草稿，通过 `GET /releases` 和带修订的详情接口读取企业已发布版本与本人提交。调试 `POST /test` 和提交 `POST /submit` 还需全局 `platform:write`，校验原文件及摘要，调试另需代码确认。全局 `platform:admin` 可执行上述操作、读取所有提交及通过 `POST /releases/{id}/{version}/review` 按修订和摘要审核或下架。发布不修改安装状态 |
| SDK 制品 | `GET /api/ai-assist/artifacts/manifest`、`GET /api/ai-assist/artifacts/**` | Control | 公开分发元数据与制品，可在首次注册前读取，不含项目凭据 |
| MCP | `/api/mcp/**`、`/mcp/**` | Control，执行经 Runtime | 管理端会话、客户端凭证或员工连接 |
| A2A | `/api/a2a-hub/**`、`/.well-known/agent-card.json`、`/a2a/v1/**` | Control，执行经 Runtime | 平台权限或 A2A Principal |
| 内部接口 | `/internal/control/**`、`/internal/runtime/**`、`/internal/capability/**`、`/internal/knowledge/**`、`/internal/model/**` | 各服务 | 服务间签名与可信执行信封，浏览器禁用 |

项目接入任务通过平台 MCP 绑定连接；控制台的任务交接包签发入口对 `PROJECT_ONBOARDING` 返回 `410 PROJECT_ONBOARDING_MCP_REQUIRED`。其他任务类型继续使用其现有入口，已签发的任务凭据按原有效期处理。

`/api/embed/chat/sessions/{sessionId}/files` 支持 GET 列表与 POST 上传（multipart 的 `file` 字段），追加 `/{fileId}` 后支持 GET 附件下载与 DELETE 删除。POST `/{fileId}/share` 接收 `recipientId`。GET `/{box}` 列表、POST `/{box}/{fileId}/receive` 接收、DELETE `/{box}/{fileId}` 忽略，`box` 取 `inbox` 或 `reports`。每次校验 Embed Token、活动会话与上下文代次。普通消息和流式消息可传 `officeFileIds`，省略时不启用工作区，空数组表示只生成产物。客户端无权指定文件归属、路径或代次。详见[办公文件](../agent.md#办公文件)。

`POST /api/embed/chat/sessions/{sessionId}/context/clear` 使用当前 Embed Token 清除已验证会话的 Runtime 上下文；它保留 Embed 会话及审计记录，并透传 Runtime 的冲突等失败状态。

`GET /api/embed/chat/sessions/{sessionId}/history` 使用当前页面的 Embed Token 读取同一会话的可见消息，仅返回角色、文本、事件 ID 和时间；`limit` 限制为 1–100，`beforeId` 和 `nextBeforeId` 用于向前分页，续页必须携带首响应的 `expectedEpoch`，代次变化时返回 409 并丢弃整次恢复。消息 ID、下一页游标和 `epoch` 以十进制字符串返回。清除上下文后，旧消息和清除前任务的迟到结果不再显示。清除结果不确定时暂时拒绝读取和新消息，重新清除成功后恢复。为避免恢复过去已清除的内容，首次启用历史读取前的遗留审计记录不进入可见历史。

普通手动页面切换可用 `POST /api/embed/chat/sessions/{sessionId}/page-transfers` 在空闲的当前页面签发一次性短期迁移票据；目标页面使用新的 Embed Token 调用同路径下 `POST /claim`，提交 `transferTicket`、`bridgeActions` 和 `sdkVersion`。服务端校验业务身份、同源、目标页面目录和路径，并在事务内消费票据及更新页面绑定；同一目标实例重试是幂等的。会话正在执行、等待或结果不确定，以及签发后有新对话或清空时，迁移将被拒绝。旧会话没有可验证的运行跟踪时，须重新创建会话或成功清空上下文后才能使用该能力。票据是短期敏感值，宿主不应记录或跨标签共享。

员工个人记忆关联由 `/api/employee-portal/memory-identities` 下的一次性码签发、确认及解除接口处理；确认需要两个独立的有效员工会话。管理员可通过 `/api/platform/personal-memory-identity-links` 代办关联或解除，须拥有全局业务用户管理权限并记录核验依据。关联只共享个人层记忆。

员工个人页工作流应用由 `/api/employee-portal/workflows`（列表）及 `/api/employee-portal/workflows/{workflowId}/{parameters,run,files/upload}` 提供；服务端校验当前员工会话，并仅放行员工有权接入的业务系统中已开启对外应用且存在已发布 `ACTIVE` 版本的工作流，单员工限流并记录审计，执行经 Control 签名转发至 Runtime，文件上传经 Knowledge 对象存储返回 `reachai-file://` 引用。

精确路径、方法、代理与授权由 `check-physical-service-route-contracts.mjs`、`check-frontend-public-api-routes.mjs`、`check-internal-api-contracts.mjs` 以及 Control 路由策略验证。详细服务间清单见[内部 API](internal-apis.md)，凭证语义见[安全](../security.md)。

## 企业目录同步

平台管理入口 `/api/platform/personnel/**` 要求全局 `platform:admin`。人员详情的权限检查与平台会话共用实际授权计算。项目成员入口 `/api/platform/project-members` 返回可管理项目，`GET /detail` 和 `POST /change` 在该前缀下对项目编码执行 `project:member:manage` 校验，写入时同时核对修订号、目标人员和可委派角色。

企业 IAM 可通过 HTTPS 向 Control 的 `POST /api/iam/personnel/preview` 推送目录。默认关闭。为可信的目录同步服务配置独立随机令牌，至少 32 个字符，在 Control 环境设置该令牌 UTF-8 字节的 SHA-256 十六进制摘要 `REACHAI_IAM_SYNC_TOKEN_SHA256`。原令牌仅由同步端保管，请求携带 `Authorization: Bearer <同步令牌>`。目录任职能触发项目授权，只允许受信任的人事目录使用此接口。

```json
{"rows":[{"employeeNo":"000217","name":"陈琳","orgPath":"运营中心/一部","position":"工程师","team":"质量改进"}]}
```

响应 `rows[].action` 为 `CREATE`、`UPDATE`、`SKIP` 或 `ERROR`，另有 `revision`。检查无误后将原 `rows` 与返回的 `revision` 一起提交到 `POST /api/iam/personnel/confirm`。每批最多 500 行，异常或过期时整批拒绝。工号是单一企业的唯一人员键，IAM 不接管其他来源的既有工号。缺失行不触发离职，单独在目录处理停用。此入口只同步档案，无法创建本地登录凭据或指定角色。
