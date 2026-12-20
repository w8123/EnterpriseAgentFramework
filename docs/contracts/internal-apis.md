# 内部 API

浏览器只调用 Control 公开入口，不直接访问下表中的服务地址。每个 owner 负责身份、项目、资源和当前修订校验；内部调用绑定精确请求体、签名、时间窗和 nonce。HTTP 路由本身不授予信任。

本清单保存接口、owner 与 consumer，具体执行语义见对应主题和实现（注：`reachai-knowledge-service` 配置了 `server.servlet.context-path=/ai`，跨服务物理 HTTP 请求路径需前置 `/ai`；`reachai-model-service` 直接挂载于根路径 `/`）。新增端点同步此表与内部接口检查器；已实现的兼容 transport 仍按服务间凭证保护。

| Contract | Owner service | Consumers | 浏览器直连 |
| --- | --- | --- | --- |
| `POST /internal/document/commands` | `reachai-document-service` | `reachai-control-service` | No。仅接收 Control 签名的身份、项目与文档命令。读写按所有者限制，版本冲突返回 409 |
| `POST /internal/runtime/documents/execute` | `reachai-runtime-service` | `reachai-control-service` | No。Control 签名校验精确请求体与用户身份。仅处理有效文档工作区，使用[通用文档助手](../agent.md) |
| `POST /internal/control/sdk-resource-grants/check` | `reachai-control-service` | `reachai-runtime-service` | No；仅接收 Runtime 对正文的精确签名，按项目 ID、编码、已发布资源别名和固定目标校验现行授权 |
| `POST /internal/model/project-generation`, `POST /internal/model/project-chat`, `POST /internal/model/project-chat/stream`, `POST /internal/model/project-embedding`, `POST /internal/model/project-rerank`, `POST /internal/model/project-media` | `reachai-model-service` | `reachai-control-service` | No；Control 精确签名，Model 核对实例状态、归属和模型类型 |
| `POST /internal/knowledge/project-ingress/projects/{project}/knowledge/search` | `reachai-knowledge-service` | `reachai-control-service` | No；Control 使用已验证项目身份签名，Knowledge 按授权的知识库数字 ID、项目或工作区可见范围释放证据（支持 `queries` 多查询 RRF 融合与 `contextWindowChunks` 相邻段落父上下文扩展） |
| `POST /internal/knowledge/project-ingress/projects/{project}/knowledge/resolve` | `reachai-knowledge-service` | `reachai-control-service` | No；Knowledge 核对实际库的项目、工作区与可读范围后返回数字 ID 和编码，供代码 Workflow 固定引用 |
| `POST /internal/runtime/workflow-releases/context`, `POST /internal/runtime/workflow-releases/publish` | `reachai-runtime-service` | `reachai-control-service` | No；签名的平台身份、匹配项目及完整发布快照摘要；Control 负责个人审批的一次消费 |
| `POST /internal/runtime/workflows/studio/read-only-trials` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/project-workflows/run`, `POST /internal/runtime/project-workflows/stream`, `POST /internal/runtime/project-workflows/start`, `GET /internal/runtime/project-workflows/executions/{executionId}`, `GET /internal/runtime/project-workflows/executions/{executionId}/trace`, `POST /internal/runtime/project-workflows/executions/query`, `POST /internal/runtime/project-workflows/executions/{executionId}/signal`, `POST /internal/runtime/project-workflows/executions/{executionId}/cancel`, `GET /internal/runtime/project-workflows/executions/{executionId}/checkpoints`, `GET /internal/runtime/project-workflows/executions/{executionId}/checkpoints/{checkpointId}`, `POST /internal/runtime/project-workflows/executions/{executionId}/state`, `POST /internal/runtime/project-workflows/executions/{executionId}/recover`, `POST /internal/runtime/project-workflows/executions/{executionId}/feedback`, `GET /internal/runtime/project-workflows/executions/{executionId}/feedback`, `POST /internal/runtime/project-workflows/executions/{executionId}/spans` | `reachai-runtime-service` | `reachai-control-service` | No；仅 Control 验签项目请求后签发的 `PROJECT_CREDENTIAL`，只允许执行本项目已发布快照并按项目和执行编号隔离挂起/恢复、业务单号查询、OTLP Trace/客户端 Span、步级检查点/断点/Time-Travel、反馈打分与取消 |
| `GET /internal/runtime/external-workflows/{workflowId}/parameters`, `POST /internal/runtime/external-workflows/{workflowId}/run`, `POST /internal/runtime/external-workflows/{workflowId}/stream`, `POST /internal/runtime/external-workflows/{workflowId}/start`, `GET /internal/runtime/external-workflows/{workflowId}/executions/{executionId}`, `GET /internal/runtime/external-workflows/{workflowId}/executions/{executionId}/trace`, `POST /internal/runtime/external-workflows/{workflowId}/executions/{executionId}/cancel` | `reachai-runtime-service` | `reachai-control-service` | No；仅 Control 验证单个 Workflow 外部 API 开关与 SHA-256 秘钥后签发的 `WORKFLOW_API_KEY`（`identityUserId` 严格绑定 `wf-api:{workflowId}`），只允许执行该工作流已发布快照并按 `workflowId` 隔离参数发现、查询、Trace、取消与幂等键 |
| `POST /internal/runtime/agent-config-drafts/sdk-dependencies` | `reachai-runtime-service` | `reachai-control-service` | No；签名的平台会话和项目范围，返回当前代码修订、模型绑定、Workflow 与方法引用，供接入工作台读取 |
| `GET /internal/runtime/skill-agent-bindings/{skillId}` | `reachai-runtime-service` | `reachai-control-service` | No；签名的平台会话，返回活跃 Agent 版本中对该 Skill 的精确版本锁定清单，Control 按当前账号 `agent:read` 项目范围过滤后呈现 |
| `POST /internal/runtime/agent-config-drafts/context`, `POST /internal/runtime/agent-config-drafts/versions`, `POST /internal/runtime/agent-config-drafts/save`, `POST /internal/runtime/agent-config-drafts/copy`, `POST /internal/runtime/agent-config-drafts/publication-context`, `POST /internal/runtime/agent-config-drafts/publish-approved` | `reachai-runtime-service` | `reachai-control-service` | No；要求签名的平台会话身份及匹配项目；审核发布固定 Workflow 版本 |
| `POST /internal/runtime/project-agent-config-drafts/context`, `POST /internal/runtime/project-agent-config-drafts/versions`, `POST /internal/runtime/project-agent-config-drafts/save`, `POST /internal/runtime/project-agent-config-drafts/publish` | `reachai-runtime-service` | `reachai-control-service` | No；仅已验证 AI Coding 项目 Key 派生的签名 `PROJECT_CREDENTIAL`，项目归属与修订原子校验；与平台会话入口隔离 |
| Runtime compatibility paths: `POST /api/runtime/debug-sessions`, `/stream`, `GET /{sessionId}`, `GET /by-creation-key/{key}`, `POST /{sessionId}/submit`, `/submit/stream`, `/cancel` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/control/page-actions` | `reachai-control-service` | `reachai-runtime-service` | No |
| `GET /internal/control/page-actions/lookup` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/page-action-effects/resolve` | `reachai-control-service` | `reachai-runtime-service` | No；Runtime HMAC 对请求体签名，仅返回当前仍有效的管理员动作效应审核 |
| `GET /internal/control/page-actions/{projectCode}/{pageKey}/{actionKey}` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/page-bridge/execute` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/page-bridge/resolve-context` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/prompts/resolve` | `reachai-control-service` | `reachai-runtime-service` | No。Runtime 对请求正文签名。按可信项目 ID 批量解析固定版本或 production 静态片段，供 Agent 工作要求和 GraphSpec LLM 节点发布校验与执行使用 |
| `POST /internal/control/agent-plugins/resolve` | `reachai-control-service` | `reachai-runtime-service` | No。仅接受 Runtime 签名的引用列表，核对已启用的插件标识、版本、SHA-256 和扩展项，仅返回匹配的 Agent 工具和消息事件声明。请求中不传会话、提问、回答或工具参数 |
| `POST /internal/control/automation-run-as/resolve` | `reachai-control-service` | `reachai-runtime-service` | No；按版本的执行授权人核实项目员工身份。预览时核验当前用户，运行时重新核验。要求员工账号时禁止回退 |
| `POST /internal/control/employee-business-tokens/resolve`, `POST /internal/control/employee-business-tokens/expired` | `reachai-control-service` | `reachai-runtime-service` | No；「用员工自己的令牌调用」：Runtime 每次为员工调用业务系统前（含令牌被拒后的重试）都问 Control 当前策略与令牌（员工登录时业务系统给的令牌经 AES-GCM 加密持久化至 `control_employee_business_token`，最长 7 天，退出登录或业务系统 401 拒绝时跨实例立即吊销）；答复不在 Runtime 缓存，不写日志；查询不可用时拒绝业务调用 |
| `POST /internal/runtime/workflows/ai-coding/page-assistant/smoke-test` | `reachai-runtime-service` | `reachai-control-service` | No；Control 验证页面令牌及 Workflow 项目权限后签名用户与请求体；Runtime 复核项目和会话，真实页面动作逐项确认 |
| `POST /internal/control/assistant-capabilities/scoped-search` | `reachai-control-service` | `reachai-runtime-service` | No，按 Agent 范围和员工授权检索，支持限量读取目录 |
| `POST /internal/control/assistant-capabilities/scoped-read-catalog` | `reachai-control-service` | `reachai-runtime-service` | No，只读评测目录同样受 Agent 范围限制 |
| `POST /internal/control/assistant-capabilities/scoped-call` | `reachai-control-service` | `reachai-runtime-service` | No，复核项目、能力范围、员工权限及本轮发布修订 |
| `POST /internal/control/assistant-pages/scoped-search` | `reachai-control-service` | `reachai-runtime-service` | No，按范围与嵌入会话筛选导航或动作，支持限量读取目录 |
| `POST /internal/control/assistant-pages/scoped-call` | `reachai-control-service` | `reachai-runtime-service` | No，分别验证导航与操作范围，复核会话、权限和审核修订 |
| `POST /internal/control/assistant-capabilities/search` | `reachai-control-service` | `reachai-runtime-service` | No，按员工 ACL 筛选，支持项目向量和重排模型 |
| `POST /internal/control/assistant-pages/search` | `reachai-control-service` | `reachai-runtime-service` | No，验证 Runtime 签名和嵌入会话，检索已审核的页面或动作 |
| `POST /internal/control/assistant-pages/call` | `reachai-control-service` | `reachai-runtime-service` | No，重验会话、权限、审核修订和契约，交给页面桥导航或操作 |
| `POST /internal/control/assistant-capabilities/read-catalog` | `reachai-control-service` | `reachai-runtime-service` | No；服务签名验证后按业务身份读取获准调用的只读能力目录，供项目评测生成问题 |
| `POST /internal/control/assistant-capabilities/call` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/agent-skills/resolve-execution` | `reachai-control-service` | `reachai-runtime-service` | No |
| `GET /internal/control/agent-skills/{skillId}/versions/{versionId}` | `reachai-control-service` | `reachai-runtime-service` | No |
| `GET /internal/control/agent-skills/{skillId}/versions/{versionId}/package` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/managed-executions/events` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/a2a-hub/delegations/message:send` | `reachai-control-service` | `reachai-runtime-service` | No；Runtime 发起 A2A 外呼委派时经服务签名交由 Control A2A Hub 校验目标伙伴授权与出站凭证 |
| `GET /internal/runtime/page-workbench/workflow-node-types` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/page-workbench/projects/{projectCode}/workflow-drafts` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/page-workbench/projects/{projectCode}/workflows/{workflowId}/deliver` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/page-workbench/projects/{projectCode}/published` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/page-workbench/projects/{projectCode}/release-readiness` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/page-workbench/projects/{projectCode}/execution-readiness` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/runops/workflow-candidates/drafts` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/runops/traces/{traceId}/replay` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/workflow-approvals/query`, `POST /internal/runtime/workflow-approvals/{interactionId}/decision` | `reachai-runtime-service` | `reachai-control-service` | No；签名的平台会话身份（审批人运行时用户）+ 签名请求体里的账号名、角色与项目范围；只记录决定，流程由发起人自己的会话继续 |
| `GET /internal/runtime/workflow-approvals/{interactionId}/runner-status` | `reachai-runtime-service` | `reachai-control-service` | No；Control 先校验调用者拥有该会话，Runtime 再按会话（及用户）匹配 |
| `POST /internal/runtime/workflow-approvals/{interactionId}/webhook-decision` | `reachai-runtime-service` | `reachai-control-service` | No；Control 经 `WORKFLOW_API_KEY`（`wf-approval:{interactionId}`）转发外部 IM 回调原始内容与头，Runtime 使用该审批会话加密密钥校验时间戳 HMAC-SHA256 签名并幂等记录审批决定 |
| `GET /internal/runtime/automations/page` | `reachai-runtime-service` | `reachai-control-service` | No，按租户与项目分页查询计划、最近运行、排队与待核对数量 |
| `GET /internal/runtime/automations/{automationKey}/scope` | `reachai-runtime-service` | `reachai-control-service` | No，仅供 Control 核对项目权限和修订号 |
| `POST /internal/runtime/automations/preview` | `reachai-runtime-service` | `reachai-control-service` | No，校验目标、时间和当前账号，不调用执行目标 |
| `GET /internal/runtime/automations/{automationKey}/occurrences/page` | `reachai-runtime-service` | `reachai-control-service` | No，按状态分页读取运行与尝试 |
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
| `POST /internal/runtime/console-capability-invocations`, `GET /internal/runtime/console-capability-invocations/{invocationId}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/http-api-connections`, `PUT /internal/runtime/http-api-connections`, `PUT /internal/runtime/http-api-connections/project-default`, `POST /internal/runtime/http-api-connections/override-removals` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/capability/api-market/entries`, `/entries/{entryKey}`, `/stats`, `/categories`, `/sources`, `/integrations`, `/integrations/{id}` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/api-market/entries/{entryKey}/integrations`, `PUT /internal/capability/api-market/integrations/{id}/status` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/runtime/http-api-invocations`, `GET /internal/runtime/http-api-invocations/{invocationId}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/agent-tool-references` | `reachai-runtime-service` | `reachai-capability-service` | No |
| `GET /internal/runtime/http-egress-hosts` | `reachai-runtime-service` | `reachai-capability-service` | No |
| `GET /internal/runtime/workflows/credentials/{id}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/capability/health` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/http-apis/{apiId}/execution-context` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `GET /internal/capability/http-apis`, `GET /internal/capability/http-apis/{id}`, `GET /internal/capability/http-apis/{id}/identity`, `POST /internal/capability/http-apis/{id}/accept` | `reachai-capability-service` | `reachai-control-service` | No；服务 HMAC 保护的 HTTP API 目录读取、身份元数据核对与管理员接纳确认 |
| `POST /internal/capability/business-methods/{qualifiedName}/execution-context` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `GET /internal/capability/business-methods`, `GET /internal/capability/business-methods/{name}`, `GET /internal/capability/business-methods/{name}/invocation-context` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/business-capabilities/projects/{projectId}/classification/{subjectType}`, `PUT /internal/capability/business-capabilities/projects/{projectId}/classification/{subjectType}`, `GET /internal/capability/business-capabilities/projects/{projectId}/classification/{subjectType}/assignments`, `GET /internal/capability/business-capabilities/projects/{projectId}/subjects/{subjectType}/{subjectId}/classification` | `reachai-capability-service` | `reachai-control-service` | No；项目业务能力分类状态与主体归属读写 |
| `GET /internal/capability/business-capabilities/projects/{projectId}/groups`, `POST /internal/capability/business-capabilities/projects/{projectId}/groups`, `PUT /internal/capability/business-capabilities/projects/{projectId}/groups/{groupId}` | `reachai-capability-service` | `reachai-control-service` | No；项目业务能力分组目录管理 |
| `GET /internal/capability/tools/{qualifiedName}` | `reachai-capability-service` | `reachai-control-service`, `reachai-runtime-service` | No |
| `POST /internal/capability/invocations` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `POST /internal/capability/tools/{qualifiedName}/execute` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `GET /internal/capability/projects/{projectCode}` | `reachai-capability-service` | `reachai-runtime-service`, `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}` | `reachai-capability-service` | `reachai-runtime-service`, `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/onboarding` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/projects/by-id/{projectId}/sdk-sync` | `reachai-capability-service` | `reachai-control-service` | No |
| `PUT /internal/capability/projects/by-id/{projectId}/ai-coding-access` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/embed/credentials` | `reachai-capability-service` | `reachai-control-service` | No |
| `PUT /internal/capability/embed/credentials/{id}/policy` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/embed/token/exchange/verify` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/tools` | `reachai-capability-service` | `reachai-runtime-service`, `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/readiness-facts` | `reachai-capability-service` | `reachai-control-service`, `reachai-runtime-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/capability-labels` | `reachai-capability-service` | `reachai-control-service` | No，按项目读取已接纳的业务方法和 HTTP API 的标识、标题及正式分类 |
| `GET /internal/capability/projects/by-id/{projectId}/business-method-states` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/runtime/managed-executions` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/managed-executions/{executionId}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/managed-executions/{executionId}/artifacts`, `GET /internal/runtime/managed-executions/{executionId}/artifacts/{artifactId}` | `reachai-runtime-service` | `reachai-control-service` | No；服务签名校验调用方 Control 与租户归属后读取托管执行产物清单或下载字节流 |
| `GET /internal/runtime/managed-executions/{executionId}/approval` | `reachai-runtime-service` | `reachai-control-service` | No；服务签名校验调用方 Control 与租户归属后读取当前待处理审批详情 |
| `POST /internal/runtime/managed-executions/{executionId}:cancel` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/managed-executions/{executionId}/approvals/{interactionId}:resolve` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/a2a/executions`, `POST /internal/runtime/a2a/executions/{executionId}:cancel` | `reachai-runtime-service` | `reachai-control-service` | No；仅接收 Control 验签外部 A2A 调用方后签发的 `A2A_REMOTE_AGENT` 服务 HMAC 请求，执行或取消指定已发布 Agent 版本 |
| `POST /internal/runtime/managed-worker/executions/{executionId}:claim` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/managed-worker/executions/{executionId}:heartbeat` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/managed-worker/executions/{executionId}/events:batch` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `GET /internal/runtime/managed-worker/executions/{executionId}/commands` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `PUT /internal/runtime/managed-worker/executions/{executionId}/artifacts/{artifactType}` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/managed-worker/executions/{executionId}:complete` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/projects/{projectId}/agent-supervisor/workflow-tools/attach` | `reachai-runtime-service` | `reachai-control-service` | No；精确 body HMAC 与项目 Key 派生身份，路径项目和签名租户参与校验；发布审计身份由 Runtime 派生 |
| `POST /internal/runtime/workflows/{id}/page-assistant/context`, `POST /internal/runtime/workflows/{id}/page-assistant/attach` | `reachai-runtime-service` | `reachai-control-service` | No；精确 body HMAC 与签名平台会话身份，签名租户须等于 Control 从 Workflow 推导的项目；同步须携带页面副驾驶修订或 `createTarget`（仅目标不存在时），发布者由签名用户派生 |
| `POST /internal/runtime/mcp/tool-executions` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/sandbox/admin` | `reachai-runtime-service` | `reachai-control-service` | No，仅 Control 签名的 PLATFORM_SESSION。OVERVIEW / CHECK / PROBE_IMAGE / POLICY / ENVIRONMENT / DELETE_ENVIRONMENT / EXECUTORS / EXECUTOR_CHANGE / EXECUTOR_OPTIONS / PLUGIN_TOOL_TEST / PLUGIN_DRAFT_TEST 的操作人与签名用户一致，配置写入必须匹配当前修订。两种插件调用只接收 Control 核对过的代码、输入和结果类型，在独立子进程中计算。已安装工具仅返回 `result`，草稿调试另返回 `runtime=PROCESS`、`elapsedMs` 和有长度限制的 `logs`。 |
| `POST /internal/runtime/office-files` | `reachai-runtime-service` | `reachai-control-service` | No，签名 EMBED_SESSION 的用户、租户及已验证会话的项目、助手、会话 ID、上下文代次共同限定 LIST / UPLOAD / DOWNLOAD / DELETE 及分享、收件箱和报表操作。接收时复制到当前会话，收件箱与报表归属见[办公文件](../agent.md#办公文件)。该端点的请求体上限为 6 MiB |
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
| `POST /model/chat`, `POST /model/chat/stream/events` | `reachai-model-service` | `reachai-runtime-service`, `reachai-control-service` | No；服务间 HMAC 签名的统一对话与流式事件推理入口 |
| `POST /model/embedding`, `POST /model/rerank` | `reachai-model-service` | `reachai-knowledge-service`, `reachai-runtime-service` | No；服务间 HMAC 签名的统一向量化与重排入口 |
| `GET /ai/actuator/health`, `GET /ai/actuator/info` | `reachai-knowledge-service` | `reachai-control-service` | No；Control 聚合健康检查与 Milvus/Docling 依赖探针（挂载于 Knowledge `/ai` context-path 下） |
| `GET /actuator/health` | `reachai-model-service` | `reachai-control-service` | No；Control 聚合健康检查探针 |
| `GET /internal/runtime/usage/employee-days`、`GET /internal/runtime/usage/employee-runs` | `reachai-runtime-service` | `reachai-control-service` | No，服务 HMAC 仅接受 Control。按项目与共同截止时间汇总员工逐日对话并分页返回运行元数据，排除对话正文 |
| `GET /internal/runtime/usage/model-tokens`, `GET /internal/runtime/usage/audit-runs` | `reachai-runtime-service` | `reachai-control-service` | No；服务 HMAC，仅接受 Control 调用；按天/人/系统/入口/模型汇总 Token，及审计导出用的运行明细（不含对话内容） |
| `GET /internal/runtime/usage/decision-routes` | `reachai-runtime-service` | `reachai-control-service` | No；服务 HMAC，仅接受 Control 调用；按项目与时间窗统计业务助手使用推理、直达流程和普通对话的次数 |
| `POST /internal/knowledge/retrieval/query` | `reachai-knowledge-service` | `reachai-runtime-service` | No；仅接受 Runtime `WORKFLOW_KNOWLEDGE_RETRIEVAL` 精确 body HMAC 与持久化 nonce 防重放，普通执行传递可信 `executionProjectCode`，快捷问答新建模板附加 `expectedBaseId`。SDK 继续核验固定授权。按目标知识库可见范围（`PROJECT` / `WORKSPACE` / `SHARED`）执行向量、关键词、混合或外部源检索（支持 `queries` 多查询 RRF 融合与 `contextWindowChunks` 0–3 相邻切片父上下文扩展去重） |
| `POST /internal/knowledge/workflow-write/text` | `reachai-knowledge-service` | `reachai-runtime-service` | No；仅接受 Runtime `WORKFLOW_KNOWLEDGE_WRITE` 精确 body HMAC 与持久化 nonce 防重放，校验同项目本地知识库后按内容摘要幂等快速返回或执行分阶段向量写入与单事务元数据原子替换 |
| `POST /internal/knowledge/documents/parse-ephemeral` | `reachai-knowledge-service` | `reachai-runtime-service` | No；仅接受 Runtime `WORKFLOW_DOCUMENT_PARSE` 精确 body HMAC 与持久化 nonce 防重放，无持久化解析（Docling / JavaFast）供 `DOCUMENT_EXTRACT` 二进制文档使用 |
| `POST /internal/knowledge/workflow-files/upload`, `GET /internal/knowledge/workflow-files/{workflowId}/{fileId}`, `DELETE /internal/knowledge/workflow-files/{workflowId}/{fileId}` | `reachai-knowledge-service` | `reachai-control-service`, `reachai-runtime-service` | No；仅接受 Control / Runtime `WORKFLOW_EPHEMERAL_FILE` 服务 HMAC 与持久化 nonce 防重放，工作流作用域临时文件（本地或 MinIO/S3 对象存储，≤12MB、登记 `knowledge_document_artifact_lifecycle` 24h TTL 自动回收、`reachai-file://` 引用校验归属） |
| `POST /internal/knowledge/personal-memories/events` | `reachai-knowledge-service` | `reachai-control-service` | No |
| `POST /internal/knowledge/personal-memories/query` | `reachai-knowledge-service` | `reachai-control-service` | No |
| `POST /internal/knowledge/personal-memories/owner-status` | `reachai-knowledge-service` | `reachai-control-service` | No |
| `GET/POST/PUT/DELETE /internal/knowledge/console/biz-index/**` | `reachai-knowledge-service` | `reachai-control-service` | No；统一经 `KnowledgeInternalAuthFilter` 校验 Control 控制台服务 HMAC 与防重放 |
| `GET/POST /internal/knowledge/console/document-import/**` | `reachai-knowledge-service` | `reachai-control-service` | No；统一经 `KnowledgeInternalAuthFilter` 校验 Control 控制台服务 HMAC（含签名 Multipart 上传）与防重放。`knowledge-bases/{code}/recent-jobs` 对应控制台 `GET /api/knowledge/bases/{code}/import-jobs`，按创建者、租户、物理库和当前范围读取。`files/{fileId}/reparse-preview` 先生成待确认的替换任务，手动提交后才入库 |
| `POST /internal/knowledge/console/catalog/read` | `reachai-knowledge-service` | `reachai-control-service` | No；在同一只读事务内返回知识库详情、列表、文件、切片、统计、命中日志、依赖状态与外部知识源提供商 |
| `POST /internal/knowledge/console/catalog/settings/**` | `reachai-knowledge-service` | `reachai-control-service` | No；修订校验下原子预览与保存知识库设置（向量模型创建后锁定） |
| `POST/PUT/DELETE /internal/knowledge/console/{bases,external,files,chunks,retrieval}/**` | `reachai-knowledge-service` | `reachai-control-service` | No；Control 完成平台会话与资源范围鉴权后签名转发知识库创建/删除、外部源测试/更新、文件删除、切片改写（自动重向量化）/启停/重建向量与控制台检索测试 |
| `POST /internal/capability/registry/enrollments` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/registry/project-requests/verify` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/knowledge/project-ingress/projects/{projectCode}/biz-index/{indexCode}/{upsert,batch,delete}` | `reachai-knowledge-service` | `reachai-control-service` | No |
