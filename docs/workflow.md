# 业务能力与 Workflow

## 资产与来源

“业务能力”工作台包含业务方法和 HTTP API 两类资产。SDK（业务方法与支持的框架接口）、上传的 OpenAPI 文档与 API 市场是来源机制；正式 owner 维护已接纳契约，Tool 定义由 owner 派生，不能反向成为第二份可编辑资产。

```text
来源观察 → 接纳决定 → 方法/API 资产 → Workflow 草稿
                                      → 发布时固定契约 → Runtime 执行与 Trace
```

来源拥有类型、参数、路由、响应和副作用声明；平台维护接纳、允许的使用配置、业务分类与补充说明。人工或 AI 说明不覆盖来源契约。完整清单才能判定成员移除，单条重扫不能删除其他成员；身份歧义、未知或不完整来源应明确报出。

目录按 owner 分页，分类是项目共享的可选元数据，不改变执行权限和发布依赖。业务方法与 HTTP API 统一使用平铺列表、分类列与筛选；人工移除或清空的归属不被同步自动覆盖。

## 试调用与连接

Console 使用服务端核实的项目身份、已接纳契约、操作权限与精确 ACL ALLOW；客户端不能选择任意地址、用户、角色或凭据。写操作每个新尝试都需确认；同一 invocationId 用于去重和查询原结果，超时或响应丢失后的 UNKNOWN 不自动重发。

HTTP API 生效连接取单 API 有效覆盖，否则取项目与环境的默认连接。origin、认证方式与凭据按统一策略检查；连接来源、修订或策略变化都会使旧批准与发布引用失效。

## GraphSpec 与发布

| 内容 | 事实源 |
| --- | --- |
| 运行语义 | `runtime_workflow.graph_spec_json`，GraphSpec schemaVersion 2 |
| 画布布局 | `runtime_workflow.canvas_json`（节点坐标、折叠态、连线样式及可选画布便签 `notes`，不承载运行语义） |
| 前端类型 | [workflow.ts](../ai-admin-front/src/types/workflow.ts) |
| 执行、编译、Handler 与事件 | Runtime 的 `execution/kernel` |

草稿使用乐观修订，发布产生不可变版本并固定方法/API 身份、接纳修订、契约、来源与执行绑定。契约漂移或来源移除时旧发布先拒绝派发；升级需显式读取、校验和重新发布，不能静默修改 pin。

Handler 注册表、发布校验、Studio 可配置节点与 AI 编辑共用能力边界。枚举存在不等于节点已经可用；新增节点必须同时实现执行、校验、配置和必要恢复语义。

发布校验由 [RuntimeWorkflowReleaseValidationService](../reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/workflow/RuntimeWorkflowReleaseValidationService.java)编排，图结构、节点配置、交互与资源各自维护校验规则。发布端与执行端通过 [GraphSpecLoopConfig](../reachai-runtime-service/src/main/java/com/enterprise/ai/agent/graph/GraphSpecLoopConfig.java)共用 LOOP 的新旧配置解析、循环体识别与迭代上限，避免两端解释不同。

## 编辑与调试

- Studio 直接编辑当前工作副本；保存、校验、冲突确认和异步响应都绑定当前文档、路由与编辑代次，旧结果不能覆盖新页面。
- AI 生成与修改 Workflow 统一通过右上角「交给我的 AI」（平台 MCP，底层走 `/api/workflows/{workflowId}/ai-coding/{context|validate|patch|run|publish}`）交由用户自己的编码 Agent 执行；交接时自动带入当前选中节点与草稿阻断项，外部保存修改后 Studio 回到聚焦时自动检测修订号变更并提示刷新画布，不静默覆盖未保存修改。
- 参数取值必须来自已声明的输入、变量或真实候选列表；找不到时返回明确的无结果，不让模型补造业务 ID。
- 连线的成功、失败、为空、非空和分支名须对应实际执行语义；知识无依据时按证据策略回答。

AI 补丁经确定性 mutation 与 GraphSpec 校验后写入工作副本，返回的画布布局统一由布局服务从规范化后的 GraphSpec 派生，新增或移除节点以最终图为准，不再维护第二份画布执行配置。

普通沙箱 Debug 不自动获得真实业务调用身份。整稿只读试运行由 Control 核实平台权限、项目、每个目标的只读声明、连接与 ACL，再签名工作副本修订、图 hash、目标与截止时间；Runtime 复读并逐次核对，以 `STUDIO_PROJECT_TEST` 执行。

只读试运行允许符合政策的整稿及已发布 Workflow 的已保存工作副本，不创建发布版本。写方法/API、页面动作、人工审批及不支持的副作用节点在任何派发前整体拒绝；目标、派发次数和时间上限以 [WorkflowReadOnlyTrialPolicy](../ai-common/src/main/java/com/enterprise/ai/common/capability/WorkflowReadOnlyTrialPolicy.java)为准。

