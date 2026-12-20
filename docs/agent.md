# Agent 与标准 Skill

以“分析本月销售”为例。分析口径固定、每次都要执行同样的查询时，把步骤定义成 [Workflow](workflow.md)。需要根据追问选择查询路径时，由 Agent 规划。要复用报表模板或分析脚本时，绑定经过审核的 Skill。三者可以组合，各自的版本和权限独立校验。

## Agent 配置

Agent 是稳定身份。模型、提示词、策略、记忆及可调用 Workflow 属于配置版本。正常业务入口使用已发布配置。管理端在 `agent:debug` 和项目授权通过后，可显式调试草稿，运行标记为 DEBUG。

控制台先读取 `/api/agents/{agentId}/config-versions/draft-context` 获取身份、草稿基线、线上版本与修订号。保存和复制分别使用 `draft-if-unchanged` 和 `copy-to-draft-if-unchanged`。保存时在同一事务中核对修订、更新基本信息和配置，启停独立生效。遇到冲突时保留编辑内容，禁止自动换用新修订重试。

发布前读取 `{configVersionId}/publication-context`，核对已保存草稿与 Workflow 版本，再用 `publish-if-unchanged` 提交原修订和完整的 `workflowVersions`。仅更新线上流程时提交线上配置 ID 和发生变化的 Workflow 目标版本 ID，原草稿保持独立。版本发生变化需重新审阅。发布人取自已验证身份。版本记录使用 `history?page=1&size=10`，每页最多 50 条。项目级外部客户端遵循 [Agent AI Coding](ai-coding.md#agent-api)。

### 插件扩展

在 **插件扩展** 中为当前 Agent 单独选择计算工具和消息事件，保存后先调试，再发布。计算工具沿用角色工具限制。消息规则只为本轮轨迹添加标签。调试摘要显示插件调用次数、命中的标签及不可用项数。工具与规则按插件版本和摘要固定，升级时要重新选择并发布。参见[出库复核示例和版本行为](developer/plugins.md#用出库复核助手验证四个扩展点)。

### 每一轮怎么选工具

AgentScope Supervisor 理解请求，从绑定的 Workflow 和本轮可用工具中选择执行路径，在配置上限内重规划。新建 Agent 默认 `STANDARD`。研发模式仍执行身份、风险和来源校验。规划步数、调用次数和超时不能由客户端提高。Workflow、A2A、托管执行器和 Agent 移交共用计划调用上限，审批续跑保留已用次数。单轮主回答、执行、压缩和补答共用总超时，等待人工交互后重新开始一轮。Agent 调用 Workflow 时，原始文本使用 `userInput` 或 `message`，结构化参数使用 `params`。仅显式开启沙箱并完成审核的脚本可执行。

| 任务 | 配置与行为 |
| --- | --- |
| 已有确定流程 | 绑定已发布的 Workflow 版本。绑定、发布和执行时核对目标版本与当前可用性。命中固定流程时优先使用它 |
| 需要按问题寻找业务接口或页面 | 打开[能力管理](#项目能力范围与加载)。能力范围受当前身份、项目和调用入口限制 |
| 需要复用操作说明或脚本 | 绑定[标准 Skill](#标准-skill) 的精确版本。脚本另行授权 |
| 需要交给专职助手 | `handoffAgents` 把同项目已发布的 `ACTIVE` Agent 暴露为 `handoff_to_<slug>`，发出 `agent.handoff`。传递已验证的执行身份、个人记忆上下文和取消信号，排除循环，最大深度为 3。跨项目协作走 A2A Hub |
| 需要独立执行环境完成任务 | 检查[托管任务委派](#托管任务委派)的版本配置、平台开关和本轮请求 |

[运行时注册工具](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/supervisor/AgentScopeSupervisorRuntimeAdapter.java)后，平台根据本轮实际注册结果[组装系统提示](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/supervisor/SupervisorPromptSupport.java)。Workflow、A2A、托管任务和 Agent 交接进入执行计划范围。按需查找的业务能力、页面工具、工作区和沙箱工具不填入 `workflowToolNames`。只读文档只注册读取、查找和受控面板工具。配置说明和历史结果不能增加权限。

只读调用可按策略并行。写操作串行，按目标契约和当前策略执行确认或审批。页面动作需要明确的页面意图。Agent 复用业务方法与 API 的契约，不能另行定义调用权限。

### 模型调用前后

Java、Python、Node.js 的 `ReachAgent.define(...)` 和平台配置 JSON 通过 `middleware` 设置钩子。

- `beforeModel` 支持 `contextPromptTemplate` 注入提示，`allowedToolsByRole` 和 `deniedTools` 进一步收窄工具。`beforeModelCapability` 只能调用同项目只读能力。页面只读快捷查询与记住的直达路径也受当轮计划允许范围约束。
- `contextPromptTemplate` 中的身份来自服务端。页面可提供 `pageKey`、`route`、`locale`、`timezone` 字符串，路由去掉查询串和片段后再使用。单项超过 512 个 UTF-16 码元或类型不符时置空。插入的值只展开一次。
- `afterModel` 支持 `PHONE`、`EMAIL`、`ID_CARD`、`BANK_CARD` 和自定义正则脱敏，以及关键词和正则输出检查。启用输出检查后，流式最终答复先缓冲再校验放行。`afterModelCapability` 同样限于同项目只读能力。

### 项目能力范围与加载

在「能力管理」选择「项目全部」或「自定义」时使用 `toolCatalogMode=PROJECT_CAPABILITIES`。关闭时使用 `ALLOW_LIST`，不注册项目发现工具。两种模式都沿用现有 Skill 和绑定 Workflow 的加载机制。

[运行时工具入口](../services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/supervisor/SupervisorProjectCapabilityToolbox.java)区分业务对话和评测。业务对话要求有效的嵌入会话及可信员工身份。控制台调试、自动化、A2A 不继承这组员工工具。评测走单独的只读入口。

`configJson.businessDiscovery` 控制业务接口（`interfaces`）、页面导航（`pages`）、页面操作（`actions`）、混合检索（`hybrid`）和单次候选数（`limit`，1–8，默认 8）。编辑器新建时四项均开启。项目接入时新建的默认助手显式启用接口、页面导航和页面操作。已发布助手不自动改版。未配置的旧版本只启用接口入口，页面须显式开启。评测只可使用已启用的只读接口。

**范围** 保存在 `businessDiscovery.scope`，与 Agent 配置一同版本化。无此字段时沿用项目全部。显式选择后，`projectCode` 必须与所属项目一致，草稿保存和发布时都会校验。切换为 `ALLOW_LIST` 可保留选择。

| 字段 | 规则 |
| --- | --- |
| `mode=ALL` | `follow=ALL` 跟随项目全部，`READ` 仅跟随只读。自定义选择保留但不参与匹配 |
| `mode=CUSTOM` | `modules` 按接入或页面模块 `module:<moduleKey>`、正式分类 `group:<id>` 配置 `ALL` 或 `READ`。一项可匹配多个分组，取并集 |
| `include` 和 `exclude` | 自定义模式按来源标识单选或排除。排除优先。固定选择将当前选中项转换为单项，移除该模块跟随规则。空范围没有直接调用权限 |

接口和员工发布流程以来源种类和来源标识区分。导航以页面键标识，页面操作以页面键和动作键组合标识。保存目录返回的键，名称和别名不参与授权。运行时按当前发布、分组和员工 ACL 筛选，调用前重验范围与版本。单独绑定的 Workflow、Skill 以及钩子沿用各自的授权路径。

**加载** 由 `strategy` 控制。编辑器和项目接入新建的默认助手使用 `AUTO`，存量配置缺省使用 `SEARCH`。自动模式合并本轮实际可用的接口、导航和操作，数量不超过 `threshold`（1–64，默认 12）且目录符合预算时全量加载，模型可直接使用本轮目录中的标识。手动 `FULL` 与自动模式都受 64 项和 16 KiB 目录预算限制。超限或无法完整加载时改用按需检索。运行结果中的 `capabilityLoadingDecision` 和 `capabilityLoadedCount` 记录选择结果与预加载数量。

员工预览只读默认租户的同步身份和当前发布目录，按草稿角色、入口和范围估算，不创建员工连接。预览不包含运行时中间件、宿主会话和页面桥的动态状态。流程提示只关联有权查看的已绑定流程版本直接引用的接口。

升级时依次更新 Capability、Control 和 Runtime，再更新管理端。所有实例升级后再发布新范围，防止旧 Runtime 忽略新配置。新 Runtime 使用带范围的内部路径，旧 Control 无法处理时拒绝调用。

| 条件 | 运行约束 |
| --- | --- |
| 可见范围 | 业务接口使用员工发布目录，页面使用已审核的页面目录。项目关闭员工使用、账号未同步或当前权限不足时不能调用。不可撤销动作不开放 |
| 写入 | 启用写审批时只提交审批，通过后以员工身份执行一次。提交审批时应告知用户仍待审批 |
| 用量 | 每轮最多 6 次查找、12 次调用。写入失败后本轮不重试 |
| 记录 | `decisionMode` 区分 `WORKFLOW` 与 `CAPABILITY`。调用进入日志和审计导出，运行记录中的能力调用只保留名称和参数名 |

#### 候选检索与复核

- 控制服务先按项目、员工、ACL 和当前发布或审核版本筛选。接口使用员工发布目录。页面导航只列出至少有一个获准动作的页面，页面操作可自行导航。精确名称或编码优先，BM25 与向量相似度按倒数排名融合，最多 32 项参与可选重排。通过 MCP 发布的 Workflow 只参与词法匹配。已绑定的 Workflow 和 Skill 不进入此检索。
- 向量与重排实例分别由 `embeddingModelInstanceId`、`rerankModelInstanceId` 指定，留空时读取 Control 的 `REACHAI_DISCOVERY_EMBEDDING_MODEL`、`REACHAI_DISCOVERY_RERANK_MODEL`。模型服务按项目校验实例权限。未设置或模型异常时保留其他可用的匹配方式。关闭混合检索后只做精确匹配与 BM25。Control 的单次在线向量或重排请求默认最多等待 3500 毫秒，可通过 `REACHAI_DISCOVERY_MODEL_TIMEOUT_MS` 调整，上限 10000 毫秒。
- 仅缓存目录文本向量，按租户、项目、类型、模型实例和内容摘要隔离，进程内最多 12000 条，30 分钟过期。冷启动同步处理最多 48 个缺失项，其余后台分批补齐。每次均按当前可见目录重算，缓存不提供调用授权。
- 页面工具只接受本轮全量加载或对应检索返回的引用。Control 复核有效嵌入会话、员工、Agent 白名单、动作权限、提交策略、审核修订与契约摘要。直接操作限静态路由的已审核 `PAGE_READ` 或 `PAGE_LOCAL_DRAFT`，只传用户明确提供的标量字段，页面桥确认后执行。独立导航不会触发关联动作。持久化操作、主管审批动作、整页重载后的续办继续使用受控业务流程。

### 直达流程与推理沉淀

[流程进化](manager/evolution.md)帮助开发者从重复请求中识别可以固定的步骤。高频只说明值得检查，不能证明流程安全。

- **直达回答**。回复节点开启 `directAnswer` 后，只有风险下限为 `READ` 且节点满足只读限制的流程才能直达。明确匹配时，模型可直接调用一个流程，运行时记录单步计划，原样交付流程回复。流程内部的模型节点仍可能调用模型。
- **生成与启用**。全只读链可生成直达草稿，有 Agent 与 Workflow 发布权限的人确认后才一键发布并绑定新版本。项目另行开启只读自动结晶后，可按小时固化高热只读单步请求。含写操作的链只生成带 `HUMAN_APPROVAL`、`RUNNER` 审批及批准和拒绝分支的草稿，交给 Studio 审核。
- **重复请求**。模型选中直达流程并原样交付回答后，在可信身份、同一会话且没有持久会话记忆或其他上下文时，完全相同的问题可跳过模型选工具。只匹配当前仍可执行的直达流程，发布契约和绑定契约均须明确只接收 `question` 且禁止额外字段。有其他业务输入、上下文依赖或条件无法确认时仍交给模型。记忆只在 Runtime 内存中，服务重启后重新积累。

相关接口包括 `GET /api/flow-evolution/overview`、`POST /api/flow-evolution/crystallize`、`PUT /api/flow-evolution/projects/{projectCode}/auto-enable`（独立流程进化中心），以及兼容单助手面板的 `GET /api/agents/{agentId}/learned-flows`、`POST /api/agents/{agentId}/learned-flows/draft`、`POST /api/agents/{agentId}/learned-flows/enable`。运行记录用 `directFlow`、`directFlowDelivered` 标出直达流程。用量页「费用」里的「推理与流程」按靠推理完成、走固定流程、普通对话三类统计次数、平均耗时和 Token（`GET /api/mcp/usage/routes`）。

## 项目背景与当前页面

在 [项目详情](developer/connect-project.md#填写项目背景) 维护项目级业务背景。Agent 的正常模型对话按可信项目身份读取最新背景，最长 3000 个 UTF-16 码元。项目不匹配或读取失败时不使用该背景。评测不自动加载实时背景。SDK 注册、心跳和凭据补发保留已有背景。项目更新请求省略 `projectBackground` 或传 `null` 保留原值，显式空白清空。

嵌入会话可附带[当前页面和近期操作](integration.md#嵌入业务页面)。背景和页面信息在当轮发往模型时加入，独立于用户消息、个人记忆和 Workflow 输入。它们可以帮助解释术语和操作线索，不能修改授权或替代实时查询。模型回复可能引用其中内容。直接执行、审批续跑等未发起模型对话的路径不依赖这些信息。

## 工作环境

Agent 请求可通过顶层 `workspace` 提供本轮用户上下文。Runtime 的 `WorkspaceContracts` 解析类型，AgentScope 根据当前环境注入工具。文档环境提供正文分段、UTF-16 选区、页布局、查找、提议修订、批注、高亮、候选稿和受控面板。未带有效环境时不注入这些工具。工具结果通过 `metadata.workspaceResult` 交付，调用者传入的同名元数据不能充当结果。环境不授予业务数据权限。

个人工作台未选择 Agent 时，Control 校验登录用户的草稿归属与基准版本，Runtime 通过模型目录的 `firstActiveLlmId()` 选择首个启用的 LLM。通用文档助手使用服务端创建的临时执行配置，仅提供文档工具，不查询已发布 Agent，不挂载企业规则、业务能力、知识库、工作流或长期记忆。会话按用户和文档隔离。没有启用的模型时提示管理员配置，不切换到企业 Agent。

选择已发布 Agent 后，仅在该 Agent 的已发布配置与本轮授权范围内使用标准 Skill、知识库、业务能力与工作流。两种模式的临时指令均作为用户材料发送。已授权的脚本通过原有办公文件沙箱读取用户选择的副本。只有显式提交的本轮 DOCX 能进入候选文件预览。更多操作见[文档工作台接入](developer/embed-documents.md)。

## 记忆与知识

| 来源 | 如何使用 |
| --- | --- |
| 会话 | Runtime 按身份和会话隔离上下文。超大工具结果可卸载到加密短期工件。内部规划和推理不作为公共内容输出 |
| [个人记忆](data.md#个人记忆) | 可独立控制召回。写入只支持关闭或由用户明确要求写入。所有者来自已验证身份，不能由请求体指定。旧身份域的记录不会自动合并 |
| [知识库](data.md#知识库) | 通过已发布的知识问答 Workflow 使用，遵守检索授权和证据策略 |
| [业务索引](data.md#业务索引) | 用于发现。读取内容前按当前身份回源鉴权 |

## 托管任务委派

`configJson.managedExecutor` 缺省或 `enabled=false` 时禁用委派。启用后默认手动，调用端在本轮消息请求体顶层传布尔值 `managedExecutorRequested: true` 才能开放启动工具。版本设置 `autoRouteEnabled=true` 且[平台自动路由](operations.md#执行器版本与托管任务)开启时，AgentScope 可自行规划委派。它会考虑已有工具能否完成、仓库上下文、跨文件操作、反复验证、时间和成本，不设复杂度分数阈值。允许启动仍需模型规划并调用 `managed_executor.start`，生产变更须走受治理的 Workflow。

真实任务使用已发布版本、可信交互身份和项目授权。执行器、权限、模型引用和验收配置由版本固定，每轮最多启动一次。`GET /api/sandbox/executor-options` 返回 `providers` 和平台级 `autoRouteEnabled`，提交时仍要校验项目、规格与容量。运行元数据 `managedExecutorMode` 表示实际策略，`managedExecutorStartAvailable` 表示本轮能否发起，实际调用见工具记录。配置方法见[选择托管执行器](developer/agent.md#选择托管执行器)。

## 标准 Skill

Skill 是包含 `SKILL.md` 的标准目录，平台用 ZIP 传输。单包导入一个 Skill。仓库包先发现候选，再选择一个子树，统一经过校验、审核和发布。不能从 publisher 字符串或下载地址推断可信。

| 范围 | 访问约束 |
| --- | --- |
| PRIVATE | 所有者与平台管理员 |
| PROJECT | 对应项目权限，只绑定同项目 Agent |
| SHARED / PUBLIC | 相应全局读取、导入与绑定权限 |

Control 在保存和发布 Agent 配置时重新证明可见性、作用域、版本与摘要。Runtime 使用受证明的精确绑定。升级显式选择 PUBLISHED 版本，不自动跟随 latest。项目级 Skill 不得借移动 Agent 绕过隔离。

运行前复核状态、ZIP / 文件树摘要和 Host 能力。必需 Skill 失败则阻断，可选 Skill 按策略跳过并记录原因，不回退到未校验缓存。MODEL_SELECTED 按需加载，ALWAYS 固定主说明，EXPLICIT 不在普通对话中自动激活。

脚本策略与内容加载分开。新绑定和更换版本默认 `scriptPolicy=DENY`，编辑同一版本保留已有策略。开启 `SANDBOX_REVIEWED` 须具备全局 `skill:script:approve` 权限，保存时由 Control 复核，AI Coding 凭据不能批准脚本。Runtime 必须显式启用独立沙箱（`reachai.runtime.skill-sandbox.backend=sidecar`，其他后端见[支持范围](status.md)）。Agent 仅通过 `execute_skill_script` 执行不可变清单已登记的 Python 3、Node.js 或 POSIX Shell 脚本，Skill 的文字指令不授予业务权限。

### 沙箱授权

Agent 版本的 `configJson.sandbox` 保存开关、环境和文件权限。未配置该字段的旧版本沿用已审批的脚本策略。显式关闭会阻止脚本和自主代码执行。全局 `skill:script:approve` 或平台管理员可指定环境，只有平台管理员可授权模型自行编写 Python 或 JavaScript。执行前须验证 Worker 的隔离能力。文件读取、回传和会话复用分别授权，执行任务结束即释放占用。

### 运行要求

Skill 包可在 `SKILL.md` 同级提供 [reachai-sandbox.json 示例](../examples/skills/sales-growth/reachai-sandbox.json)。导入时将契约写入该版本的 `packageManifest.sandbox`。无此文件的包保持原有行为。

- `required` 是去重的小写组件 ID 列表，例如 `python`、`pandas` 或 `libreoffice`。
- `entrypoints[].path` 只能指向包内已登记的 `scripts/` 脚本。需要按顺序执行时，`steps` 列出 1 到 6 个脚本，以入口脚本结尾。省略时只执行入口。
- `inputs` 和 `outputs` 描述名称与类型的映射。包只描述需求，不能指定 Worker、授权程序、选择用户身份或扩大文件访问范围。

[销售增长示例](../examples/skills/sales-growth/SKILL.md)使用 Python 标准库。将示例目录中的 `SKILL.md`、`reachai-sandbox.json` 和 `scripts` 一起打包为 ZIP，导入审核并绑定该版本。执行时选中[销售明细 CSV](../examples/skills/sales-growth-input.csv)，检查输出的「经营月报.csv」及 `summary.total=490`，增长超过 30% 的部门应为华东和西南。

自动匹配优先使用管理员为该 Skill 指定的环境。没有专属绑定时，先尝试默认环境，再按配置顺序寻找兼容的共享环境。显式指定的环境或管理员绑定的专属环境不满足条件时，须先处理配置或依赖问题。运行前还会检查当前执行节点的状态、语言和组件。

## 办公文件

启动前核对[办公文件存储与验证](operations.md#办公文件存储与验证)。将 `examples/skills/office-summary` 作为标准包导入、审核，启用 `SANDBOX_REVIEWED`，绑定版本并发布助手。办公脚本通过环境变量定位目录。只把可交付的文件写入输出目录，避免把文件内容写到标准输出和错误输出，这些文本会交给模型。

| 变量 | 生命周期 |
| --- | --- |
| `REACHAI_INPUTS_DIR` | 本次选择的文件，以及同一轮同一 Skill 此前成功生成的文件，同名以新版为准 |
| `REACHAI_WORK_DIR` | 同轮同一 Skill 的临时文件，每次成功执行后传给下一步，结束即丢弃 |
| `REACHAI_OUTPUTS_DIR` | 每次从空目录开始，单次脚本成功、校验通过后批量归档，记录版本、摘要、来源和运行标识 |

仅支持扁平文件名。输入与产物支持 xlsx、docx、pptx、csv、txt、json、png、pdf。单文件不超过 4 MiB，传入或传出每个方向连同临时文件最多 8 个、共 8 MiB。每个会话代次最多保存 32 个文件、24 MiB。文件保留 24 小时，清除上下文后旧代次不再可见。工作区受租户、用户、项目、助手、会话和代次约束。文件内容由脚本处理，模型收到文件名和执行结果。上传的模板与文件中的文字均按数据处理。

分享使用外部员工 ID，在同一租户、项目、助手下创建收件箱副本。发送时校验 ID 格式，无法核实收件人姓名。定时报表按租户、项目和员工归集，项目中不同助手能读取该员工的报表列表。接收后在当前对话创建独立副本，每份副本从创建起保留 24 小时。删除原件、忽略或清除上下文不会撤回其他副本。

## 内置包与来源

内置包随 Control 发布，使用 `BuiltinAgentSkillSource` 和版本摘要清单维护同版本同字节。修改说明、参考文档、脚本或内嵌资源必须升版本并更新 [builtin-agent-skill-releases.json](../services/reachai-control-service/src/test/resources/builtin-agent-skill-releases.json)，不能覆盖已有版本或绑定。

外部 Skill 市场引入固定来源与不可变版本，仍走相同的范围、校验和审核链。标准 Skill 与业务能力、MCP Tool 的职责不合并。

运行记录沉淀由 [AgentSkillRunCaptureService](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/agentskill/AgentSkillRunCaptureService.java)确定性生成草稿。只描述工具、字段与调用顺序，不带真实业务参数值。保存进入 REVIEW_PENDING，再经原审核发布流程。员工按项目权限下载已发布包，不自动发布或推送到其 AI 工具。

控制台可在不改动版本字节的前提下在线更新 Skill 显示名称与简介（`PATCH /api/skills/{skillId}`）。对非内置 Skill，支持在线新建（`POST /api/skills/author`）以及在线修改或新增包内文本文件生成不可变新版本（`POST /api/skills/{skillId}/versions/{versionId}/edit`），旧版本与已有 Agent 绑定保持不变。含脚本版本须经审核。无脚本且操作人同时具备审核与发布权限时可直接发布。详情页通过内部接口展示已精确锁定该 Skill 的活跃 Agent 与版本，有权成员可在详情页直接下载指定版本 ZIP 包（`GET /api/skills/{skillId}/versions/{versionId}/package`）。
