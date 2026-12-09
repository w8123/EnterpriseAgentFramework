# 内部 API

浏览器只调用 Control 公开入口，不直接访问下表中的服务地址。每个 owner 负责身份、项目、资源和当前修订校验；内部调用绑定精确请求体、签名、时间窗和 nonce。HTTP 路由本身不授予信任。

本清单保存接口、owner 与 consumer，具体执行语义见对应主题和实现。新增端点同步此表与内部接口检查器；已实现的兼容 transport 仍按服务间凭证保护。

| Contract | Owner service | Consumers | 浏览器直连 |
| --- | --- | --- | --- |
| `POST /internal/control/sdk-resource-grants/check` | `reachai-control-service` | `reachai-runtime-service` | No；仅接收 Runtime 对正文的精确签名，按项目 ID、编码、已发布资源别名和固定目标校验现行授权 |
| `POST /internal/model/project-generation` | `reachai-model-service` | `reachai-control-service` | No；Control 精确签名，Model 核对实例状态、归属和模型类型 |
| `POST /internal/knowledge/project-ingress/projects/{project}/knowledge/search` | `reachai-knowledge-service` | `reachai-control-service` | No；Control 使用已验证项目身份签名，Knowledge 按授权的知识库数字 ID、项目或工作区、ALL_CALLERS 及当前文件权限释放证据 |
| `POST /internal/knowledge/project-ingress/projects/{project}/knowledge/resolve` | `reachai-knowledge-service` | `reachai-control-service` | No；Knowledge 核对实际库的项目、工作区、可读范围后返回数字 ID 和编码，供代码 Workflow 固定引用 |
| `POST /internal/runtime/workflow-releases/context`, `POST /internal/runtime/workflow-releases/publish` | `reachai-runtime-service` | `reachai-control-service` | No；签名的平台身份、匹配项目及完整发布快照摘要；Control 负责个人审批的一次消费 |
| `POST /internal/runtime/workflows/studio/read-only-trials` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/project-workflows/run`, `POST /internal/runtime/project-workflows/stream`, `POST /internal/runtime/project-workflows/start`, `GET /internal/runtime/project-workflows/executions/{executionId}`, `GET /internal/runtime/project-workflows/executions/{executionId}/trace`, `POST /internal/runtime/project-workflows/executions/query`, `POST /internal/runtime/project-workflows/executions/{executionId}/signal`, `POST /internal/runtime/project-workflows/executions/{executionId}/cancel` | `reachai-runtime-service` | `reachai-control-service` | No；仅 Control 验签项目请求后签发的 `PROJECT_CREDENTIAL`，只允许执行本项目已发布快照并按项目和执行编号隔离挂起/恢复、业务单号查询、OTLP Trace 读取与取消 |
| `GET /internal/runtime/external-workflows/{workflowId}/parameters`, `POST /internal/runtime/external-workflows/{workflowId}/run`, `POST /internal/runtime/external-workflows/{workflowId}/stream`, `POST /internal/runtime/external-workflows/{workflowId}/start`, `GET /internal/runtime/external-workflows/{workflowId}/executions/{executionId}`, `GET /internal/runtime/external-workflows/{workflowId}/executions/{executionId}/trace`, `POST /internal/runtime/external-workflows/{workflowId}/executions/{executionId}/cancel` | `reachai-runtime-service` | `reachai-control-service` | No；仅 Control 验证单个 Workflow 外部 API 开关与 SHA-256 秘钥后签发的 `WORKFLOW_API_KEY`（`identityUserId` 严格绑定 `wf-api:{workflowId}`），只允许执行该工作流已发布快照并按 `workflowId` 隔离参数发现、查询、Trace、取消与幂等键 |
| `POST /internal/runtime/agent-config-drafts/sdk-dependencies` | `reachai-runtime-service` | `reachai-control-service` | No；签名的平台会话和项目范围，返回当前代码修订、模型绑定、Workflow 与方法引用，供接入工作台读取 |
| `GET /internal/runtime/skill-agent-bindings/{skillId}` | `reachai-runtime-service` | `reachai-control-service` | No；签名的平台会话，返回活跃 Agent 版本中对该 Skill 的精确版本锁定清单，Control 按当前账号 `agent:read` 项目范围过滤后呈现 |
| `POST /internal/runtime/agent-config-drafts/context`, `POST /internal/runtime/agent-config-drafts/versions`, `POST /internal/runtime/agent-config-drafts/save`, `POST /internal/runtime/agent-config-drafts/copy`, `POST /internal/runtime/agent-config-drafts/publish`, `POST /internal/runtime/agent-config-drafts/publication-context`, `POST /internal/runtime/agent-config-drafts/publish-approved` | `reachai-runtime-service` | `reachai-control-service` | No；要求签名的平台会话身份及匹配项目；审核发布固定 Workflow 版本 |
| `POST /internal/runtime/project-agent-config-drafts/context`, `POST /internal/runtime/project-agent-config-drafts/versions`, `POST /internal/runtime/project-agent-config-drafts/save`, `POST /internal/runtime/project-agent-config-drafts/publish` | `reachai-runtime-service` | `reachai-control-service` | No；仅已验证 AI Coding 项目 Key 派生的签名 `PROJECT_CREDENTIAL`，项目归属与修订原子校验；与平台会话入口隔离 |
| Runtime compatibility paths: `POST /api/runtime/debug-sessions`, `/stream`, `GET /{sessionId}`, `POST /{sessionId}/submit`, `/submit/stream`, `/cancel` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/control/page-actions` | `reachai-control-service` | `reachai-runtime-service` | No |
| `GET /internal/control/page-actions/lookup` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/page-action-effects/resolve` | `reachai-control-service` | `reachai-runtime-service` | No；Runtime HMAC 对请求体签名，仅返回当前仍有效的管理员动作效应审核 |
| `GET /internal/control/page-actions/{projectCode}/{pageKey}/{actionKey}` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/page-bridge/execute` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/page-bridge/resolve-context` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/automation-run-as/resolve` | `reachai-control-service` | `reachai-runtime-service` | No；每次自动化运行前，Control 按保存人的运行时用户映射和业务账号状态返回员工身份，查不到时 Runtime 用服务账号 |
| `POST /internal/control/employee-business-tokens/resolve`, `POST /internal/control/employee-business-tokens/expired` | `reachai-control-service` | `reachai-runtime-service` | No；「用员工自己的令牌调用」：Runtime 每次为员工调用业务系统前（含令牌被拒后的重试）都问 Control 当前策略与令牌（员工登录时业务系统给的令牌经 AES-GCM 加密持久化至 `control_employee_business_token`，最长 7 天，退出登录或业务系统 401 拒绝时跨实例立即吊销）；答复不在 Runtime 缓存，不写日志；查询不可用时拒绝业务调用 |
| `POST /internal/runtime/workflows/ai-coding/page-assistant/smoke-test` | `reachai-runtime-service` | `reachai-control-service` | No；Control 验证页面令牌及 Workflow 项目权限后签名用户与请求体；Runtime 复核项目和会话，真实页面动作逐项确认 |
| `POST /internal/control/assistant-capabilities/search` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/assistant-capabilities/read-catalog` | `reachai-control-service` | `reachai-runtime-service` | No；服务签名验证后按业务身份读取获准调用的只读能力目录，供项目评测生成问题 |
| `POST /internal/control/assistant-capabilities/call` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/agent-skills/resolve-execution` | `reachai-control-service` | `reachai-runtime-service` | No |
| `GET /internal/control/agent-skills/{skillId}/versions/{versionId}` | `reachai-control-service` | `reachai-runtime-service` | No |
| `GET /internal/control/agent-skills/{skillId}/versions/{versionId}/package` | `reachai-control-service` | `reachai-runtime-service` | No |
| `POST /internal/control/managed-executions/events` | `reachai-control-service` | `reachai-runtime-service` | No |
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
| `POST /internal/capability/business-methods/{qualifiedName}/execution-context` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `GET /internal/capability/business-methods`, `GET /internal/capability/business-methods/{name}` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/business-methods/summary` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/tools/{qualifiedName}` | `reachai-capability-service` | `reachai-control-service`, `reachai-runtime-service` | No |
| `POST /internal/capability/invocations` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `POST /internal/capability/tools/{qualifiedName}/execute` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `GET /internal/capability/projects/{projectCode}` | `reachai-capability-service` | `reachai-runtime-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}` | `reachai-capability-service` | `reachai-runtime-service`, `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/onboarding` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/projects/by-id/{projectId}/sdk-sync` | `reachai-capability-service` | `reachai-control-service` | No |
| `PUT /internal/capability/projects/by-id/{projectId}/ai-coding-access` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/embed/credentials` | `reachai-capability-service` | `reachai-control-service` | No |
| `PUT /internal/capability/embed/credentials/{id}/policy` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/embed/token/exchange/verify` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/tools` | `reachai-capability-service` | `reachai-runtime-service`, `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/readiness-facts` | `reachai-capability-service` | `reachai-control-service` | No |
| `GET /internal/capability/projects/by-id/{projectId}/business-method-states` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/runtime/managed-executions` | `reachai-runtime-service` | `reachai-control-service` | No |
| `GET /internal/runtime/managed-executions/{executionId}` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/managed-executions/{executionId}:cancel` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/managed-executions/{executionId}/approvals/{interactionId}:resolve` | `reachai-runtime-service` | `reachai-control-service` | No |
| `POST /internal/runtime/managed-worker/executions/{executionId}:claim` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/managed-worker/executions/{executionId}:heartbeat` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/managed-worker/executions/{executionId}/events:batch` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `GET /internal/runtime/managed-worker/executions/{executionId}/commands` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `PUT /internal/runtime/managed-worker/executions/{executionId}/artifacts/{artifactType}` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/managed-worker/executions/{executionId}:complete` | `reachai-runtime-service` | `managed-executor-worker` | No |
| `POST /internal/runtime/projects/{projectId}/agent-supervisor/workflow-tools/attach` | `reachai-runtime-service` | `reachai-control-service` | No；精确 body HMAC 与项目 Key 派生身份，路径项目和签名租户参与校验；发布审计身份由 Runtime 派生 |
| `POST /internal/runtime/workflows/{id}/page-assistant/context`, `POST /internal/runtime/workflows/{id}/page-assistant/attach` | `reachai-runtime-service` | `reachai-control-service` | No；精确 body HMAC 与签名平台会话身份，签名租户须等于 Control 从 Workflow 推导的项目；同步须携带页面副驾驶修订或 `createTarget`（仅目标不存在时），发布者由签名用户派生 |
| `POST /internal/runtime/mcp/tool-executions` | `reachai-runtime-service` | `reachai-control-service` | No |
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
| `GET /internal/model/instance-prices` | `reachai-model-service` | `reachai-control-service` | No；服务 HMAC；只返回每百万 Token 输入/输出价格和币种，供 /usage 费用估算 |
| `GET /internal/runtime/usage/model-tokens`, `GET /internal/runtime/usage/audit-runs` | `reachai-runtime-service` | `reachai-control-service` | No；服务 HMAC，仅接受 Control 调用；按天/人/系统/入口/模型汇总 Token，及审计导出用的运行明细（不含对话内容） |
| `GET /internal/runtime/usage/decision-routes` | `reachai-runtime-service` | `reachai-control-service` | No；服务 HMAC，仅接受 Control 调用；按项目与时间窗统计业务助手使用推理、直达流程和普通对话的次数 |
| `POST /internal/knowledge/retrieval/query` | `reachai-knowledge-service` | `reachai-runtime-service` | No；仅受验 `identityDomain=PLATFORM` 放行平台级文件 ACL，裸用户 ID 与业务项目域（`PROJECT:<code>`）保持 fail-closed |
| `POST /internal/knowledge/workflow-write/text` | `reachai-knowledge-service` | `reachai-runtime-service` | No；仅接受 Runtime `WORKFLOW_KNOWLEDGE_WRITE` 精确 body HMAC 与持久化 nonce 防重放，校验同项目本地知识库后按内容摘要幂等快速返回或执行分阶段向量写入与单事务元数据原子替换 |
| `POST /internal/knowledge/documents/parse-ephemeral` | `reachai-knowledge-service` | `reachai-runtime-service` | No；仅接受 Runtime `WORKFLOW_DOCUMENT_PARSE` 精确 body HMAC 与持久化 nonce 防重放，无持久化解析（Docling / JavaFast）供 `DOCUMENT_EXTRACT` 二进制文档使用 |
| `POST /internal/knowledge/workflow-files/upload`, `GET /internal/knowledge/workflow-files/{workflowId}/{fileId}`, `DELETE /internal/knowledge/workflow-files/{workflowId}/{fileId}` | `reachai-knowledge-service` | `reachai-control-service`, `reachai-runtime-service` | No；仅接受 Control / Runtime `WORKFLOW_EPHEMERAL_FILE` 服务 HMAC 与持久化 nonce 防重放，工作流作用域临时文件（本地或 MinIO/S3 对象存储，≤12MB、登记 `knowledge_document_artifact_lifecycle` 24h TTL 自动回收、`reachai-file://` 引用校验归属） |
| `POST /internal/knowledge/personal-memories/events` | `reachai-knowledge-service` | `reachai-control-service` | No |
| `POST /internal/knowledge/personal-memories/query` | `reachai-knowledge-service` | `reachai-control-service` | No |
| `POST /internal/knowledge/personal-memories/owner-status` | `reachai-knowledge-service` | `reachai-control-service` | No |
| `GET/POST/PUT/DELETE /internal/knowledge/console/biz-index/**` | `reachai-knowledge-service` | `reachai-control-service` | No |
| `GET/POST /internal/knowledge/console/document-import/**` | `reachai-knowledge-service` | `reachai-control-service` | No |
| `POST /internal/knowledge/console/catalog/read` | `reachai-knowledge-service` | `reachai-control-service` | No |
| `POST /internal/knowledge/console/catalog/settings/**` | `reachai-knowledge-service` | `reachai-control-service` | No |
| `POST /internal/capability/registry/enrollments` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/capability/registry/project-requests/verify` | `reachai-capability-service` | `reachai-control-service` | No |
| `POST /internal/knowledge/project-ingress/projects/{projectCode}/biz-index/{indexCode}/{upsert,batch,delete}` | `reachai-knowledge-service` | `reachai-control-service` | No |