Studio 单节点调试走 `executeSingleNode`，只执行选中节点并返回其输出；「从这里往后运行」使用上次调试中该步骤进入时的输入快照，以 `debugOptions.entryNodeId` 从指定节点开始。旧记录、循环或并行内部步骤以及重复执行的节点缺少可用快照时不可重跑。沙箱调试（仅 `DEBUG_UNTRUSTED`，生产/试运行/嵌入/评测一律剥离）另支持 `debugOptions.pinnedOutputs` 节点输出 Pin/Mock（跳过真实调用）与 `debugOptions.variableOverrides` 变量覆盖，并可在调试台「高级调试」中直接以 CSV / JSON 数据集批量试跑工作副本并导出 CSV 结果。调试步骤的 `output.nodeOutput` 取自运行结束时的状态快照，超过 16000 字符的值以提示代替。

环境变量来自 GraphSpec 的 `env`，执行前写入 `env` 命名空间，请求参数不能覆盖；`sys.now`、`sys.today`、`sys.channel`、`sys.runId` 在缺省时由 Runtime 补齐。

模板（`ai-admin-front/src/utils/workflowTemplates.ts`）和工作流文件导入导出（`workflowExchange.ts`，格式 `reachai-workflow` v1）只在前端生成新草稿，后端照常走创建、规范化和发布校验；导入时依赖清单按图重新计算，模型绑定被移除。Dify DSL 导入（`workflowForeignImport/dify.ts`）直接映射到 ReachAI 原生能力（结构化 `LLM` `outputSchema` / `contextVariables` / `vision`、原生 `CODE(python)` 与多参 `def main(...)` 签名、原生 `DOCUMENT_EXTRACT`、`HTTP_REQUEST` 表单 `form-urlencoded` / `form-data`、画布便签 `canvas.notes`、多操作符 `VARIABLE_ASSIGN`、`continueAfterAnswer` 中间回复、单组 `VARIABLE_AGGREGATOR(first_non_empty)`、跨轮对话变量 `conversationVariables` / `conversation.*` 与模板过滤器/条件循环块）；n8n 工作流 JSON 导入（`workflowForeignImport/n8n.ts`）同样将触发、分支、HTTP、代码与大模型节点转换为草稿并标记需人工复核的复杂 JS 表达式。Studio 的「Workflow 源码」抽屉支持将当前 `GraphSpec` 实时导出为 Java 8（`ReachGraph`）、Python（`reachai_fastapi.ReachGraph`）与 Node.js / TypeScript（`@reachai/node-sdk` `ReachGraph`）定义与 `ReachWorkflowClient` 调用示例；SDK 同步进入平台的图按拓扑分层 DAG 自动排布画布坐标；「版本记录」与「发布 Workflow 版本」弹窗提供结构化 `GraphSpec` 变更对比（Diff）；画布节点卡片与调试面板同步展示结构化 JSON 标记、视觉标记、中间回复/多操作状态、循环体归属、变量检查器与步骤 Token 用量。管理端同时提供独立运行与批量页 `/workflows/:workflowId/app`，按工作流 `USER_INPUT` 自动生成类型化表单（含本地文件拖拽上传）与可中止的 CSV/JSON 批量执行和结果导出。

## 执行、交互和恢复

