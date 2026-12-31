# 内部 API

浏览器只调用 Control 公开入口，不直接访问下表中的服务地址。每个 owner 负责身份、项目、资源和当前修订校验；内部调用绑定精确请求体、签名、时间窗和 nonce。HTTP 路由本身不授予信任。

本清单保存接口、owner 与 consumer，具体执行语义见对应主题和实现（注：`reachai-knowledge-service` 配置了 `server.servlet.context-path=/ai`，跨服务物理 HTTP 请求路径需前置 `/ai`；`reachai-model-service` 直接挂载于根路径 `/`）。新增端点同步此表与内部接口检查器；已实现的兼容 transport 仍按服务间凭证保护。

| Contract | Owner service | Consumers | 浏览器直连 |
| --- | --- | --- | --- |
| `POST /internal/document/commands` | `reachai-document-service` | `reachai-control-service` | No。仅接收 Control 签名的身份、项目与文档命令。读写按所有者限制，版本冲突返回 409 |
| `POST /internal/runtime/documents/execute` | `reachai-runtime-service` | `reachai-control-service` | No。Control 签名校验精确请求体与用户身份。仅处理有效文档工作区，使用[通用文档助手](../agent.md) |
| `POST /internal/control/resource-access/check` | `reachai-control-service` | `reachai-runtime-service` | No。按签名正文中的应用类型、应用 ID、资源类型与资源 ID 核验当前使用授权。双方都须登记且尚未退役。返回 allowed 和 externalQuery，后者要求工作流同时获准使用目标知识库和向其外部知识源发送问题 |
| `GET /internal/runtime/workflows/deletion-receipts`、`POST /internal/runtime/workflows/deletion-receipts/ack` | `reachai-runtime-service` | `reachai-control-service` | No。仅限 Control 后台以 WORKFLOW_DELETION 身份签名。每批最多 100 条已提交的删除回执，本地清理提交后按 workflowIds 幂等确认。失败保留待下次处理 |
| `POST /internal/runtime/workflows/personal/run` | `reachai-runtime-service` | `reachai-control-service` | No。Control 核验应用受众并签署平台用户身份，Runtime 只执行指定独立流程的已发布版本，返回实际 workflowId 和 versionId 供交付前复核 |
| `POST /internal/control/sdk-resource-grants/check` | `reachai-control-service` | `reachai-runtime-service` | No；仅接收 Runtime 对正文的精确签名，按项目 ID、编码、已发布资源别名和固定目标校验现行授权 |
| `POST /internal/model/project-generation`, `POST /internal/model/project-chat`, `POST /internal/model/project-chat/stream`, `POST /internal/model/project-embedding`, `POST /internal/model/project-rerank`, `POST /internal/model/project-media` | `reachai-model-service` | `reachai-control-service` | No；Control 精确签名，Model 核对实例状态、归属和模型类型 |
| `POST /internal/knowledge/project-ingress/projects/{project}/knowledge/search` | `reachai-knowledge-service` | `reachai-control-service` | No；Control 使用已验证项目身份签名，Knowledge 按授权的知识库数字 ID、项目或工作区可见范围释放证据（支持 `queries` 多查询 RRF 融合与 `contextWindowChunks` 相邻段落父上下文扩展） |
| `POST /internal/knowledge/project-ingress/projects/{project}/knowledge/resolve` | `reachai-knowledge-service` | `reachai-control-service` | No；Knowledge 核对实际库的项目、工作区与可读范围后返回数字 ID 和编码，供代码 Workflow 固定引用 |
| `POST /internal/runtime/workflow-releases/context`, `POST /internal/runtime/workflow-releases/publish` | `reachai-runtime-service` | `reachai-control-service` | No；签名的平台身份、匹配项目及完整发布快照摘要；Control 负责个人审批的一次消费 |
| `POST /internal/runtime/agents/execution-target` | `reachai-runtime-service` | `reachai-control-service` | No。Control 签名后按 ID 或别名查询执行目标，只返回稳定 ID、业务系统归属、启用状态和生效配置编号，用于核对使用及调试权限 |
| `POST /internal/runtime/workflows/studio/read-only-trials` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/project-workflows/run`, `POST /internal/runtime/project-workflows/stream`, `POST /internal/runtime/project-workflows/start`, `GET /internal/runtime/project-workflows/executions/{executionId}`, `GET /internal/runtime/project-workflows/executions/{executionId}/trace`, `POST /internal/runtime/project-workflows/executions/query`, `POST /internal/runtime/project-workflows/executions/{executionId}/signal`, `POST /internal/runtime/project-workflows/executions/{executionId}/cancel`, `GET /internal/runtime/project-workflows/executions/{executionId}/checkpoints`, `GET /internal/runtime/project-workflows/executions/{executionId}/checkpoints/{checkpointId}`, `POST /internal/runtime/project-workflows/executions/{executionId}/state`, `POST /internal/runtime/project-workflows/executions/{executionId}/recover`, `POST /internal/runtime/project-workflows/executions/{executionId}/feedback`, `GET /internal/runtime/project-workflows/executions/{executionId}/feedback`, `POST /internal/runtime/project-workflows/executions/{executionId}/spans` | `reachai-runtime-service` | `reachai-control-service` | No；仅 Control 验签项目请求后签发的 `PROJECT_CREDENTIAL`，只允许执行本项目已发布快照并按项目和执行编号隔离挂起/恢复、业务单号查询、OTLP Trace/客户端 Span、步级检查点/断点/Time-Travel、反馈打分与取消 |
| `GET /internal/runtime/external-workflows/{workflowId}/parameters`, `POST /internal/runtime/external-workflows/{workflowId}/run`, `POST /internal/runtime/external-workflows/{workflowId}/stream`, `POST /internal/runtime/external-workflows/{workflowId}/start`, `GET /internal/runtime/external-workflows/{workflowId}/executions/{executionId}`, `GET /internal/runtime/external-workflows/{workflowId}/executions/{executionId}/trace`, `POST /internal/runtime/external-workflows/{workflowId}/executions/{executionId}/cancel` | `reachai-runtime-service` | `reachai-control-service` | No；仅 Control 验证单个 Workflow 外部 API 开关与 SHA-256 秘钥后签发的 `WORKFLOW_API_KEY`（`identityUserId` 严格绑定 `wf-api:{workflowId}`），只允许执行该工作流已发布快照并按 `workflowId` 隔离参数发现、查询、Trace、取消与幂等键 |
| `POST /internal/runtime/agent-config-drafts/sdk-dependencies` | `reachai-runtime-service` | `reachai-control-service` | No；签名的平台会话和项目范围，返回当前代码修订、模型绑定、Workflow 与方法引用，供项目详情的代码 Agent 接入状态读取 |
| `GET /internal/runtime/skill-agent-bindings/{skillId}` | `reachai-runtime-service` | `reachai-control-service` | No；签名的平台会话，返回活跃 Agent 版本中对该 Skill 的精确版本锁定清单，Control 按当前账号 `agent:read` 项目范围过滤后呈现 |
| `POST /internal/runtime/agent-config-drafts/context`, `POST /internal/runtime/agent-config-drafts/versions`, `POST /internal/runtime/agent-config-drafts/save`, `POST /internal/runtime/agent-config-drafts/copy`, `POST /internal/runtime/agent-config-drafts/publication-context`, `POST /internal/runtime/agent-config-drafts/publish-approved` | `reachai-runtime-service` | `reachai-control-service` | No。要求签名的平台会话身份及匹配项目。审核发布固定 Workflow 版本。项目能力模式下 Control 复核目录摘要并签发 `businessScope`，Runtime 校验后保存版本范围 |
| `POST /internal/runtime/project-agent-config-drafts/context`, `POST /internal/runtime/project-agent-config-drafts/versions`, `POST /internal/runtime/project-agent-config-drafts/save`, `POST /internal/runtime/project-agent-config-drafts/publish` | `reachai-runtime-service` | `reachai-control-service` | No。仅已验证 AI Coding 项目 Key 派生的签名 `PROJECT_CREDENTIAL`，原子校验项目归属与修订。项目能力范围由 Control 计算，含真实写入的发布转控制台核对 |
| `POST /internal/runtime/debug-sessions`, `POST /internal/runtime/debug-sessions/stream`, `GET /internal/runtime/debug-sessions/{sessionId}`, `GET /internal/runtime/debug-sessions/by-creation-key/{key}`, `POST /internal/runtime/debug-sessions/{sessionId}/submit`, `POST /internal/runtime/debug-sessions/{sessionId}/submit/stream`, `POST /internal/runtime/debug-sessions/{sessionId}/cancel` | `reachai-runtime-service` | `reachai-control-service` | No。Control 用平台会话签名，Runtime 以租户和用户隔离调试会话。 |
| `POST /internal/runtime/registry/projects/{projectCode}/agent-graphs/sync`, `POST /internal/runtime/registry/projects/{projectCode}/agents/sync`, `POST /internal/runtime/registry/projects/{projectCode}/workflow-run-events` | `reachai-runtime-service` | `reachai-control-service` | No。Control 校验 SDK 原始请求，再签署内部路径和实际转发正文。Runtime 核对项目凭据与路径中的项目编码。 |
| `GET /internal/control/page-actions` | `reachai-control-service` | `reachai-runtime-service` | No |
| `GET /internal/control/page-actions/lookup` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/page-action-effects/resolve` | `reachai-control-service` | `reachai-runtime-service` | No；Runtime HMAC 对请求体签名，仅返回当前仍有效的管理员动作效应审核 |
| `POST /internal/control/page-bridge/execute` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/page-bridge/resolve-context` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/prompts/resolve` | `reachai-control-service` | `reachai-runtime-service` | No。Runtime 对请求正文签名。项目引用按可信项目 ID 与模板键解析。独立应用按应用类型、应用 ID 与模板 ID 核验使用权，再解析显式指定的版本或 production 标签。只返回静态片段，供 Agent 工作要求和 GraphSpec LLM 节点发布校验与执行使用 |
| `POST /internal/control/personal-memories/agent-tool` | `reachai-control-service` | `reachai-runtime-service` | No。Runtime 签名覆盖精确正文。仅接受经过验证的交互身份（`AGENT` / `EMBED_SESSION`）和当前项目。`CONTEXT` 合并本轮权限与本人开关，`scope=permissions` 只取权限。`SEARCH` 可限定个人或当前项目，返回版本。`SAVE`、`UPDATE`、`FORGET` 核对原始用户指令，按[写入规则](../agent.md#记忆与知识)执行或返回待确认编号。响应禁止缓存 |
| `POST /internal/control/agent-plugins/resolve` | `reachai-control-service` | `reachai-runtime-service` | No。仅接受 Runtime 签名的引用列表，核对已启用的插件标识、版本、SHA-256 和扩展项，仅返回匹配的 Agent 工具和消息事件声明。请求中不传会话、提问、回答或工具参数 |
| `POST /internal/control/automation-run-as/resolve` | `reachai-control-service` | `reachai-runtime-service` | No；按 AGENT 或 WORKFLOW 目标与 EMPLOYEE 或 SERVICE_ACCOUNT 模式核对执行授权人。预览、执行与重试复核，服务账号需明确授权，员工身份禁止回退 |
| `POST /internal/control/employee-business-tokens/resolve`, `POST /internal/control/employee-business-tokens/expired` | `reachai-control-service` | `reachai-runtime-service` | No；「用员工自己的令牌调用」：Runtime 每次为员工调用业务系统前（含令牌被拒后的重试）都问 Control 当前策略与令牌（员工登录时业务系统给的令牌经 AES-GCM 加密持久化至 `control_employee_business_token`，最长 7 天，退出登录或业务系统 401 拒绝时跨实例立即吊销）；答复不在 Runtime 缓存，不写日志；查询不可用时拒绝业务调用 |
| `POST /internal/runtime/workflows/ai-coding/page-assistant/smoke-test` | `reachai-runtime-service` | `reachai-control-service` | No；Control 验证页面令牌及 Workflow 项目权限后签名用户与请求体；Runtime 复核项目和会话，真实页面动作逐项确认 |
| `POST /internal/runtime/business-writes/preflight` | `reachai-runtime-service` | `reachai-control-service` | No，验签核对 BUSINESS_APPLICATION_WRITE、目标员工、契约、连接和输入，仅返回预检结果 |
| `POST /internal/runtime/business-writes/execute` | `reachai-runtime-service` | `reachai-control-service` | No，绑定相同主体、目标、操作、版本与参数。派发前登记唯一执行编号，重复请求或结果未知时禁止再次派发 |
| `POST /internal/runtime/business-writes/market-pin` | `reachai-runtime-service` | `reachai-control-service` | No，独立验签用途 BUSINESS_WRITE_MARKET_CONDITION。仅 binding-review 核实名下候选或线上版本的市场绑定、固定请求、授权与数值路径。返回版本证据，不调用市场 |
| `POST /internal/runtime/business-writes/market-read` | `reachai-runtime-service` | `reachai-control-service` | No，同一专用签名用途，绑定已验证的发起人和证据。仅对当前生效版本执行市场固定请求。无用户输入参数，只返回数值与版本证据，调用前后复核授权 |
| `POST /internal/control/assistant-capabilities/application/pin` | `reachai-control-service` | `reachai-runtime-service` | No，验签并检查应用归属及目标内部授权，按来源固定只读操作版本 |
| `POST /internal/control/assistant-capabilities/application/search` | `reachai-control-service` | `reachai-runtime-service` | No，验签并核验个人使用权、发布版本与目标员工身份。项目助手的 entry 必须匹配原业务会话，由 Control 解析员工并复核线上范围。HOSTED_APP 同时核验宿主授权、渠道与系统子集，按来源和当前角色过滤 |
| `POST /internal/control/assistant-capabilities/application/call` | `reachai-control-service` | `reachai-runtime-service` | No，验签并复核调用链各级版本、操作、发布修订和受限宿主入口，使用目标系统的唯一有效员工身份执行 |
| `POST /internal/control/assistant-capabilities/scoped-search` | `reachai-control-service` | `reachai-runtime-service` | No，按 Agent 范围和员工授权检索，支持限量读取目录 |
| `POST /internal/control/assistant-capabilities/scoped-read-catalog` | `reachai-control-service` | `reachai-runtime-service` | No，只读评测目录同样受 Agent 范围限制 |
| `POST /internal/control/assistant-capabilities/scoped-call` | `reachai-control-service` | `reachai-runtime-service` | No，复核项目、能力范围、员工权限及本轮发布修订。已验证的嵌入只读查询可带 `inputDefaults`，绑定来源、助手、会话和本轮请求。v1 且 `memoryRead=true` 时按已发布声明及本人设置补齐允许的缺项，`appliedDefaults` 仅返回实际发送的参数显示名。原本允许默认值但 CONTEXT 不可用时发 v2 且 `memoryRead=false`，不读取个人设置或值，缺少影响范围的条件时返回 `INPUT_DEFAULT_RECONFIRM` 并停止派发。主动跳过或已禁用读取时省略该字段 |
| `POST /internal/control/assistant-pages/scoped-search` | `reachai-control-service` | `reachai-runtime-service` | No，校验 Runtime 签名，按范围与嵌入会话筛选导航或动作，支持限量读取目录 |
| `POST /internal/control/assistant-pages/scoped-call` | `reachai-control-service` | `reachai-runtime-service` | No，分别验证导航与操作范围，复核会话、权限、审核修订和契约，交给页面桥导航或操作 |
| `POST /internal/control/agent-skills/resolve-execution` | `reachai-control-service` | `reachai-runtime-service` | No。独立绑定须携带 `independent=true`。Control 核对目录范围、版本状态与摘要。Runtime 在访问包缓存前另行复核应用授权。 |
| `GET /internal/control/agent-skills/{skillId}/versions/{versionId}` | `reachai-control-service` | `reachai-runtime-service` | No |
| `GET /internal/control/agent-skills/{skillId}/versions/{versionId}/package` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/managed-executions/events` | `reachai-control-service` | `reachai-runtime-service` | No。Runtime 签名投递。Control 按事件 ID 去重并投影托管任务。`AGENT_DELEGATION` 的新事件附 `requesterProof` 与 `changedAt`，个人视图还须匹配有效员工会话、当前可见对话轮次、发布版本及发起人，缺失依据时不展示 |
| `POST /internal/control/a2a-hub/delegations/message:send` | `reachai-control-service` | `reachai-runtime-service` | No；Runtime 发起 A2A 外呼委派时经服务签名交由 Control A2A Hub 校验目标伙伴授权与出站凭证 |
| `GET /internal/runtime/page-workbench/workflow-node-types` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/page-workbench/projects/{projectCode}/workflow-drafts` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/page-workbench/projects/{projectCode}/workflows/{workflowId}/deliver` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/page-workbench/projects/{projectCode}/published` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/page-workbench/projects/{projectCode}/action-references` | `reachai-runtime-service` | `reachai-control-service` | No；查询草稿与活跃发布版本 Workflow GraphSpec 中引用指定 `pageKey + actionKey` 的 `PAGE_ACTION` 节点及关联 Agent |
| `GET /internal/runtime/page-workbench/projects/{projectCode}/release-readiness` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/page-workbench/projects/{projectCode}/execution-readiness` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/runops/workflow-candidates/drafts` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/runops/traces/{traceId}/replay` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/workflow-approvals/query`, `POST /internal/runtime/workflow-approvals/{interactionId}/decision` | `reachai-runtime-service` | `reachai-control-service` | No。Control 使用签名平台会话，逐角色传递项目范围并逐项目核对业务账号。`scope=personal` 返回本人可办、已决定或已核实由本人发起的摘要，隐藏正文。另支持 `pending`、`decided`、管理员 `all` 和 `count`。列表按时间与 ID 游标翻页，每页最多 200 条，可用 `interactionId` 定位。计数与决定均遵守禁止自批的配置。决定时重验授权与时效，只记录决定，流程由发起人继续 |
| `GET /internal/runtime/workflow-approvals/{interactionId}/runner-status` | `reachai-runtime-service` | `reachai-control-service` | No；Control 先校验调用者拥有该会话，Runtime 再按会话（及用户）匹配 |
| `POST /internal/runtime/workflow-approvals/{interactionId}/webhook-decision` | `reachai-runtime-service` | `reachai-control-service` | No；Control 经 `WORKFLOW_API_KEY`（`wf-approval:{interactionId}`）转发外部 IM 回调原始内容与头，Runtime 使用该审批会话加密密钥校验时间戳 HMAC-SHA256 签名并幂等记录审批决定 |
| `GET /internal/runtime/automations/page` | `reachai-runtime-service` | `reachai-control-service` | No，按租户与项目分页查询计划、最近运行、排队与待核对数量 |
| `GET /internal/runtime/automations/personal-work/items` | `reachai-runtime-service` | `reachai-control-service` | No。按 Control 签名租户和平台用户，匹配运行所用版本的授权人。返回未归档计划的最近一次运行、在途及待核对记录，以及近 30 天已核对或有投递记录的运行。仅返回本人报表回执状态。Control 再校验项目读取与操作权限 |
| `GET /internal/runtime/automations/{automationKey}/scope` | `reachai-runtime-service` | `reachai-control-service` | No，仅供 Control 核对项目权限和修订号 |
| `POST /internal/runtime/automations/preview` | `reachai-runtime-service` | `reachai-control-service` | No，校验目标、时间和当前账号，不调用执行目标 |
| `GET /internal/runtime/automations/{automationKey}/occurrences/page` | `reachai-runtime-service` | `reachai-control-service` | No。按状态分页读取运行与尝试，可传 `occurrenceId` 在指定计划内定位单次运行 |
| `POST /internal/runtime/automations/{automationKey}/occurrences/{occurrenceId}:review` | `reachai-runtime-service` | `reachai-control-service` | No，记录授权操作人的核对依据，保留原始错误，不触发执行 |
| `GET /internal/runtime/automations/readiness` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/automations` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/automations` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/automations/{automationKey}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `PUT /internal/runtime/automations/{automationKey}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `DELETE /internal/runtime/automations/{automationKey}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/automations/{automationKey}:pause` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/automations/{automationKey}:resume` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/automations/{automationKey}:run` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/automations/{automationKey}:rotate-webhook-secret` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/automations/{automationKey}:webhook` | `reachai-runtime-service` | `reachai-control-service` | No；Control 经 `WORKFLOW_API_KEY` 服务签名转发外部 Webhook 原始请求体与头，Runtime 完成 Bearer / HMAC-SHA256 验签、防重放与幂等实例创建 |
| `GET /internal/runtime/automations/{automationKey}/occurrences` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/automations/{automationKey}/occurrences/{occurrenceId}:retry` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/automations/{automationKey}/occurrences/{occurrenceId}:cancel` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/health` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/capability-references` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/project-removal-impact` | `reachai-runtime-service` | `reachai-control-service` | No，签名绑定操作者与系统 ID、编码，按类型与阶段返回引用计数，检查不完整时拒绝移除 |
| `POST /internal/runtime/project-module-references` | `reachai-runtime-service` | `reachai-control-service` | No，绑定平台会话，锁定项目 Agent 草稿和当前生效版本，核对正式模块订阅 |
| `POST /internal/runtime/console-capability-invocations`, `GET /internal/runtime/console-capability-invocations/{invocationId}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/http-api-connections`, `PUT /internal/runtime/http-api-connections`, `PUT /internal/runtime/http-api-connections/project-default`, `POST /internal/runtime/http-api-connections/override-removals` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/capability/api-market/operations/{operationId}/execution-context` | `reachai-capability-service` | `reachai-runtime-service` | No。只返回通过契约、版本、主机和验证记录检查的市场操作 |
| `POST /internal/runtime/api-market/connections/list`, `POST /internal/runtime/api-market/connections/save`, `POST /internal/runtime/api-market/connections/options` | `reachai-runtime-service` | `reachai-control-service` | No。Control 签名请求体和用户身份，按 list、save、options 分别检查管理权限或应用编辑权 |
| `GET /internal/capability/api-market/entries`, `/entries/{entryKey}`, `/stats`, `/categories`, `/sources` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/runtime/http-api-invocations`, `GET /internal/runtime/http-api-invocations/{invocationId}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/agent-tool-references` | `reachai-runtime-service` | `reachai-capability-service` | No |
| `GET /internal/runtime/http-egress-hosts` | `reachai-runtime-service` | `reachai-capability-service` | No |
| `GET /internal/runtime/workflows/credentials/{id}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/capability/health` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/http-apis/{apiId}/execution-context`, `POST /internal/capability/http-apis/execution-context` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `GET /internal/capability/http-apis`, `GET /internal/capability/http-apis/{id}`, `GET /internal/capability/http-apis/{id}/identity`, `POST /internal/capability/http-apis/{id}/accept`, `POST /internal/capability/http-apis/batch-accept`, `POST /internal/capability/http-apis/mcp-contract` | `reachai-capability-service` | `reachai-control-service` | No；服务 HMAC 保护的 HTTP API 目录读取、身份元数据核对、单条或按项目批量接纳确认与 MCP 契约投影读取 |
| `POST /internal/capability/business-methods/{qualifiedName}/execution-context` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `GET /internal/capability/business-methods`, `GET /internal/capability/business-methods/{name}`, `GET /internal/capability/business-methods/{name}/invocation-context` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/tools/{qualifiedName}` | `reachai-capability-service` | `reachai-control-service`, `reachai-runtime-service` | No |
| `POST /internal/capability/internal-tool-contracts` | `reachai-capability-service` | `reachai-control-service` | No。Control 签名，按项目批量读取最多 200 项业务方法和 HTTP API 的当前契约；核对本项目授权时可附启用的默认值声明，不包含员工值 |
| `POST /internal/capability/invocations` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `GET /internal/capability/projects/{projectCode}` | `reachai-capability-service` | `reachai-runtime-service`, `reachai-control-service` | No |
| `GET /internal/capability/projects/{projectCode}/semantics` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/projects/{projectCode}/semantics/upsert` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/projects/{projectCode}/semantics/disputes/{disputeId}/resolve` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/projects/{projectCode}/semantics/runtime-snapshot` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/input-default-policies/read`, `POST /internal/capability/input-default-policies/replace` | `reachai-capability-service` | `reachai-control-service` | No，Control 签名。按项目、来源种类与稳定引用读取可选的只读输入声明，替换时核对当前来源契约与声明修订。请求与结果均不包含员工个人值 |
| `GET /internal/capability/projects/by-id/{projectId}` | `reachai-capability-service` | `reachai-runtime-service`, `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/onboarding` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/projects/by-id/{projectId}/sdk-sync` | `reachai-capability-service` | `reachai-control-service` | No |
| `PUT /internal/capability/projects/by-id/{projectId}/ai-coding-access` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/embed/credentials` | `reachai-capability-service` | `reachai-control-service` | No |
| `PUT /internal/capability/embed/credentials/{id}/policy` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/embed/token/exchange/verify` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/tools` | `reachai-capability-service` | `reachai-runtime-service`, `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/readiness-facts` | `reachai-capability-service` | `reachai-control-service`, `reachai-runtime-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/modules` | `reachai-capability-service` | `reachai-control-service` | No，返回正式模块、业务方法与 HTTP API 的归属。方法附带启用状态、说明与来源契约核验结果。所有项目均返回按资产类型、标识匹配的语义领域证据，不参与授权或运行时范围 |
| `GET /internal/capability/projects/by-id/{projectId}/modules/scope` | `reachai-capability-service` | `reachai-control-service` | No，按资产来源标识读取主归属，排除引用和候选 |
| `GET /internal/capability/projects/by-id/{projectId}/modules/active-keys` | `reachai-capability-service` | `reachai-runtime-service` | No，只读项目有效模块键，在保存 Agent 配置的事务提交前校验 |
| `POST /internal/capability/projects/by-id/{projectId}/modules/{moduleKey}/archive` | `reachai-capability-service` | `reachai-control-service` | No，按修订依次申请归档检查、提交或取消。重新申请后旧修订失效 |
| `POST /internal/capability/projects/by-id/{projectId}/modules/create`、`POST /internal/capability/projects/by-id/{projectId}/modules/{moduleKey}/update` | `reachai-capability-service` | `reachai-control-service` | No，使用受验平台用户身份。创建稳定键，编辑时校验修订 |
| `POST /internal/capability/projects/by-id/{projectId}/modules/assign` | `reachai-capability-service` | `reachai-control-service` | No，受验平台用户按项目调整正式模块归属与跨模块引用 |
| `GET /internal/capability/projects/by-id/{projectId}/business-method-states` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/runtime/managed-executions` | `reachai-runtime-service` | `reachai-control-service` | No，`maxWallTimeSeconds` 与 `approvalTimeoutSeconds` 的计时规则见[托管执行](../ai-coding.md#managed-executor) |
| `GET /internal/runtime/managed-executions/{executionId}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/managed-executions/{executionId}/artifacts`, `GET /internal/runtime/managed-executions/{executionId}/artifacts/{artifactId}` | `reachai-runtime-service` | `reachai-control-service` | No；服务签名校验调用方 Control 与租户归属后读取托管执行产物清单或下载字节流 |
| `GET /internal/runtime/managed-executions/{executionId}/approval` | `reachai-runtime-service` | `reachai-control-service` | No；服务签名校验调用方 Control 与租户归属后读取当前待处理审批详情 |
| `POST /internal/runtime/managed-executions/{executionId}:cancel` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/managed-executions/{executionId}/approvals/{interactionId}:resolve` | `reachai-runtime-service` | `reachai-control-service` | No，仅任务发起人可决定当前待批操作，首次提交须有有效的 Worker 租约和令牌 |
| `POST /internal/runtime/a2a/executions`, `POST /internal/runtime/a2a/executions/{executionId}:cancel` | `reachai-runtime-service` | `reachai-control-service` | No；仅接收 Control 验签外部 A2A 调用方后签发的 `A2A_REMOTE_AGENT` 服务 HMAC 请求，执行或取消指定已发布 Agent 版本 |
| `POST /internal/runtime/managed-worker/executions/{executionId}:claim` | `reachai-runtime-service` | `managed-executor-worker` | No，返回执行时限 `maxWallTimeMs`、单次审批时限 `approvalTimeoutMs` 和累计等待上限 `approvalWaitBudgetMs`，后者为零或缺失时执行计时不中断 |
| `POST /internal/runtime/managed-worker/executions/{executionId}:heartbeat` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/managed-worker/executions/{executionId}/events:batch` | `reachai-runtime-service` | `managed-executor-worker` | No，`WAITING_APPROVAL` 回执含当前审批剩余时间 `approvalRemainingMs`，`APPROVAL_RESOLVED` 须匹配原 `approvalRequestId` |
| `GET /internal/runtime/managed-worker/executions/{executionId}/commands` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `PUT /internal/runtime/managed-worker/executions/{executionId}/artifacts/{artifactType}` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/managed-worker/executions/{executionId}:complete` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/projects/{projectId}/agent-supervisor/workflow-tools/attach` | `reachai-runtime-service` | `reachai-control-service` | No；精确 body HMAC 与项目 Key 派生身份，路径项目和签名租户参与校验；发布审计身份由 Runtime 派生 |
| `POST /internal/runtime/workflows/{id}/page-assistant/context`, `POST /internal/runtime/workflows/{id}/page-assistant/attach` | `reachai-runtime-service` | `reachai-control-service` | No；精确 body HMAC 与签名平台会话身份，签名租户须等于 Control 从 Workflow 推导的项目；同步须携带页面副驾驶修订或 `createTarget`（仅目标不存在时），发布者由签名用户派生 |
| `POST /internal/runtime/mcp/tool-executions` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/sandbox/admin` | `reachai-runtime-service` | `reachai-control-service` | No，仅 Control 签名的 PLATFORM_SESSION。OVERVIEW / CHECK / PROBE_IMAGE / POLICY / ENVIRONMENT / DELETE_ENVIRONMENT / EXECUTORS / EXECUTOR_CHANGE / EXECUTOR_OPTIONS / PLUGIN_TOOL_TEST / PLUGIN_DRAFT_TEST 的操作人与签名用户一致，配置写入必须匹配当前修订。两种插件调用只接收 Control 核对过的代码、输入和结果类型，在独立子进程中计算。已安装工具仅返回 `result`，草稿调试另返回 `runtime=PROCESS`、`elapsedMs` 和有长度限制的 `logs`。 |
| `POST /internal/runtime/office-files` | `reachai-runtime-service` | `reachai-control-service` | No，签名 EMBED_SESSION 的用户、租户及已验证会话的项目、助手、会话 ID、上下文代次共同限定 LIST / UPLOAD / DOWNLOAD / DELETE 及分享、收件箱和报表操作。接收时复制到当前会话，收件箱与报表归属见[办公文件](../agent.md#办公文件)。该端点的请求体上限为 6 MiB |
| `POST /internal/runtime/agents/chat-options` | `reachai-runtime-service` | `reachai-control-service` | No。Control 签名的 EMBED_SESSION 或 HOSTED_APP 身份。按有效项目助手或已授权的独立助手版本查询[嵌入对话选项](public-routes.md#嵌入对话选项)，不创建会话或执行工具 |
| `POST /internal/runtime/agents/active-input` | `reachai-runtime-service` | `reachai-control-service` | No；限已签名的 `EMBED_SESSION` 和信封顶层 `a2uiVersion="1.0"`。Control 从本会话当前代次的等待记录取交互 ID，Runtime 复核归属、版本、状态与有效期。[新卡片开关](public-routes.md)不影响在途交互的回查与续办。等待中返回 `uiRequest`。包含 `uiSubmit` 时只核对原提交与幂等键，匹配的终态返回 `receipt`，仅确认未被认领即已过期的输入返回 HTTP 410 和 `code=AGENT_INPUT_EXPIRED`，无匹配返回 404。不执行工具、召回记忆或恢复任务 |
| `POST /internal/runtime/agents/execute` | `reachai-runtime-service` | `reachai-control-service` | No；嵌入身份的签名 body 必须携带 Control 从可信业务会话派生的 `identity.projectCode`，缺失或与目标 Agent 项目不一致时拒绝 |
| `POST /internal/runtime/agents/execute/stream` | `reachai-runtime-service` | `reachai-control-service` | No；嵌入身份的签名 body 必须携带 Control 从可信业务会话派生的 `identity.projectCode`，缺失或与目标 Agent 项目不一致时拒绝 |
| `DELETE /internal/runtime/agents/sessions/{sessionId}` | `reachai-runtime-service` | `reachai-control-service` | No；嵌入会话必须携带含 `projectCode` 的签名 JSON body，Runtime 按业务系统、用户和会话校验；平台身份仍使用空 body |
| `GET /internal/runtime/session-retention/tenants/{tenantId}/policy` | `reachai-runtime-service` | `reachai-control-service` | No |
| `PUT /internal/runtime/session-retention/tenants/{tenantId}/policy` | `reachai-runtime-service` | `reachai-control-service` | No |
| `DELETE /internal/runtime/session-retention/tenants/{tenantId}/policy` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/session-retention/tenants/{tenantId}/sessions/{sessionId}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `PUT /internal/runtime/session-retention/tenants/{tenantId}/sessions/{sessionId}/legal-hold` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/session-retention/tenants/{tenantId}/sessions/{sessionId}/erase` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/session-retention/tenants/{tenantId}/owner-erasure` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/model/instances`, `GET /internal/model/instances/{id}` | `reachai-model-service` | `reachai-runtime-service`, `reachai-control-service` | No；Model 验证精确 body、原始路径和查询参数的服务 HMAC，持久化 nonce 防重放；Runtime 仅读列表，管理限 Control |
| `POST /model/media` | `reachai-model-service` | `reachai-runtime-service` | No，Workflow 媒体节点。服务签名绑定项目、操作和实例 |
| `POST /model/chat/probe` | `reachai-model-service` | `reachai-control-service` | No，Control 校验实例读取权限后发送测试样本 |
| `GET /model/catalog/governance`, `PUT /model/catalog/governance` | `reachai-model-service` | `reachai-control-service` | No，全局模型治理和项目限额 |
| `GET /internal/model/instance-prices` | `reachai-model-service` | `reachai-control-service` | No；服务 HMAC；只返回每百万 Token 输入/输出价格和币种，供 /usage 费用估算 |
| `POST /model/chat`, `POST /model/chat/stream/events` | `reachai-model-service` | `reachai-runtime-service`, `reachai-control-service` | No。服务间 HMAC 签名。请求使用 `toolChoice`，消息使用 `reasoningContent`、`toolCalls`、`toolCallId` 和 `imageUrls`。供应商字段名由模型适配器转换。 |
| `POST /model/embedding`, `POST /model/rerank` | `reachai-model-service` | `reachai-knowledge-service`, `reachai-runtime-service` | No；服务间 HMAC 签名的统一向量化与重排入口 |
| `GET /ai/actuator/health`, `GET /ai/actuator/info` | `reachai-knowledge-service` | `reachai-control-service` | No；Control 聚合健康检查与 Milvus/Docling 依赖探针（挂载于 Knowledge `/ai` context-path 下） |
| `GET /actuator/health` | `reachai-model-service` | `reachai-control-service` | No；Control 聚合健康检查探针 |
| `GET /internal/runtime/usage/employee-days`、`GET /internal/runtime/usage/employee-runs` | `reachai-runtime-service` | `reachai-control-service` | No，服务 HMAC 仅接受 Control。按项目与共同截止时间汇总员工逐日对话并分页返回运行元数据，排除对话正文 |
| `GET /internal/runtime/usage/model-references` | `reachai-runtime-service` | `reachai-control-service` | No，Control 签名和平台会话身份必需。按对象返回模型绑定与解析完整性，不返回配置正文。Control 按模型可见范围和 Agent、工作流项目读取权限分别过滤并去重，仅在模型列表显式请求 `includeReferences=true` 时附加结果 |
| `GET /internal/runtime/usage/model-tokens`, `GET /internal/runtime/usage/audit-runs` | `reachai-runtime-service` | `reachai-control-service` | No；服务 HMAC，仅接受 Control 调用；按天/人/系统/入口/模型汇总 Token，及审计导出用的运行明细（不含对话内容） |
| `GET /api/flow-evolution/overview`、`POST /api/flow-evolution/crystallize`、`PUT /api/flow-evolution/projects/{projectCode}/auto-draft` | `reachai-runtime-service` | `reachai-control-service` | No。统一要求受签名保护的平台会话，参数与权限见[流程改进](public-routes.md)。自动起草只保存待审草稿 |
| `POST /api/flow-evolution/sop/save-reviewed-draft` | `reachai-runtime-service` | `reachai-control-service` | No。Control 根据授权范围重新预览、核对确认和提案，签名提交受控草稿。Runtime 核对项目、活动版本及基础修订，在同一事务内保存工作副本和改进凭据 |
| `POST /api/flow-evolution/projects/{projectCode}/sop-samples`、`POST /api/flow-evolution/experience/{list,propose,review}` | `reachai-runtime-service` | `reachai-control-service` | No。要求 Control 平台会话签名，按授权项目取运行样本或处理执行经验。项目列表与写入命令位于签名正文，Runtime 根据实际采纳的动作重新核对提议 |
| `GET /internal/runtime/usage/decision-routes` | `reachai-runtime-service` | `reachai-control-service` | No；服务 HMAC，仅接受 Control 调用；按项目与时间窗统计业务助手使用推理、直达流程和普通对话的次数 |
| `POST /internal/knowledge/retrieval/query` | `reachai-knowledge-service` | `reachai-runtime-service` | No；仅接受 Runtime `WORKFLOW_KNOWLEDGE_RETRIEVAL` 精确 body HMAC 与持久化 nonce 防重放，项目执行传递可信 `executionProjectCode`，快捷问答新建模板附加 `expectedBaseId`。独立流程按已核验的 `RESOURCE` 知识库 ID 检索，独立外部库另查外发授权。SDK 继续核验固定授权。按目标知识库可见范围执行向量、关键词、混合或外部源检索（支持 `queries` 多查询 RRF 融合与 `contextWindowChunks` 0–3 相邻切片父上下文扩展去重） |
| `POST /internal/knowledge/workflow-write/text` | `reachai-knowledge-service` | `reachai-runtime-service` | No；仅接受 Runtime `WORKFLOW_KNOWLEDGE_WRITE` 精确 body HMAC 与持久化 nonce 防重放，校验同项目本地知识库后按内容摘要幂等快速返回或执行分阶段向量写入与单事务元数据原子替换 |
| `POST /internal/knowledge/documents/parse-ephemeral` | `reachai-knowledge-service` | `reachai-runtime-service` | No；仅接受 Runtime `WORKFLOW_DOCUMENT_PARSE` 精确 body HMAC 与持久化 nonce 防重放，无持久化解析（Docling / JavaFast）供 `DOCUMENT_EXTRACT` 二进制文档使用 |
| `POST /internal/knowledge/workflow-files/upload`, `GET /internal/knowledge/workflow-files/{workflowId}/{fileId}`, `DELETE /internal/knowledge/workflow-files/{workflowId}/{fileId}` | `reachai-knowledge-service` | `reachai-control-service`, `reachai-runtime-service` | No；仅接受 Control / Runtime `WORKFLOW_EPHEMERAL_FILE` 服务 HMAC 与持久化 nonce 防重放，工作流作用域临时文件（本地或 MinIO/S3 对象存储，≤12MB、登记 `knowledge_document_artifact_lifecycle` 24h TTL 自动回收、`reachai-file://` 引用校验归属） |
| `POST /internal/knowledge/personal-memories/events` | `reachai-knowledge-service` | `reachai-control-service` | No。签名正文的 `payloadJson` 必须包含 `ownerDomain`。投递序号决定新旧。新写入携带范围和修订，删除仍按序号覆盖旧的投影。 |
| `POST /internal/knowledge/personal-memories/query` | `reachai-knowledge-service` | `reachai-control-service` | No。Control 签名覆盖身份域 `ownerDomain` 和授权记录与发布序号的映射 `sourceVersions`。Knowledge 在向量化前过滤身份、状态、有效期和映射，只返回 ID。缺少映射时返回空候选和 `scoped=false`。 |
| `POST /internal/knowledge/personal-memories/owner-status` | `reachai-knowledge-service` | `reachai-control-service` | No。签名正文须包含所有者身份域 `ownerDomain` |
| `GET/POST/PUT/DELETE /internal/knowledge/console/biz-index/**` | `reachai-knowledge-service` | `reachai-control-service` | No；统一经 `KnowledgeInternalAuthFilter` 校验 Control 控制台服务 HMAC 与防重放 |
| `GET/POST /internal/knowledge/console/document-import/**` | `reachai-knowledge-service` | `reachai-control-service` | No；统一经 `KnowledgeInternalAuthFilter` 校验 Control 控制台服务 HMAC（含签名 Multipart 上传）与防重放。`knowledge-bases/{code}/recent-jobs` 对应控制台 `GET /api/knowledge/bases/{code}/import-jobs`，按创建者、租户、物理库和当前范围读取。`files/{fileId}/reparse-preview` 先生成待确认的替换任务，手动提交后才入库 |
| `POST /internal/knowledge/console/catalog/read` | `reachai-knowledge-service` | `reachai-control-service` | No；在同一只读事务内返回知识库详情、列表、文件、切片、统计、命中日志、依赖状态与外部知识源提供商 |
| `GET /internal/knowledge/console/document-import/personal-work` | `reachai-knowledge-service` | `reachai-control-service` | No。按签名平台身份和租户读取本人未结束及近 30 天结束的导入任务，重验知识库、物理集合及作用域。仅返回定位信息与状态。Control 核对当前读取与写入授权，原导入接口处理预览及入库 |
| `POST /internal/knowledge/console/catalog/settings/**` | `reachai-knowledge-service` | `reachai-control-service` | No；修订校验下原子预览与保存知识库设置（向量模型创建后锁定） |
| `POST/PUT/DELETE /internal/knowledge/console/{bases,external,files,chunks,retrieval}/**` | `reachai-knowledge-service` | `reachai-control-service` | No；Control 完成平台会话与资源范围鉴权后签名转发知识库创建/删除、外部源测试/更新、文件删除、切片改写（自动重向量化）/启停/重建向量与控制台检索测试 |
| `POST /internal/capability/project-removal` | `reachai-capability-service` | `reachai-control-service` | No，签名绑定操作者与系统 ID、编码，持锁复核资产并原子登记移除 |
| `POST /internal/capability/registry/enrollments` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/registry/project-requests/verify` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/knowledge/project-ingress/projects/{projectCode}/biz-index/{indexCode}/{declare,upsert,batch,delete,status,search}` | `reachai-knowledge-service` | `reachai-control-service` | No |

## 项目业务语义

Control 经内部签名调用，浏览器仅通过[管理端路由](public-routes.md)访问。写入来源由 Control 根据入口指定，操作人来自已验签身份。

- 概览返回板块、词典、业务对象、分歧、项目修订号、卡片总数、人工锁定数和未裁决数。传 `page`、`pageSize` 分页，支持按 `module`、`keyword` 或 `qualifiedNames` 过滤。每页最多 150 张。
- 管理端传 `projection=directory` 时，每页返回项目标识、修订号、分页信息和目录所需的能力标识、类型、锁定状态、板块、摘要、指标及页面定位字段。`acceptsObjects` 和 `providesObjects` 分别汇总卡片与全部用法的去重输入和输出，每项只含 `object` 和 `identifier`。空方向省略，参数名、提取路径、条件和证据仅供详情读取。板块名称优先按项目的业务板块标识解析。筛选和授权沿用完整读取。合并多页时核对项目、修订号与总数，读取不完整时不判定语义缺失。
- `upsert` 按板块和词条的 `key`、分歧的 `id`、卡片的 `qualifiedName` 合并。省略的项保留。每批最多 150 张，受内网签名请求体上限约束。重复内容不增加修订号。`AI` 跳过人工锁和已裁决分歧，回执列出 `skippedLockedCards`。`CONSOLE` 保存单张卡或词条时默认加锁，显式传 `humanLocked: false` 可解锁。
- `AI` 省略卡片字段时保留原值。回执 `updatedQualifiedNames` 列出实际写入的卡片，词典或板块单独变化时也应核对项目 `revision`。`cards[].usages` 每卡最多 64 项，按稳定 `key` 合并。省略用法或传空数组均不会删除原用法。明确移除时传卡片当前 `revision` 和 `removeUsageKeys`，同一批不能同时删除、更新同一用法。
- 每个提交的用法是完整对象，必须有 `key`、`title`、1–8 条 `evidence` 定位，可带 `description`、最多 16 个 `aliases`、最多 32 个 `fixedArgs` 键值和 32 个 `requiredArgs` 参数名。固定条件为字符串、数字或布尔值，不能与待补参数重复。参数路径以调用工具的真实输入为准，嵌套对象用点分隔，最多 4 层，如 `query.category`。每段以英文字母开头，只能包含英文字母、数字、下划线，最多 50 字符，整条路径最多 160 字符。不能引用凭据、数组下标或保留名。
- Capability 按项目批量读取已接纳且来源一致的业务方法和 HTTP API，校验本批用法的字段名、固定值类型和支持的枚举约束。它为每个提交的用法写入 `contractHash`，取业务方法调用契约或 HTTP 已接纳契约的摘要。未提交的用法保持原摘要。运行快照移除证据，Control 只采用匹配当前契约的用法。语义不能改变可调用范围、审批条件或原始参数契约。
- 项目 `objects` 按 `key` 增量合并，最多 500 个，沿用词条的人工锁。每个对象有 `name` 和 1–16 个 `identifiers`，可带 `aliases`、`domainKey` 和 `summary`。每个标识有唯一的对象内 `key` 和 `name`，可带 `description`，`lookupOnly` 表示仅用于局部查找。保留卡片和本批卡片引用的对象及标识必须仍然有效，包括 `fieldSemantics[].object` 引用的统计对象。`granularity` 和 `note` 分别说明粒度和口径。
- 卡片和用法各可声明最多 32 项 `accepts` 和 32 项 `provides`。每项填写 `object`、`identifier`，并附依据或继承所在卡片或用法的依据。输入 `parameter` 必须是非敏感标量或标记 `multiple` 的标量数组。输出 `path` 如 `data.list[].id`，行内 `labelPath` 提供候选名称，`whenField` 与 `whenValue` 成对限定类型。
- 卡片的 `accepts`、`provides` 和指标字段共享 `ioContractHash`。Capability 根据已接纳的业务方法调用契约或 HTTP 契约固定摘要。省略仍有效的数组保留旧摘要，明确清空传空数组。契约变化后必须一并核对并重新提交这些关联，避免部分更新使旧关联重新生效。未裁决分歧的 `qualifiedNames` 最多 150 项，命中的卡片和用法在运行快照中暂停输入输出关联和指标字段绑定，裁决不会自动锁定或改写这些卡片。
- `CONSOLE` 编辑卡片时，省略用法及输入输出声明会保留原关联及契约摘要。检索如何附带前置查询见[候选检索与复核](../agent.md#候选检索与复核)，取值、消歧、批量上限和完整性见[业务对象参数绑定](../agent.md#业务对象参数绑定)。
- 卡片的 `termKeys` 最多引用 200 个本项目词条标识。参数的 `argHints[].termKey` 也可引用词条。引用目标须已存在或同批登记。运行时按标识解析词名和别名参与召回，参数优先使用接口专用 `codeMap`，未填写时继承词条的对象型 `codeMapping`。未收录的指标与俗称可用 `coveredMetrics` 补充。管理目录的 `termKeys` 合并参数和指标字段的引用，编辑数据保留各自来源。运行快照保留指标字段内的 `termKey`，由 Control 在核对契约摘要后汇总。
- 板块 `pageKeys` 最多引用 64 个登记页面，卡片按 `pageLocations[].pageKey` 关联，可保留页内卡片标题、导航路径和操作说明。未登记位置仍可用板块 `pageRoutes` 或卡片 `routePath` 表达。Control 管理端概览和单卡查询附带当前项目的 `registeredPages`。运行时即使语义快照未变化，也从当前有效页面解析名称和路由。失效标识不会回退到同路径的其他页面。单独提供的路由仅在唯一匹配时标记为已登记。
- 人工裁决选择 `selectedOption`，可带 `resolutionNote`。管理端携带预览时的 `expectedRevision`。可同时传 `qualifiedNames` 将结论加入最多 150 张卡片的注意事项，或传 `glossaryEntry` 保存关联词条，两者均加锁。预览过期或关联目标已锁定时拒绝写入。裁决和关联变更在同一事务内提交。
- 运行快照包含板块、词典、已裁决结论以及以能力标识为键的卡片字典。传入的 `knownProjectId` 和 `knownRevision` 均相同且没有展示项时，只回传未变化标记与版本。项目存在展示项时仍要核对当前来源，契约可能在语义修订不变时失效。快照不授予能力，Control 仅向员工返回当前权限和发布范围内的工具语义。
- Runtime 调用 Control 的 `scoped-search` 时可传 `query` 或 `queries`，合计最多 5 个检索主题。结果增加 `projectSemantics` 和工具级 `semanticCard`。调用返回的 `_semanticContext` 与业务 `output` 同级。Control 返回完整业务结果。Runtime 发送给 Supervisor 的工具消息超过 64,000 字符时，仅将 `output` 替换为预览，标记 `truncated` 并提示缩小条件或分页，保留完整语义上下文。

### 页面展示项与精确取数路径

管理概览使用 `GET .../semantics?pageSize=0`。顶层 `displayItems` 独立于语义卡，完整保留没有对应接口的控件。卡片分页和 `projection=directory` 不重复传输项目清单。

| 字段 | 约定 |
|---|---|
| `key`、`title`、`purpose` | 项目内稳定标识、展示名称和用途。用途取 `VALUE`、`TREND`、`LIST`、`SUMMARY`、`YOY`、`MOM`、`TARGET`。同一页面、组件、用途、指标、聚合方式和范围的组合只登记一次。月份或筛选值的变化不创建新条目。 |
| `pageKey`、`routePath`、`pageTitle`、`component`、`module`、`batch` | 页面、组件、分析模块和批次，可选。路径限无查询参数的站内路径。登记页面的有效性由 Control 按当前项目重新确认。 |
| `termKey`、`object`、`unit`、`aggregation`、`scope` | 指标词条、统计对象、单位、聚合规则和范围。精确绑定必须引用项目中已登记的 METRIC。对象和单位与字段信息一致。`TARGET` 必须引用已由 `targetTermKey` 关联的目标指标，`VALUE` 不得引用该目标指标。 |
| `transform`、`formula` | 默认 `IDENTITY`。需要百分比换算或前端计算时可记录 `PERCENT`、`FORMULA`，后者须有公式说明。两者仅供管理端核对，不执行表达式。 |
| `status` | 上报可选 `PENDING`、`UNMAPPED`、`COMPUTED`、`MOCK`、`STATIC`、`CONFLICT`、`MAPPED`。读时发生契约、指标、字段或用法漂移会降为 `STALE`，未裁决的关联分歧降为 `CONFLICT`，附 `statusReason`。这些变化不覆盖原申报和证据。 |
| `sourceRevision`、`evidence`、`bindings` | 记录代码或资料修订、1–8 个依据定位和最多 12 条来源。每条来源用 `qualifiedName`、精确响应 `path`、可选 `usageKey` 和 `parameters` 标识，可附来源 `evidence`。 |

每条绑定最多 32 个参数，包含 `name`、`source` 和可选 `description`。参数须在对应契约中，且不能是敏感字段。`TIME` 对应指标字段的 `timeArg`，`FIXED` 对应指定用法的 `fixedArgs`，`UPSTREAM` 对应已登记的 `accepts`。其余来源为 `USER`、`PAGE`、`DEFAULT`。这些标记说明来源，不能替代调用时的条件、固定值校验或授权。页面条件不携带实际员工选择值。

只有 `MAPPED` 能投影为 `runtime-snapshot.cards[qualifiedName].displayItems[]`。每项须提供来源修订、展示依据、单一直接取值绑定及同一语义卡上相符的指标路径。Capability 核对已接纳且来源一致的只读契约，按业务方法 `metadata.resultSchema` 或 HTTP 成功 JSON 响应结构逐层核对路径和数值类型。字符串、无明确结构、冲突和含敏感字段的路径不能通过，应保留为待核项。服务写入 `assetKind`、`contractHash` 及反映指标、字段和用法的 `basisHash`。重新核对时明确提交当前依据、来源修订和完整绑定。旧契约摘要不会随标题或锁定状态的修改自动更新。

运行投影仅含条目展示信息、用途、口径、精确路径、用法、参数来源与调用契约摘要。项目清单、证据、源文件修订、审核状态和反向索引留在管理端。Control 仍须按当前工具授权、发布版本、有效用法和页面登记过滤。来源映射不确认员工的执行条件或真实业务结果，不接受客户端上报的执行成功标记。

管理概览在同一项目修订上重建 `displayIndex.byTerm[termKey]`、`byCapability[qualifiedName]` 和 `byField[qualifiedName][path]`，返回展示项标识列表。索引包含失效及待核关系以便追溯影响，状态以展示项为准。`displayCoverage` 的 `total`、`mapped`、`distinctMetrics`、`stale`、`conflicts` 分别统计已盘点数量、当前有效映射、去重指标、失效及冲突数。`known` 仅表示有盘点样本，空清单不能据此计算覆盖率。跨批次和模块对照时先按同一范围筛选清单。

沿用 `upsert`，每批最多 150 个展示项，累计最多 5,000 个。按 `key` 合并，省略字段保留，提交的绑定数组整体替换。`humanLocked` 沿用词条的人工锁规则。删除提交 `{ "key": "tile-id", "deleted": true }` 和顶层 `expectedRevision`。撤销时用新修订号重新提交已核对的原项。预览用 `preview=true`，按相同规则校验后返回拟变更的清单、索引、覆盖统计和当前修订号，不写库。提交前携带预览取得的 `expectedRevision`，不匹配时整批拒绝。回执列出 `updatedDisplayKeys`、`deletedDisplayKeys` 和 `skippedLockedDisplayItems`。

### 指标词条、对象视角和结果字段

接入时由开发者的 AI 编程工具按源码、产品资料和明确补充说明核实并上报，开发者负责口径质量。沿用上述 `upsert`、人工锁、分歧和修订号。平台校验结构、已接纳契约和引用关系，不读取业务仓库或为核对语义试调接口。

- 仅 `glossary[].category=METRIC` 允许填写 `unit`、`measureKind`（FLOW、STOCK、RATIO）、`changeMode`（PERCENTAGE_POINT、RELATIVE_PERCENT、ABSOLUTE）、`polarity`（HIGHER_BETTER、LOWER_BETTER、NEUTRAL）和 `objectKeys`（至多 64 个已登记对象）。注明度量类型时，百分点变化只允许比率。单位对应实际响应值。定义和公式仍用 `definition` 说明。
- 实际指标可用 `targetTermKey` 关联同一项目的另一目标值 METRIC。新增或更换目标时必须同时提供实际指标词条的 `evidence`，明确解除关联传 `null`。禁止循环引用。双方都标明的单位和度量类型须一致，双方均限定对象时至少有一个共同适用对象。该引用本身不能充当目标值。
- `objects[].perspectives` 每对象最多 32 个分析视角，包含对象内唯一的 `key`、`name` 和 1–64 个不重复的 `metricKeys`，可附至多 16 个 `aliases`。每个引用必须是本项目适用于该对象的 METRIC。词条与视角可附 1–8 条 `evidence`。运行快照移除证据。
- `cards[].fieldSemantics` 每卡最多 200 项。只有来源一致、可调用且声明 READ、READ_ONLY 或 NONE 的能力可用 `termKey` 绑定本项目 METRIC。字段须附 1–8 条 `evidence` 或继承卡片依据。若标明 `object`，指标须适用于该对象。两处均有 `unit` 时必须一致。指标 `path` 是相对响应根的唯一数值字段路径，如 `data.items[].amount`，最多 6 段、200 字符，中间数组用 `[]`。仅在绑定指标时可填以下时间或范围信息。
  - `timeGrain` 可选 DAY、MONTH、QUARTER、YEAR。`timeScope` 可选 PERIOD、CUMULATIVE、END、ROLLING。
  - `timePath`、`labelPath`、`scopePath` 分别表示时间、展示名和被统计实体的标识。可选 `reasonPath` 仅指向同一条记录中已登记的异动原因文本，禁止填入推测原因。这些路径都相对数值所在行对象，最多 3 段、120 字符，不含数组。结果路径每段以英文字母开头，可含英文字母、数字、下划线或连字符，每段至多 64 字符。禁止敏感字段和保留名。
  - `timeArg` 使用与用法相同的点分入参规则，如 `body.yearMonth`。平台校验已声明、非敏感、字符串或数值类型的标量入参。响应中的实际值和时间由运行时核对，同时声明 `timeArg` 与 `timePath` 时两者须一致。
- AI 增量提交词条或对象时省略的字段保留。更新 `perspectives` 和 `fieldSemantics` 时分别提交完整数组，明确清空传 `[]`。修改引用目标时会检查现存关联，包括未提交和人工锁定的卡片。有关联冲突时整批拒绝。

### 指标对象检查回执

AI 编程工具根据页面、分组、查询条件和响应标识核对每个指标字段。能证明具体统计对象时须填写 `fieldSemantics[].object`。总体或全网汇总可省略。`objectKeys` 仅限制适用范围，只有一个适用对象也不能单独证明字段归属。

仅检查本批 AI 明确提交的 `fieldSemantics` 中绑定 METRIC 且缺少 `object` 的字段。存在检查项时，`upsert` 返回 `metricObjectChecks`，含补齐数 `filledCount`、待核对数 `reviewCount`、是否截断 `truncated` 和 `items`。明细优先列待核对项，最多 50 条，每条含 `qualifiedName`、`path`、`termKey` 和 `action`。计数覆盖全批。核对提示不阻断合法上报。

| action | 触发条件与处理 |
| --- | --- |
| `FILLED` | 同卡片无条件 `provides.path` 精确匹配 `scopePath` 的完整路径，且对象和标识唯一、适用，无用法冲突或未裁决分歧。补齐字段并返回 `object`。数组的行指数组元素，如 `data.items[].summary.amount` 的 `scopePath=id` 对应 `data.items[].id`。无数组时相对于响应根。 |
| `VERIFY_OBJECT` | 有 `scopePath` 但未能确认唯一绑定。核对标识、行路径、用法及冲突。仅输入参数、仅用法级输出、条件输出或多层数组均不足以补齐。 |
| `VERIFY_SCOPE` | 无 `scopePath`，词条声明了适用对象。回查该字段是否按特定对象统计。已核实的总体值保持原状。 |

控制台保存、跳过的人工锁定卡片、未提交指标字段的摘要更新都不会触发补齐。新增关联仍须通过引用、证据、只读来源和 `ioContractHash` 校验，不改变授权范围。回执截断时，AI 编程工具应核对本批完整字段。
