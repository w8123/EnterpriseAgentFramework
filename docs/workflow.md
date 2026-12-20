# 业务能力与 Workflow

以每天发送经营报表为例。业务系统提供查询方法，Workflow 固定查询、计算和交付步骤，自动化决定何时以谁的身份执行。查询可以只读，交付文件却会写入报表箱。判断能否试跑、重试或无人值守时，要检查整条路径。

## 资产与来源

SDK、OpenAPI 文档和 API 市场提供来源。平台接纳后形成业务方法或 HTTP API 资产，Tool 是从资产派生的调用描述。Workflow 引用资产，发布时固定契约，运行时按该版本执行并留下轨迹。

来源拥有类型、参数、路由、响应、说明和副作用声明。平台维护接纳、允许的使用配置与业务分类。完整清单才能判定成员移除；身份歧义、未知或不完整来源应明确报出。分类是项目共享的可选元数据，人工移除或清空后不由同步自动覆盖。分类不授予权限，也不改变发布依赖。

## 试调用与连接

Console 使用服务端核实的项目身份、已接纳契约、操作权限与精确 ACL ALLOW。客户端不能选择任意地址、用户、角色或凭据。写操作每个新尝试都需确认。同一 invocationId 用于去重和查询原结果，超时或响应丢失后的 UNKNOWN 不自动重发。

HTTP API 生效连接取单 API 有效覆盖，否则取项目与环境的默认连接。origin、认证方式与凭据按统一策略检查。连接来源、修订或策略变化都会使旧批准与发布引用失效。

## GraphSpec 与发布

| 内容 | 事实源 |
| --- | --- |
| 运行语义 | `runtime_workflow.graph_spec_json`，GraphSpec schemaVersion 2 |
| 画布布局 | `runtime_workflow.canvas_json`（节点坐标、折叠态、连线样式及可选画布便签 `notes`，不承载运行语义） |
| 前端类型 | [workflow.ts](../ai-admin-front/src/types/workflow.ts) |
| 图结构 | [规范化规则](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/workflow/RuntimeWorkflowDocumentCanonicalizer.java)要求 `entryNodeId` 与 `exitNodeIds` 指向真实节点，禁止使用 `START` 和 `END` 伪节点 |
| 节点开放范围 | [节点能力注册表](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/workflow/node/RuntimeWorkflowNodeCapabilityRegistry.java)与当前调用渠道共同决定 |
| 执行、编译、Handler 与事件 | [执行引擎](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/execution/kernel/RuntimeGraphSpecExecutionEngine.java)及其所在的 `execution/kernel` |

草稿使用乐观修订，发布产生不可变版本并固定方法/API 身份、接纳修订、契约、来源与执行绑定。契约漂移或来源移除时旧发布先拒绝派发。升级需显式读取、校验和重新发布，不能静默修改 pin。

Handler 注册表、发布校验、Studio 可配置节点与 AI 编辑共用能力边界。枚举存在不等于节点已经可用。新增节点必须同时实现执行、校验、配置和必要恢复语义。

发布校验由 [RuntimeWorkflowReleaseValidationService](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/workflow/RuntimeWorkflowReleaseValidationService.java)编排，图结构、节点配置、交互与资源各自维护校验规则。发布端与执行端通过 [GraphSpecLoopConfig](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/agent/graph/GraphSpecLoopConfig.java)共用 LOOP 的新旧配置解析、循环体识别与迭代上限，避免两端解释不同。

### 模型节点的文字识别和语音调用

项目工作流使用现有 `LLM` 节点。`modelOperation` 留空保持对话，指定 `OCR`、`ASR` 或 `TTS` 时必须显式设置同类型的 `modelInstanceId` 和输入变量路径 `mediaInput`。OCR 和 ASR 接收本工作流上传的文件引用，TTS 接收文本并可设置 `voice`。结构化输出中读取 `text` 或 `data`（Base64 音频）和 `mimeType`。含音频的输出按工作流运行记录权限和保留规则处理。

