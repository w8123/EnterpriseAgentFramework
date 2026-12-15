# Agent 与标准 Skill

## Agent 配置

Agent 是稳定身份；模型、提示词、策略、记忆及可调用 Workflow 属于配置版本。正常业务入口使用已发布配置；管理端在 `agent:debug` 和项目授权通过后，可显式调试草稿，运行标记为 DEBUG。

AgentScope Supervisor 负责理解、规划、从版本化 Workflow-as-Tool 白名单选择零个或多个流程，并在上限内重规划。新建 Agent 默认 STANDARD；研发模式不绕过风险、身份或来源保护。规划步数、调用次数与超时来自配置，不由客户端字段提升。

只读调用可按策略并行，写操作串行并进入确认；页面动作需要明确的页面意图。Agent 不直接维护第二套业务方法/API 契约。绑定、发布和执行都核对精确目标版本及当前可用性。

Agent 配置另支持两项编程式运行治理能力（同步开放给 Java / Python / Node.js `ReachAgent.define(...)` 与平台配置 JSON）：
- **执行前后钩子管线（`middleware`）**：`beforeModel` 支持安全上下文提示词注入（`contextPromptTemplate`）、按角色收敛可用工具白名单（`allowedToolsByRole` / `deniedTools`）及同项目只读 `@ReachCapability` 前置钩子（`beforeModelCapability`）；`afterModel` 支持内置 `PHONE` / `EMAIL` / `ID_CARD` / `BANK_CARD` 与自定义正则 PII 脱敏、关键词/正则输出护栏（启用输出护栏时自动缓冲流式最终答复校验后释放）及同项目只读后置钩子（`afterModelCapability`）。
- **同项目轻量多智能体移交（`handoffAgents`）**：将同项目已发布的专职 `ACTIVE` Agent 投影为 `handoff_to_<slug>` 工具，发出 `agent.handoff` 事件并保留受验执行身份、个人记忆上下文与协作取消；强制单项目隔离、循环排除与最大深度 `3`（跨项目委派仍由 A2A Hub 治理）。

### 使用项目全部已接入能力

「按需查找项目业务能力」对应 `toolCatalogMode=PROJECT_CAPABILITIES`。关闭时使用 `ALLOW_LIST`，不注册项目发现工具。两种模式都沿用现有 Skill 和绑定 Workflow 的加载机制。

`configJson.businessDiscovery` 控制业务接口（`interfaces`）、页面导航（`pages`）、页面操作（`actions`）、混合检索（`hybrid`）和单次候选数（`limit`，1–8，默认 8）。编辑器新建时四项均开启。未配置的旧版本只启用接口入口，页面须显式开启。评测只可使用已启用的只读接口。

- 控制服务先按项目、员工、ACL 和当前发布或审核版本筛选。接口使用员工发布目录。页面导航只列出至少有一个获准动作的页面，页面操作可自行导航。精确名称或编码优先，BM25 与向量相似度按倒数排名融合，最多 32 项参与可选重排。通过 MCP 发布的 Workflow 只参与词法匹配。已绑定的 Workflow 和 Skill 不进入此检索。
- 向量与重排实例分别由 `embeddingModelInstanceId`、`rerankModelInstanceId` 指定，留空时读取 Control 的 `REACHAI_DISCOVERY_EMBEDDING_MODEL`、`REACHAI_DISCOVERY_RERANK_MODEL`。模型服务按项目校验实例权限。未设置或模型异常时保留其他可用的匹配方式。关闭混合检索后只做精确匹配与 BM25。Control 的单次在线向量或重排请求默认最多等待 3500 毫秒，可通过 `REACHAI_DISCOVERY_MODEL_TIMEOUT_MS` 调整，上限 10000 毫秒。
- 仅缓存目录文本向量，按租户、项目、类型、模型实例和内容摘要隔离，进程内最多 12000 条，30 分钟过期。冷启动同步处理最多 48 个缺失项，其余后台分批补齐。每次均按当前可见目录重算，缓存不提供调用授权。
- 页面工具只接受本轮对应检索返回的引用。Control 复核有效嵌入会话、员工、Agent 白名单、动作权限、提交策略、审核修订与契约摘要。直接操作限静态路由的已审核 `PAGE_READ` 或 `PAGE_LOCAL_DRAFT`，只传用户明确提供的标量字段，页面桥确认后执行。独立导航不会触发关联动作。持久化操作、主管审批动作、整页重载后的续办继续使用受控业务流程。

