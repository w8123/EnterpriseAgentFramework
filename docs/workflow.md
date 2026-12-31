# 业务能力与 Workflow

以每天发送经营报表为例。业务系统提供查询方法，Workflow 固定查询、计算和交付步骤，自动化决定何时以谁的身份执行。查询可以只读，交付文件却会写入报表箱。判断能否试跑、重试或无人值守时，要检查整条路径。

## 资产与来源

SDK 和 OpenAPI 文档可形成业务方法或系统 HTTP API，Tool 是从资产派生的调用描述。Workflow 引用资产，发布时固定契约，运行时按该版本执行并留下轨迹。独立工作流可在 HTTP 请求节点选择[获准的市场连接](developer/openapi-import.md#给应用挂载市场-api)。连接与市场操作在 GraphSpec 中固定，执行目标取自已核验的目录版本。

独立工作流需要查询多个业务系统时，先保存流程，再请各系统负责人向该流程[授权内部只读操作](admin/accounts-and-roles.md)。在每个工具节点的 **业务系统查询** 中指定来源和操作，按接口契约映射输入。切换来源后重新填写映射。用业务方确认的商品和仓库标识连接订单与库存，避免按显示名匹配。必需查询失败时停止生成依赖它的结论，只有成功返回的零值才能解释为零库存。

GraphSpec 的 `businessBinding` 固定系统 ID、编码、操作键和版本，布局不参与授权。发布和调用时都复核来源。此类流程只允许只读查询和本地处理节点，不允许外发、写入或暂停恢复。通过上级流程调用时仍要检查固定版本和逐级使用权。员工使用应用的授权不会使其直接获得内部操作权限。个人入口的同步流程向当次调用者返回结果，执行记录只保留状态，停用断点快照和结果导出。

来源拥有类型、参数、路由、响应、说明和副作用声明。平台维护接纳、允许的使用配置与业务归属。完整清单才能判定成员移除；身份歧义、未知或不完整来源应明确报出。所有项目在业务资源管理中维护正式主归属。模块归属和引用均不授予权限，也不改变已经固定的发布依赖。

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

发布校验由 [RuntimeWorkflowReleaseValidationService](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/workflow/RuntimeWorkflowReleaseValidationService.java)编排，图结构、节点配置、交互与资源各自维护校验规则。发布端与执行端通过 [GraphSpecLoopConfig](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/agent/graph/GraphSpecLoopConfig.java)共用 LOOP 的配置解析、循环体识别与迭代上限，避免两端解释不同。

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

GraphSpec 节点只在 `config` 顶层保存执行参数。Studio 编辑状态中的 `approvalConfig`、`interactionConfig`、`loopConfig` 等对象不进入执行图。Studio 读取、代码导出、草稿保存、SDK 同步、发布校验和 Runtime 编译都会拒绝对应节点的旧配置副本。日常保存草稿不改写已发布快照。

- 普通 HTTP 请求直接配置 `method`、`url` 等。市场操作的 `httpConfig` 只保存 `marketBinding`、`pathParams`、`queryParams`，禁止混入普通请求的目标地址、凭据等字段。导出 SDK 定义时保留这份绑定。
- `TOOL` 的引用与版本固定信息放在 `node.ref`。优先使用 `ref.qualifiedName`，未声明完整名称时才使用 `ref.name`。本地执行器找不到已声明的完整名称时直接报错。`config` 顶层不接受 `qualifiedName`、`ref`、`toolName` 或 `arguments`。业务查询的 `businessBinding` 和 `MCP_CALL` 的 `toolName` 仍有独立用途。
- `TOOL` 和普通 `PAGE_ACTION` 先使用非空的 `inputMapping`，否则使用 `args`。两者必须是对象，互不合并，参数内部的同名键不受限制。两者都未提供时传空对象。要传递上一步输出，显式配置 `"inputMapping":{"input":"{{ lastOutput }}"}`。
- `PAGE_ACTION` 使用字符串 `routePattern` 和布尔值 `confirm`，停用 `route` 和 `confirmRequired`。节点未要求确认时仍遵守目录的确认要求。受信页面草稿始终需要确认，`inputMapping` 必须与已审核字段逐项匹配，`args` 只能省略或为空对象。Java、Python、Node.js 本地执行器都不会执行页面动作。
- `INTERACTION` 只用 `interactionType` 指定交互类型，省略或空白时按 `COLLECT_INPUT` 校验字段并等待输入。用 `component` 指定组件，用 `protectedAction` 标明需确认的动作。发布时拒绝顶层 `mode`、`type`、`renderer` 和 `actionKey`，保留 `behavior`、`renderSchema` 及 `presentation.mode`。
- 人工审批用 `approverMode`、`approverUsers` 和 `approverRoles` 确定审批人。省略 `timeoutSeconds` 时，指定审批人默认等待 24 小时，发起人确认默认等待 1 小时。显式时长以秒为单位。超时策略 `onTimeout` 只接受 `fail`（默认）或 `route_timeout`，后者必须配置 `route:timeout` 出边。
- 循环使用 `collection` 和 `outputAlias`，停用 `itemExpression` 和 `loopKey`。
- 知识写入使用 `knowledgeBaseCode`、`titleExpression`、`contentExpression` 和 `mode`。知识检索必须显式写入 `config.evidencePolicy`。Studio 和 SDK 新建时使用 `REQUIRED`，发布前须连接 `route:evidence` 与 `route:no_evidence` 两个分支，无证据分支连接确定性 `ANSWER` 节点。允许无证据继续时显式选 `OPTIONAL`。
- 对话型 `LLM` 节点按 `messages` 顺序发送启用的消息，保留多条系统指令。缺少可发送的用户消息时取当前用户输入。简易编辑和消息列表操作同一份数据。采样参数写入 `modelParams`，节点顶层不再接受 `systemPrompt`、`userPrompt`、`prompt`、`options` 或分散的采样参数。

遇到 `GRAPH_NODE_CONFIG_UNSUPPORTED` 或 `RUNTIME_GRAPH_NODE_CONFIG_UNSUPPORTED` 时，根据节点 ID 和错误中的字段检查配置。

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
| `ANSWER` | `config.template` 指定回复，`continueAfterAnswer` 允许输出后继续。`directAnswer` 另受 [Agent 直达条件](agent.md#直达流程与推理沉淀)约束 |
| `VARIABLE_ASSIGN` | 不重复的简单赋值可用 `assignments`，各项从节点输入快照读取。有顺序依赖、重复目标或使用 `append`、`extend`、`clear`、`increment`、`decrement`、`multiply`、`divide` 时，统一用 `operations` 按列表顺序执行，包括其中的 `set`。两种配置不能同时非空。 |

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

### 作为智能体的 SOP

只有[智能执行](agent.md#智能体主引擎与流程策略)会为本次调用创建决策会话。SDK 直接执行工作流、单流程 API、普通工具、严格和监督执行都走标准图。Studio 的[智能执行约束](developer/first-workflow.md#智能执行约束)写入 GraphSpec 节点的 `config.sopRequirement`。同一版本的画布布局不会改变约束。

| 要求 | 运行时行为 |
| --- | --- |
| `RECOMMENDED` 建议执行 | 可提出跳过、提前执行、重试或调整开放参数。仍有后续依赖时禁止跳过 |
| `REQUIRED` 必须执行 | 禁止跳过。仍须通过依赖、读写风险和参数检查才能调整 |
| `FIXED` 固定执行 | 只按已发布图执行。审批、业务写入、交互和控制节点不能降级。影响受保护节点的上游步骤也会锁定 |

执行器从已发布快照提取顺序、节点要求和数据依赖。允许调整的业务方法须能再次核实为只读。模型仅能对候选步骤提议 `FOLLOW`、`SKIP`、`ADVANCE`、`RETRY`、`ADJUST`。只允许已开放的查询、分页或数量参数，不能重写工具名、凭据、权限或身份。重试最多回看 4 步，同一步最多执行 3 次，内核最多处理 24 次决策。调整被拒时保留标准路径，超时和取消仍由执行器处理。

普通 Workflow 等待时保存原图的检查点。恢复要求检查点版本 1 和引擎 `RUNTIME_KERNEL_V2`，逐项核对载荷大小、摘要、图快照和挂起节点。恢复时必须沿用原调用标识和嵌套路径，避免改变写入幂等键。缺失或不一致时停止恢复。Agent 输入、监督审批和托管执行审批各自按来源处理。提交后核对执行身份、版本和授权，从原等待位置恢复。恢复中的图沿用固定路径，不再生成新的节点调整。外层计划仍可继续下一个已记录的工作流。受保护的写入结果不明确时不能自动重放。

运行详情中 `sopRuns` 按顺序保存各次调用的受控记录。记录只含节点与版本标识、动作、接受状态、原因类别、计数与固定提示。[流程改进](manager/evolution.md)在有权限的嵌入运行中按流程版本、节点和动作统计，同一运行重复出现只计一次。建议由人复核。由工作台生成的草稿在 Studio 中编辑后仍保留来源，发布前要对当前修订完成[改进评测](manager/evolution.md#评测发布与观察)，保存新修订会使原评测结果失效。

[写入与审批演练](manager/evolution.md#写入与审批演练)复用 GraphSpec 的字段映射、模板和分支选择。服务端根据评测快照固定工具契约和读写类型。隔离执行器只接受已验证的本地节点、模拟决定与模拟工具结果，不注册线上派发器，评测数据不能创建真实审批。发布时比对当前修订、在用版本、固定后的图与契约，并复查每条演练明细。

### 等待用户与恢复

`INTERACTION` 的 `PRESENT_OUTPUT` 只展示内容。`COLLECT_INPUT`、`USER_CHOICE`、`CONFIRM_ACTION`、`REVIEW_EDIT` 需要等待响应，自动化、MCP 执行、单流程对外 API 和评测不支持这些阻塞式交互。`CUSTOM` 未开放。`REVIEW_EDIT` 可从 `dataExpression` 或字段源预填 `uiRequest.prefilled`，`submit` 校验后回写，`reject` 只走拒绝分支。

已有节点可直接使用 [A2UI](agent.md#对话中的-a2ui)。Runtime 为符合条件的请求附带标准消息，保留原交互 ID、字段类型、校验、路由和快照。无需重画流程或转换历史数据。旧客户端仍按原组件展示。

- `COLLECT_INPUT` 支持 1–6 个简单文本或数值字段，可预填。`USER_CHOICE` 支持最多 12 项的简单单选。
- `PRESENT_OUTPUT` 支持最多 6 个标量字段的详情，或 1–12 行、最多 6 列的标量表格。配置渲染方案后最多 48 行，按每页 6 行查看。展示不挂起流程。
- 审阅、复杂表单、多选、确认和审批通过客户端适配器复用目录控件。文件内容保留在原上传控件中，确认与撤回仍走原处理器。审批内容不完整时禁止确认。文档面板复用字段和按钮，点击仍只回填草稿。自定义渲染、仅文本及无法完整表达的内容保留原组件。

在「列表」节点的「默认视图」选择表格、单据、柱状图、折线图或业务组件。单据使用 `{"type":"document"}`，每条记录按字段展示，保留表格切换。GraphSpec 在 `renderSchema` 中保存配置，例如以下按组比较时长的柱状图。

```json
{
  "columns": ["team", "duration"],
  "resultView": { "type": "bar", "labelIndex": 0, "valueIndex": 1 }
}
```

列序号从 0 起，分类和数值应指向不同的展示列。至少两行、分类唯一、数值可比较且单位相同才适合绘图。有序序列可用 `line`。流程作者选择图表即声明两列可比较。单位冲突仍会禁用图表，留空时只展示表格。使用 `{"type":"component","key":"team.capacity"}` 时由[宿主注册只读业务组件](developer/embed-chat.md#注册只读业务组件)。

进入 `WAITING` 时保存图、状态、所有者和执行上下文。提交时复核身份与原交互，原子领取恢复权，支持幂等重放。缺少快照时在派发前失败，不能从当前草稿推测或再次执行已完成的外部副作用。

流式公共文本只接受后端明确的 `message.delta`，节点输出用于轨迹，内部规划不转成公共回答。取消支持对进行中模型流的硬中断，不承诺撤销已发生的业务写入。Trace、自动化与评测见[运维](operations.md)，支持限制见[当前边界](status.md)。

## 从哪里执行

| 入口 | 调用者与版本 | 需要注意 |
| --- | --- | --- |
| 项目签名接口 | 业务系统精确签名，驱动本项目已发布的 Workflow | 支持同步、流式、异步、批量、信号恢复、断点、检查点与轨迹。`businessKey` 映射到 `sys.businessKey`，可按单号反查。`idempotencyKey` 跨实例去重，同键异参返回 409 |
| [个人空间](business/my-portal.md) | 登录员工通过「我的应用」同步运行已发布且获准使用的独立流程 | 员工直接运行与智能体调用分别授权。此入口不提供目标系统身份，不支持等待交互或人工审批。需要模型时先配置[应用限额](data.md#模型) |
| 单流程对外 API | 为指定 Workflow 启用密钥，以 `WORKFLOW_EXTERNAL_API` 身份运行。默认当前有效版本，可指定 `versionId` | 密钥需独立轮换、限流和吊销。文件、执行查询、取消和幂等按流程隔离。不支持需要人工响应的交互与审批 |
| [自动化](manager/automations.md) | 按 `CRON`、`ONCE` 或 `WEBHOOK` 触发。按固定版本核验授权人。员工委托与服务账号分开，核验失败时停止 | 入站事件要校验来源、映射字段并去重。设计无人值守流程时避开阻塞式交互 |

外发工作流回调和审批通知带有 `X-ReachAI-Delivery-Id`，接收端可按该标识去重。只有连接尚未建立或对端明确限流（HTTP 429）时最多重试一次。收到 5xx、响应超时或连接中断后，先按交付标识核对对端记录。HTTP 2xx 表示接收端已受理，不能证明收件人已查阅。

项目签名与单流程对外 API 的同步、异步和流式入口共用幂等记录。相同键要保持单号、会话、断点、超时和回调配置等执行条件一致。会话标识为 1 至 60 位英文字母、数字、点、下划线、冒号或连字符。遇到 409 先查询原执行并核对请求条件。流式重复请求返回原执行的终态或等待事件，执行中返回一次 `execution.snapshot`，可用其中的 `executionId` 继续查询。无法核实共享存储时停止新派发，先检查原执行状态。

执行中的取消请求先进入 `CANCELLING`。执行实例在节点派发和重试前检查共享状态，处理完在途调用后确认 `CANCELLED`。已发出的调用可能在外部系统继续执行。长时间停在取消中时，需要核对执行实例、业务回执和运行记录。已完成的执行保留原结果，选择终点检查点也不会重放末步。需要重跑时用分叉并核对写入影响。

具体地址、认证头、临时文件限额和 Webhook 签名见[公共路由](contracts/public-routes.md)。业务系统编程接入见 [Java 定义与调用](developer/java-definitions.md)。修补检查点、分叉和崩溃恢复时，先确认外部副作用是否已经发生。