编译器固定入口、出口、节点和边，Engine 负责推进（默认步数上限 256，支持 `env.maxSteps` 在 1–512 范围内配置；非路由节点拥有 2–8 条无条件出边时自动并发隐式扇出并在公共汇合节点自动汇合，分支内禁止挂起类节点）、错误策略、取消与 Trace，Handler 通过类型化 Port 执行业务调用。统一变量解析器处理输入、路径（支持点号与下标数组索引如 `hits.0.content`、`hits[0].content`）、安全管道过滤器与有界 `if`/`for` 模板块，节点不复制解析规则。`LLM` 节点支持 `outputSchema` / `strictJsonSchema` 结构化 JSON 输出、`contextVariables` 附加上下文注入、`visionEnabled` / `visionInputs` 多模态图片透传（经 Model Service 按 OpenAI `image_url` 协议发送，支持 http(s) URL、`data:image/*;base64` 与工作流临时文件 `reachai-file://<fileId>`，单条最多 8 张）、`agentTools` / `maxToolIterations`（1–6 轮）有界只读 ReAct 工具循环（严格按节点白名单并强制只读副作用策略，通过既有 `TOOL` Handler 校验调用身份），以及经 `RuntimeModelStreamHttpClient` 透传的逐块 Token 流式输出与硬中断取消；`CODE` 节点支持 `javascript`（受限 GraalJS）与 `python`（`RuntimePythonCodeSandbox`，支持隔离 `python -I -S` 子进程 AST/白名单沙箱与外部 HTTP Sidecar，同时兼容 `def main(inputs):` 与 Dify 多参签名）；`HTTP_REQUEST` 节点支持 `json`/`text`/`form-urlencoded`/`form-data`（含 Base64/Data URI 与 `reachai-file://<fileId>` 文件上传）请求体与二进制响应自动编码（`isBinary`/`mimeType`/`base64`/`dataUri`）；`KNOWLEDGE_RETRIEVAL` 节点支持按 `fileName`/`fileType`/`fileId`/`knowledgeBaseCode`/`elementType`/`sectionPath`/`title` 进行 `AND`/`OR` 元数据过滤，并按受验 `identityDomain`（仅 `PLATFORM` 域放行平台级文件 ACL，业务项目域与裸用户 ID 保持 fail-closed）执行权限隔离；`DOCUMENT_EXTRACT` 节点支持纯内存文本/HTML/Markdown/CSV/JSON 归一化与字段提取，并可通过知识服务无持久化 Docling 解析接口及 `reachai-file://<fileId>` 临时文件引用处理 PDF/Word/Excel/PPT/图片二进制文档；`MCP_CALL` 节点经 SSRF 与凭据受控的 `WorkflowHttpClient` 按 Streamable HTTP (JSON-RPC 2.0 `tools/call`) 调用外部 MCP 工具（开启自动重试须显式声明 `retryAllowNonIdempotent`）；`ANSWER` 节点支持通过 `continueAfterAnswer` 输出中间内容并继续下游；`VARIABLE_ASSIGN` 支持覆盖与 `append`/`extend`/`clear`/`increment`/`decrement`/`multiply`/`divide` 操作。

WAITING 交互必须保存 GraphSpec、运行状态、所有者和固定执行上下文。提交时验证真实身份与原交互，原子领取恢复权并支持幂等重放；缺少快照在派发前失败，不从当前草稿猜测。LOOP 保持迭代变量隔离，恢复后不得重新执行已完成的外部副作用。业务系统也可经 Control 项目签名入口 `/api/project-workflows/{projectCode}/...`（Java 8、Python `reachai-fastapi` 与 Node.js `@reachai/node-sdk` 均提供 `ReachWorkflowClient` 与 `ReachGraph`）携带可选 `idempotencyKey`（支持经 `runtime_project_workflow_execution` 跨实例去重与异参 409 冲突拦截）、`businessKey`（透传至 `sys.businessKey` 并支持按单号反查）及 `callbackUrl`/`callbackSecret`/`webhookFormat`（SSRF 校验、HMAC-SHA256 签名与 Standard/飞书/钉钉/企微卡片适配）直接同步执行、SSE 流式订阅、异步启停（含 `awaitCompletion`）、有界并发批处理（`runBatch`）、读取 OpenTelemetry OTLP JSON Trace（`/executions/{executionId}/trace`）、挂起恢复（`signal`）或取消本项目已发布 Workflow。单个 Workflow（含项目级与全局级）还可在管理端开启「对外 API」（总开关 + 默认单秘钥 + 命名多 API Key，库内仅存 SHA-256 摘要，支持过期时间、单 Key 每分钟限流配额、独立吊销与一键轮换），由第三方 HTTP 客户端通过 `/api/v1/workflows/{workflowId}/{files/upload,parameters,run,stream,start,executions/{executionId},executions/{executionId}/trace,executions/{executionId}/cancel}` 与请求头 `Authorization: Bearer <secret>`（或 `X-Workflow-Secret`）上传 ≤12MB 临时文件（返回 `reachai-file://` 引用，24h TTL，经本地或 MinIO/S3 对象存储保存并按 `workflowId` 隔离）、发现参数/Schema、调用其已发布版本（默认当前 ACTIVE 版本，支持可选 `versionId`）或查询 OTLP 链路；该入口以非人工 `WORKFLOW_EXTERNAL_API` 身份执行，启用按 Key 隔离的滑动窗口限流（超限返回 `429` 与 `Retry-After`），按 `workflowId` 隔离执行查询、取消与幂等键，并拒绝阻塞式 `INTERACTION` / `HUMAN_APPROVAL` 节点。自动化中心除 `CRON` 周期与 `ONCE` 单次触发外，支持 `WEBHOOK` 入站事件触发（`POST /api/v1/webhooks/automations/{automationKey}`，支持 Bearer Token 与 ±300s 防重放 HMAC-SHA256 验签、JSON Payload 字段映射与 `X-Delivery-Id` 幂等去重）。

流式公共文本只接受后端明确的 `message.delta`，节点输出用于轨迹，内部规划不转成公共回答。取消支持对进行中模型流的硬中断，不承诺撤销已发生的业务写入。Trace、自动化与评测见[运维](operations.md)，支持限制见[当前边界](status.md)。