| 项 | 规则 |
| --- | --- |
| 能力来源 | 业务接口沿用员工发布目录，页面使用已审核的页面目录。不可撤销动作不开放 |
| 身份 | 只对业务系统内对话中已验证的员工生效，以该员工在业务系统里的账号和角色调用；控制台调试、自动化、A2A 没有这组工具 |
| 权限 | 沿用调用权限规则；项目关闭「员工使用」或账号未同步时，助手查不到也调不了 |
| 写入 | 项目开着「写操作需要审批」时，写入只提交审批，通过后以员工身份执行一次；助手如实告知「已提交审批」 |
| 用量 | 每轮最多 6 次查找、12 次调用；写入失败后本轮不重试 |
| 记录 | 每次调用进调用日志和审计导出，工具显示为「业务系统内的助手」；运行记录只留能力名和参数名，不留参数值 |

绑定的 Workflow 仍然优先：有匹配的流程就走流程，没有才由模型查找能力并决定调用顺序。运行记录的 `decisionMode` 区分两者：`WORKFLOW` 是固定流程，`CAPABILITY` 是模型推理。

### 直达流程与推理沉淀

未知的请求第一次走推理，重复出现的请求改走固定流程，减少模型轮次、耗时和 token。

| 项 | 规则 |
| --- | --- |
| 直达回答 | Workflow 回复节点打开「直达回答」（`directAnswer`）后，流程回复原样作为最终回答，不再经过计划和改写两轮模型调用 |
| 适用流程 | 只对已验证的只读流程生效：节点只有只读业务方法和纯计算、模型节点，风险下限为 READ |
| 调用方式 | 请求明确匹配一个直达流程时，模型可不写计划直接调用，运行时记录单步计划；一轮只走一个直达流程，其他情况走原有计划路径 |
| 沉淀建议 | 「流程进化」（`/evolution`）聚合近 7/30/90 天业务系统内对话的高频单步/多步（1–4 步）推理热区、已固化直达流与报错热区；Agent 配置页继续保留单步只读沉淀建议 |
| 生成草稿 | 只读链可生成开启 `directAnswer` 的直达工作流草稿；含写操作的链路绝不静默启用，仅生成带 `HUMAN_APPROVAL`（`RUNNER` 审批门禁与批准/拒绝分支）的草稿并跳转 Studio 审核 |
| 确认启用 | 仅全只读链支持一键启用，由具备 Agent 和 Workflow 发布权限的人确认后，发布直达流程并发布带该流程的助手新版本；项目开启「只读自动结晶」后每小时自动固化高热只读单步请求 |
| 第二次跳过选工具 | 模型选中直达流程并原样交付回答后，在可信身份、同一会话且没有持久会话记忆或其他上下文时，完全相同的问题可跳过模型选工具。只匹配当前仍可执行的直达流程，发布契约和绑定契约均须明确只接收 `question` 且禁止额外字段；有其他业务输入、上下文依赖或条件无法确认时仍交给模型。记忆只在 Runtime 内存中，服务重启后重新积累 |

接口：`GET /api/flow-evolution/overview`、`POST /api/flow-evolution/crystallize`、`PUT /api/flow-evolution/projects/{projectCode}/auto-enable`（独立流程进化中心），以及兼容单助手面板的 `GET /api/agents/{agentId}/learned-flows`、`POST /api/agents/{agentId}/learned-flows/draft`、`POST /api/agents/{agentId}/learned-flows/enable`。运行记录用 `directFlow`、`directFlowDelivered` 标出直达流程。用量页「费用」里的「推理与流程」按靠推理完成、走固定流程、普通对话三类统计次数、平均耗时和 Token（`GET /api/mcp/usage/routes`）。

## 记忆与知识

| 能力 | 归属与用法 |
| --- | --- |
| 会话记忆 | Runtime 保存同一会话上下文，按会话与身份隔离 |
| 个人长期记忆 | Control 维护 canonical 数据，Knowledge 提供可重建检索投影 |
| 知识库 | 通过已发布知识问答 Workflow 使用，检索授权与证据策略见[数据与模型](data.md) |
| 业务索引 | 只用于发现，消费内容前按当前身份回源鉴权 |

Agent 的记忆策略决定是否召回、提取及何时写入。用户说“记住……”时直接生效；个人记忆分「个人记忆 / 项目记忆」两层，每层下用户自建分组，在“我的记忆”里新增、编辑、删除，不设候选和审计；所有者取自已验证身份，不能从请求体接受。新版源码中嵌入用户的个人记忆默认按已验证的业务系统身份隔离；旧记录保留原身份域，不自动合并。跨系统可信绑定与目标环境验收条件见[当前边界](status.md)。长期记忆、短期会话、大结果工件不能互相混用。

上下文工程只压缩会话或卸载超大 Tool 结果；完整结果作为 Runtime 加密短期工件保存。内部规划和 reasoning 不作为公共内容输出，配置是否启用以服务设置为准。

## 标准 Skill