SDK 定义在节点顶层配置填写已授权别名，平台同步时记录实际实例和调用类型，执行前重新核对。媒体节点不能复用工作流默认的对话模型。通过 AI 编辑时同样遵循上述字段和发布校验。

## 编辑与调试

Studio、[AI 编辑](ai-coding.md)与 SDK 定义最终都要通过图校验。Studio 的保存和校验结果绑定当前文档、路由与编辑代次。将流程交给自己的 AI 后，外部保存导致修订变化时先比较差异，不能静默覆盖未保存输入。

AI 编辑先读工作副本，携带相同基准修订预览并保存变更。服务端校验结构化修改，从规范化后的图派生画布布局。参数来自已声明输入、变量或真实候选。缺少业务 ID 时明确返回无结果。成功、失败、为空、非空和命名分支按可执行条件连线。

| 想验证什么 | 选择与限制 |
| --- | --- |
| 单节点输入输出 | `executeSingleNode` 只执行选中节点。调试记录的 `output.nodeOutput` 来自运行结束时的快照，超过 16000 字符时显示提示 |
| 从某步继续调试 | `debugOptions.entryNodeId` 使用上次执行进入该步时的输入。旧记录、循环、并行或重复执行的步骤没有可用快照时，不能据此重跑 |
| 覆盖变量、模拟输出或批量验证 | 普通沙箱调试没有可信业务身份。`debugOptions.pinnedOutputs` 和 `variableOverrides` 只适用于 `DEBUG_UNTRUSTED`，其他模式剥离。可用 CSV / JSON 数据集批跑并导出结果 |
| 用真实项目做整稿只读试运行 | 对已保存工作副本执行，不创建发布版本。Control 核对权限、项目、目标、连接和 ACL，签名修订、图摘要、目标及截止时间。Runtime 复读并逐次检查，以 `STUDIO_PROJECT_TEST` 执行 |

整稿有写方法/API、页面动作、人工审批或不支持的副作用时，在首次派发前拒绝。目标、派发次数和时间上限见 [WorkflowReadOnlyTrialPolicy](../shared/ai-common/src/main/java/com/enterprise/ai/common/capability/WorkflowReadOnlyTrialPolicy.java)。

### 导入与导出

- [模板](../ai-admin-front/src/utils/workflowTemplates.ts)和 [reachai-workflow v1 文件](../ai-admin-front/src/utils/workflowExchange.ts)生成新草稿。文件导入按图重算依赖、移除模型绑定，重新选择可用资源后验证。
- [Dify DSL](../ai-admin-front/src/utils/workflowForeignImport/dify.ts) 和 [n8n JSON](../ai-admin-front/src/utils/workflowForeignImport/n8n.ts) 转换为原生节点。重点检查变量作用域、分支、模型输出、文件、代码与请求参数。复杂表达式需要人工复核，转换成功不能证明运行结果一致。
- Studio 可从当前图导出 Java、Python 和 Node.js / TypeScript 的 `ReachGraph` 定义和 `ReachWorkflowClient` 调用示例。SDK 同步的图可自动排布。发布前根据版本差异核对执行语义。

## 节点配置

环境变量来自 GraphSpec 的 `env`，执行前写入 `env` 命名空间，请求参数不能覆盖。`sys.now`、`sys.today`、`sys.channel`、`sys.runId` 在缺省时由 Runtime 补齐。统一解析器支持 `hits.0.content` 和 `hits[0].content`、安全过滤器及有界 `if` / `for` 模板块。