Skill 是包含 `SKILL.md` 的标准目录，平台用 ZIP 传输。单包导入一个 Skill；仓库包先发现候选，再选择一个子树，统一经过校验、审核和发布。不能从 publisher 字符串或下载地址推断可信。

| 范围 | 访问约束 |
| --- | --- |
| PRIVATE | 所有者与平台管理员 |
| PROJECT | 对应项目权限，只绑定同项目 Agent |
| SHARED / PUBLIC | 相应全局读取、导入与绑定权限 |

Control 在保存和发布 Agent 配置时重新证明可见性、作用域、版本与摘要；Runtime 使用受证明的精确绑定。升级显式选择 PUBLISHED 版本，不自动跟随 latest；项目级 Skill 不得借移动 Agent 绕过隔离。

运行前复核状态、ZIP / 文件树摘要和 Host 能力。必需 Skill 失败则阻断，可选 Skill 按策略跳过并记录原因，不回退到未校验缓存。MODEL_SELECTED 按需加载，ALWAYS 固定主说明，EXPLICIT 不在普通对话中自动激活。

脚本策略与内容加载分开。新绑定和更换版本默认 `scriptPolicy=DENY`，编辑同一版本保留已有策略。开启 `SANDBOX_REVIEWED` 须具备全局 `skill:script:approve` 权限，保存时由 Control 复核，AI Coding 凭据不能批准脚本。Runtime 必须显式启用独立沙箱（`reachai.runtime.skill-sandbox.backend=sidecar`，其他后端见[支持范围](status.md)）。Agent 仅通过 `execute_skill_script` 执行不可变清单已登记的 Python 3、Node.js 或 POSIX Shell 脚本，Skill 的文字指令不授予业务权限。

Agent 配置的旧版 `/config-versions/draft`、`/{configVersionId}/publish` 和 `/{configVersionId}/copy-to-draft` 写入口在 Control 与 Runtime 均返回 `409 AGENT_DRAFT_REVISION_REQUIRED`，不再修改配置。控制台客户端先读取 `/api/agents/{agentId}/config-versions/draft-context`，再使用 `draft-if-unchanged`、`publish-if-unchanged` 或 `copy-to-draft-if-unchanged` 并原样提交修订；不能由旧接口代取最新修订后自动执行。项目级外部客户端遵循 [Agent AI Coding](ai-coding.md#agent-api)。

### 托管任务委派

`configJson.managedExecutor` 缺省或 `enabled=false` 时禁用委派。启用后默认手动，调用端在本轮消息请求体顶层传布尔值 `managedExecutorRequested: true` 才能开放启动工具。版本设置 `autoRouteEnabled=true` 且[平台自动路由](operations.md#执行器版本与托管任务)开启时，AgentScope 可自行规划委派。它会考虑已有工具能否完成、仓库上下文、跨文件操作、反复验证、时间和成本，不设复杂度分数阈值。允许启动仍需模型规划并调用 `managed_executor.start`，生产变更须走受治理的 Workflow。

真实任务使用已发布版本、可信交互身份和项目授权。执行器、权限、模型引用和验收配置由版本固定，每轮最多启动一次。`GET /api/sandbox/executor-options` 返回 `providers` 和平台级 `autoRouteEnabled`，提交时仍要校验项目、规格与容量。运行元数据 `managedExecutorMode` 表示实际策略，`managedExecutorStartAvailable` 表示本轮能否发起，实际调用见工具记录。配置方法见[选择托管执行器](developer/agent.md#选择托管执行器)。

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

这项功能适用于绑定了已审核脚本的员工助手和嵌入会话。按 `deploy/reachai.env.example` 开启 sandbox profile、sidecar 和共享密钥，选择 `REACHAI_SANDBOX_IMAGE_SUFFIX=-office`，将 `REACHAI_OFFICE_WORKSPACE_ROOT` 指向 Runtime 可写的专用持久目录。留空关闭文件存储。镜像构建目标为 `sandbox-office`，依赖见 `sandbox-worker/office-requirements.txt`。默认的 `REACHAI_OFFICE_STORAGE=local` 仅适用于单实例 Runtime。目录内含原文件数据，应限制访问并按业务要求配置卷加密。不要让多个进程共享该目录。

多实例使用 `REACHAI_OFFICE_STORAGE=s3`，此时不使用本地目录。为各副本配置同一专用桶和 `REACHAI_OFFICE_S3_ENDPOINT`、`REACHAI_OFFICE_S3_BUCKET`、`REACHAI_OFFICE_S3_REGION`。仅向 Runtime 注入 `REACHAI_OFFICE_S3_ACCESS_KEY` 和 `REACHAI_OFFICE_S3_SECRET_KEY`，Compose 可从启动进程的环境传入，避免写进共享环境文件。服务端必须支持单次 PUT 的 `If-None-Match: *` 与 `If-Match` 条件写入。对 `reachai-office/v1/` 配置加密和一天过期规则，启用版本控制的桶还需清理非当前版本。应用按文件过期时间过滤，桶的物理删除按对象最近写入时间和存储端调度执行。切换后端不会搬迁旧文件。

将 `examples/skills/office-summary` 作为标准包导入、审核，启用 `SANDBOX_REVIEWED`，绑定版本并发布助手。办公脚本通过环境变量定位目录。只把可交付的文件写入输出目录，避免把文件内容写到标准输出和错误输出，这些文本会交给模型。

| 变量 | 生命周期 |
| --- | --- |
| `REACHAI_INPUTS_DIR` | 本次选择的文件，以及同一轮同一 Skill 此前成功生成的文件，同名以新版为准 |
| `REACHAI_WORK_DIR` | 同轮同一 Skill 的临时文件，每次成功执行后传给下一步，结束即丢弃 |
| `REACHAI_OUTPUTS_DIR` | 每次从空目录开始，单次脚本成功、校验通过后批量归档，记录版本、摘要、来源和运行标识 |

仅支持扁平文件名。输入与产物支持 xlsx、docx、pptx、csv、txt、json、png、pdf。单文件不超过 4 MiB，传入或传出每个方向连同临时文件最多 8 个、共 8 MiB。每个会话代次最多保存 32 个文件、24 MiB。文件保留 24 小时，清除上下文后旧代次不再可见。工作区受租户、用户、项目、助手、会话和代次约束。文件内容由脚本处理，模型收到文件名和执行结果。上传的模板与文件中的文字均按数据处理。

分享使用外部员工 ID，在同一租户、项目、助手下创建收件箱副本。发送时校验 ID 格式，无法核实收件人姓名。定时报表按租户、项目和员工归集，项目中不同助手能读取该员工的报表列表。接收后在当前对话创建独立副本，每份副本从创建起保留 24 小时。删除原件、忽略或清除上下文不会撤回其他副本。

可用 `node scripts/check-office-image.mjs` 构建并验证临时镜像。验证已发布助手时，仅使用独立测试环境，提供以 `/api/embed` 结尾的 `REACHAI_OFFICE_ACCEPT_URL`、助手 ID `REACHAI_OFFICE_ACCEPT_AGENT`、短期 Embed Token `REACHAI_OFFICE_ACCEPT_TOKEN` 及其签发时的页面实例 ID `REACHAI_OFFICE_ACCEPT_PAGE_INSTANCE`。测试令牌的页面标识为 `office-acceptance`，路由为 `/office-acceptance`。本机 Python 需要安装 openpyxl。设置 `REACHAI_OFFICE_ACCEPT_CONFIRM=yes` 后运行 `node scripts/check-office-published-agent.mjs`。脚本会新建会话、上传合成数据、触发两轮模型调用，校验汇总金额、图表、Word 附录、旧版本和幻灯片。脚本删除下载到本机的临时文件，测试站保留会话与执行记录。

## 内置包与来源

内置包随 Control 发布，使用 `BuiltinAgentSkillSource` 和版本摘要清单维护同版本同字节。修改说明、参考文档、脚本或内嵌资源必须升版本并更新 [builtin-agent-skill-releases.json](../reachai-control-service/src/test/resources/builtin-agent-skill-releases.json)，不能覆盖已有版本或绑定。

外部 Skill 市场引入固定来源与不可变版本，仍走相同的范围、校验和审核链。标准 Skill 与业务能力、MCP Tool 的职责不合并。

运行记录沉淀由 [AgentSkillRunCaptureService](../reachai-control-service/src/main/java/com/enterprise/ai/control/agentskill/AgentSkillRunCaptureService.java)确定性生成草稿；只描述工具、字段与调用顺序，不带真实业务参数值。保存进入 REVIEW_PENDING，再经原审核发布流程。员工按项目权限下载已发布包，不自动发布或推送到其 AI 工具。

控制台可在不改动版本字节的前提下在线更新 Skill 显示名称与简介（`PATCH /api/skills/{skillId}`）；对非内置 Skill，支持在线新建（`POST /api/skills/author`）以及在线修改或新增包内文本文件生成不可变新版本（`POST /api/skills/{skillId}/versions/{versionId}/edit`），旧版本与已有 Agent 绑定保持不变。含脚本版本须经审核；无脚本且操作人同时具备审核与发布权限时可直接发布。详情页通过内部接口展示已精确锁定该 Skill 的活跃 Agent 与版本，有权成员可在详情页直接下载指定版本 ZIP 包（`GET /api/skills/{skillId}/versions/{versionId}/package`）。