| 节点 | 关键字段与边界 |
| --- | --- |
| `LLM` 输出 | `outputSchema`、`strictJsonSchema` 控制结构化输出。配置 schema 后 `schemaRepairRetries` 默认 1 次、最多 2 次。`contextVariables` 提供附加上下文 |
| `LLM` 图片 | `visionEnabled`、`visionInputs` 经模型服务传递 `image_url`。支持 HTTP(S)、Data URI 和 `reachai-file://<fileId>`，单条最多 8 张 |
| `LLM` 调用工具 | `agentTools` 限制只读工具，`maxToolIterations` 为 1–6 轮。沿用 `TOOL` 的身份校验。工具增量和进度分别走 `tool_call.delta`、`node.progress` |
| `HTTP_REQUEST` | 支持 `json`、`text`、`form-urlencoded`、`form-data`。文件可用 Base64、Data URI 或工作流临时文件。二进制响应查看 `isBinary`、`mimeType`、`base64`、`dataUri` |
| `MCP_CALL` | 经受控的 `WorkflowHttpClient` 用 Streamable HTTP 调用外部 `tools/call`。检查目标与凭据，非幂等自动重试须显式声明 `retryAllowNonIdempotent` |
| `KNOWLEDGE_RETRIEVAL` | 可按文件名、类型、ID、知识库编码、元素类型、章节路径和标题组合 `AND` / `OR` 过滤。仍须满足已验证的项目绑定和[知识库可见范围](data.md#知识库) |
| `DOCUMENT_EXTRACT` | 文本、HTML、Markdown、CSV、JSON 可在内存归一化。PDF、Office 文档和图片可通过临时文件引用交给知识服务的无持久化 Docling 接口 |
| `ANSWER` | `config.answerConfig.template` 指定回复，`continueAfterAnswer` 允许输出后继续。`directAnswer` 另受 [Agent 直达条件](agent.md#直达流程与推理沉淀)约束 |
| `VARIABLE_ASSIGN` | 支持覆盖、`append`、`extend`、`clear`、`increment`、`decrement`、`multiply`、`divide` |

### 代码节点委派分析

`CODE.executionMode=MANAGED` 使用明确的 `executorProvider`（`CODEX` 或 `OPENCODE`）和固定文本 `objective`，不发送 Workflow 变量。平台管理员在控制台配置，AI mutation 不允许创建该模式。发布校验项目和调度准入，正式执行需可信项目与用户身份。节点以 `WORKFLOW_NODE` 来源提交只读任务并标记已产生副作用，返回 `executionId`、`status`、`executorProvider`。调试和评测不派单，原有的 `LIGHT` 与 `SANDBOX` 模式不变。

### Skill 与独立沙箱

`SKILL` 节点绑定 `skillId` 和 `skillVersionId`。Control 依据项目范围和已发布版本生成 `skillSnapshot`，Runtime 检查版本、包摘要、登记脚本和组件。[运行要求](agent.md#运行要求)由包声明。脚本模式按入口步骤执行，AI 模式允许 1 到 6 轮决策，只能调用已授权的登记脚本。输入映射为 `inputs`，输出包含结构化结果及生成文件。

`CODE` 的 `executionMode` 默认为 `LIGHT`。选择 `SANDBOX` 需要平台管理员授权和支持独立代码隔离的 Worker。指定的环境不可用时停止执行，禁止降级为轻量执行。

在画布 **添加节点 → 从插件选择** 中可以插入[已启用插件的计算工具](developer/plugins.md#用出库复核助手验证四个扩展点)。新插入的代码节点保留 `LIGHT` 语义，并在 GraphSpec 中记录 `pluginProcess=true`，调用[插件运行进程](developer/plugins.md#插件运行进程)。此标记只适用于 JavaScript，运行时限为 0.1 到 1 秒。检查源码、输入映射和 `result` 类型后再调试发布。原有未带标记的轻量节点不会自动迁移。插件更新、停用或卸载都不会改写已有节点。

轻量代码支持受限 GraalJS 和 Python。`RuntimePythonCodeSandbox` 支持隔离子进程与外部 HTTP Sidecar，兼容 `def main(inputs)` 和多参数签名。返回字典中的 `__progress` 数组转为 `node.progress` 事件，在落库前剥离。

## 文件输入与报表交付

- `FILE_INPUT` 的 `sourceExpression` 指向当前工作流上传文件的 `reachai-file://` 引用，例如 `params.file`。输出 `text` 和 `charCount`。对话办公文件的 ID 不能直接作为工作流文件引用。
- `FILE_OUTPUT` 用 `sourceExpression` 读取结果，按 `fileName` 输出 txt、json、csv、xlsx 或 docx。表格使用对象数组。仅接受已验证的嵌入员工或以员工身份运行的自动化。此节点有写入副作用，文件交付状态不明时先查报表箱，再在自动化中心记录核对结果。
- 将输出别名设为 `report`，下游 `KNOWLEDGE_WRITE` 可用 `{{ var.report.name }}` 为标题、`{{ var.report.text }}` 为内容归档源数据的文本表示。需显式选择有权写入的知识库。二进制文件仍按[办公文件](agent.md#办公文件)的保留规则管理，归档失败不会自动撤回报表。

## 执行、交互和恢复

编译器固定入口、出口、节点和边。执行引擎负责推进、错误策略、取消与轨迹，Handler 通过对应接口执行业务调用。

| 控制项 | 运行约束 |
| --- | --- |
| 步数 | `env.maxSteps` 默认 256，可设 1–512 |
| 回边与循环 | 回边须 `allowLoop=true` 并有可达出口。`maxTraversals` 默认 5、最多 32。未标记的环报 `GRAPH_CYCLE_UNSUPPORTED`。`LOOP` 隔离每次迭代的变量 |
| 并行 | 非路由节点有 2–8 条无条件出边时隐式并行，在公共汇合点合并。`PARALLEL` 的 `DYNAMIC_MAP` 可处理 1–64 条记录，并发 1–8，分支内禁止挂起 |
| 状态归并 | `stateSchema.reducers` 按字段选 `last_value`、`append`、`add_messages`、`sum`、`min`、`max`、`merge_dict`、`deep_merge` |
| 子流程 | `SUB_WORKFLOW` 配置 `allowPause=true` 时可透传交互与审批挂起，恢复至子流程等待节点 |

### 等待用户与恢复

`INTERACTION` 的 `PRESENT_OUTPUT` 只展示内容。`COLLECT_INPUT`、`USER_CHOICE`、`CONFIRM_ACTION`、`REVIEW_EDIT` 需要等待响应，自动化、MCP 执行、单流程对外 API 和评测不支持这些阻塞式交互。`CUSTOM` 未开放。`REVIEW_EDIT` 可从 `dataExpression` 或字段源预填 `uiRequest.prefilled`，`submit` 校验后回写，`reject` 只走拒绝分支。

进入 `WAITING` 时保存图、状态、所有者和执行上下文。提交时复核身份与原交互，原子领取恢复权，支持幂等重放。缺少快照时在派发前失败，不能从当前草稿推测或再次执行已完成的外部副作用。

流式公共文本只接受后端明确的 `message.delta`，节点输出用于轨迹，内部规划不转成公共回答。取消支持对进行中模型流的硬中断，不承诺撤销已发生的业务写入。Trace、自动化与评测见[运维](operations.md)，支持限制见[当前边界](status.md)。

## 从哪里执行

| 入口 | 调用者与版本 | 需要注意 |
| --- | --- | --- |
| 项目签名接口 | 业务系统精确签名，驱动本项目已发布的 Workflow | 支持同步、流式、异步、批量、信号恢复、断点、检查点与轨迹。`businessKey` 映射到 `sys.businessKey`，可按单号反查。`idempotencyKey` 跨实例去重，同键异参返回 409 |
| 单流程对外 API | 为指定 Workflow 启用密钥，以 `WORKFLOW_EXTERNAL_API` 身份运行。默认当前有效版本，可指定 `versionId` | 密钥需独立轮换、限流和吊销。文件、执行查询、取消和幂等按流程隔离。不支持需要人工响应的交互与审批 |
| [自动化](manager/automations.md) | 按 `CRON`、`ONCE` 或 `WEBHOOK` 触发。每次按固定版本的授权人重新核验业务账号。要求员工身份时核验失败会停止，允许回退时才使用服务账号 | 入站事件要校验来源、映射字段并去重。设计无人值守流程时避开阻塞式交互 |

具体地址、认证头、临时文件限额和 Webhook 签名见[公共路由](contracts/public-routes.md)。业务系统编程接入见 [Java 定义与调用](developer/java-definitions.md)。修补检查点、分叉和崩溃恢复时，先确认外部副作用是否已经发生。
