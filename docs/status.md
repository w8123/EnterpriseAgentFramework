# 当前边界

本页集中说明各模块当前的实现边界、升级依赖与仍需在目标部署环境继续验证的条件。产品概念与正式规则见各主题参考文档；本页不保存历史批次、提交记录或执行授权。

## 全局升级前提

模型服务内部签名鉴权在已有环境上线前，须先按 [数据库升级清单](../sql/README.md) 补齐防重放表 `model_internal_auth_nonce`，配套同时升级三个下游调用服务，并在真实环境中验收模型管理、流式对话与知识向量化；本地单元测试与隔离夹具不代表目标现网环境已完成升级。

## 1. 接入、SDK 与 HTTP API 边界

| 范围 | 当前实现边界与待验条件 |
| --- | --- |
| Java 代码定义与本地运行 | Java 8 应用主推混合模式（`@ReachCapability` 业务方法 + Starter 自动装配的统一 `ReachAiClient` 调用平台模型对话/容灾降级/流式/结构化自愈/向量/重排、版本化提示词库、项目隔离实体存储 `ReachStore`、支持多查询 RRF 与相邻段落父上下文扩展的知识库，以及工作流断点/时间旅行/反馈/Span），同时可选通过代码登记 Agent（支持同项目移交与前后钩子管线）与 Workflow 草稿（`ReachWorkflow.define(...)` 与全节点 `ReachGraph.workflow(...)`，含受控回边循环、状态归约、动态扇出、知识检索多查询改写/相邻切片扩展与子流程挂起）；配套 `ReachEvalRunner` 与 `ReachTracer` 供 CI 评测与客户端链路埋点；管理端已打通独立「提示词库」（`/prompts`）管理页、模型实例有序容灾备选链、Agent 同项目移交与对话钩子界面、「项目详情 → 项目资源授权」动态别名配置抽屉、Workflow Studio 受控回边/状态归约/动态集合扇出/子流程挂起/高级知识检索配置与「参数热调」抽屉（源码抽屉支持实时导出完整 Java / Python / Node.js 代码），以及运行中心/调试台「检查点与时间旅行」抽屉（含执行反馈一键沉淀到 EvalOps v2 评测集）；Agent 可绑定获准项目的 Codex 只读分析执行器。JDK 17 `reachai-workflow-jvm` 进程内生产运行仅限只读方法链/只读图（默认对平台治理节点 fail-closed，单元测试支持受控循环、状态归约、`DYNAMIC_MAP`、断点与 `forkAndReplay` 本地时间旅行，并可显式开启 `enableInteractiveTesting()` 与外部 Mock 桩验证 `REVIEW_EDIT`/审批挂起恢复及 `agentTools` 循环），真实写操作与人工审批在生产须走平台编排；新版提示词库 / Studio / 模型容灾 / 时间旅行 / Agent 概览手册截图待在一键体验环境重拍 |
| 多语言 SDK（C# / Python / Node.js / PHP / Go） | 五种语言 SDK（ASP.NET Core 10、FastAPI、Express、原生 PHP/Laravel 8+/ThinkPHP 6–8、Go `net/http`）均已完成共享签名协议向量、参数契约、身份桥、Embed 换票、会话撤销、业务索引以及项目签名消费客户端（`ReachAiResources` 模型/高级知识检索/提示词库/`ReachStore` 与 `ReachWorkflowClient` 工作流运行/检查点/Time-Travel/反馈/Span）对齐；其中 Python `reachai-fastapi` 与 Node.js `@reachai/node-sdk` 还对齐统一 `ReachAiClient`、`ReachGraph`、`ReachAgent`、`LocalGraphRunner`、`ReachEvalRunner` 与 `ReachTracer`，PHP 提供主动感知中间件。C# NuGet 制品（`ReachAI.AspNetCore.1.0.0.nupkg`）新增消费侧源码后须在安装 `.NET SDK 10.0.403` 的环境或 CI 执行 `node scripts/pack-dotnet-sdk-artifacts.mjs` 重编译封包；Go 与 PHP 新增消费侧测试已完成源码归档重打包，仍需在安装 `go` / `php` 运行时的环境或 CI 执行对应语言单测。其他非官方适配 Web 框架暂先通过 OpenAPI 导入接入；多进程/多副本部署需由宿主注入共享原子 Nonce 存储并保障登出撤销可靠重试，各语言真实生产业务系统与目标环境仍需端到端验收 |
| 业务方法与 HTTP API 资产治理 | 业务方法与 HTTP API 拥有独立 owner、来源接纳、统一双栏详情弹窗、Console 受控试运行与固定版本引用（验收须覆盖下表 U1–U4）。批量导入默认直接接纳只读 `GET` 并将 `POST` 按 `WRITE` 防护；显式分页契约缺省自动补第 1 页每页 10 条。真实生产环境的大批量导入与调用仍需端到端验收 |
| 接口鉴权与内网热白名单 | 支持「登录换令牌」（校验 HTTP 200 包裹业务错误，定时续期，仅只读/幂等请求遇 401 重登重试一次）。内网或本机接口调用与接口文档导入共用「接口鉴权 · 内网地址白名单」（支持限定端口与项目、5 秒热生效、固定 IP 连接池防 DNS Rebinding，云元数据与平台自身端口永不放行；Runtime 不可用时导入不额外放行），已有库需先执行 `upgrade-20261112-http-egress-host.sql` 与 `upgrade-20261206-audit-hardening.sql` |

## 2. Workflow、Agent 与运行时内核边界

| 范围 | 当前实现边界与待验条件 |
| --- | --- |
| [提示词引用](developer/prompts.md#在-agent-和-workflow-中引用同一段规则) | 已验证签名接口、项目隔离、发布校验与模拟模型接收的消息。实际项目的发布、生产标签切换与真实模型联调待验，需在一键体验环境重拍相关手册截图。 |
| [Agent 外部任务委派](agent.md#托管任务委派) | 已用模拟模型和执行服务验证策略、工具可见性和异步提交边界。真实模型的选择效果需在目标项目完成[影子评测](operations.md#执行器版本与托管任务)，再联调发布版本、嵌入助手和托管 Worker。 |
| 流式 LLM、多模态与沙箱节点 | Agent/Embed 与 Studio 工作副本均支持逐块 `message.delta` Token 流式输出、可选 `node.reasoning.delta` 推理流与 `node.progress` 自定义进度事件（其中经 `RuntimeModelStreamHttpClient` 透传的模型流支持硬中断取消；GraphSpec 节点边界及 OpenFeign 同步调用采用节点边界协作式取消，不强行中断进行中的同步 socket 且不回滚已发生的外部副作用）；`LLM` 支持嵌套 `outputSchema` 递归校验与 `schemaRepairRetries`（0–2 次）自动自愈重试、多轮记忆窗口、OpenAI 多模态图片（URL / Base64 / `reachai-file://`）及 1–6 轮有界只读 `agentTools` ReAct 流式工具循环；`CODE` 支持受限 GraalJS 与隔离 `python -I -S`（带并发信号量保护） / HTTP Sidecar 沙箱（支持 `__progress` 进度透传）；`DOCUMENT_EXTRACT` 支持纯内存文本/表格及经知识服务无持久化 Docling 解析 PDF/Office/图片；`MCP_CALL` 支持受控 Streamable HTTP 外部 MCP 调用；25 类 Studio 节点已收敛为 `STABLE`（`INTERACTION` 开放 `PRESENT_OUTPUT` / `COLLECT_INPUT` / `USER_CHOICE` / `CONFIRM_ACTION` / `REVIEW_EDIT` 五变体，仅 `CUSTOM` 保持关闭）；引擎支持 2–8 路无条件出边隐式 DAG 并发扇出自动汇合。真实外部 Docling 容器解析二进制文档、真实多模态/工具/向量/重排模型供应商联调与反向代理流式 flush 配置仍需在目标环境核验 |
| 持久对话变量、对外 API、步级检查点与提示词库 | GraphSpec 受控回边循环 / `stateSchema` 归约 / `DYNAMIC_MAP` 动态扇出 / `SUB_WORKFLOW(allowPause)`、`KNOWLEDGE_RETRIEVAL` 多查询改写 RRF 与相邻切片父上下文扩展、`conversation.*` 跨轮次变量（需 `upgrade-20261206-workflow-conversation.sql`）、步级检查点/断点/Time-Travel/崩溃续跑与执行反馈表（`runtime_workflow_checkpoint`、`runtime_execution_feedback`）、Control 独立版本化提示词库（`control_prompt_template`、`control_prompt_version`，需 `upgrade-20261212-p1-developer-platform.sql`）、项目隔离跨会话业务实体存储 `ReachStore`（`control_project_entity_store`，需 `upgrade-20261212-p2-developer-platform.sql`）、模型实例 `fallbackInstanceIds` 与请求级 `fallbackAliases` 容灾降级、Agent `middleware` 钩子管线与同项目 `handoffAgents` 移交、项目签名 Workflow API（需 `upgrade-20261206-project-workflow-executions.sql`）、单工作流对外开关与命名多 API Key 限流（需 `upgrade-20261206-workflow-external-api.sql` 与 `upgrade-20261206-workflow-api-keys.sql`）、员工个人页工作流应用、自动化入站 Webhook 触发（需 `upgrade-20261206-automation-webhook-trigger.sql`）及项目资源动态授权表（需 `upgrade-20261205-project-resource-grants.sql`）均已通过模块单测与架构契约检查；目标生产库建表、真实多模型故障切换、高并发检查点压力与真实多服务端到端业务会话联调仍待验收 |
| 人工确认超时、IM 卡片与移动端免登 | `HUMAN_APPROVAL` 支持超时自动走 `route:timeout` 分支、安全 Markdown 渲染及飞书 / 钉钉 / 企业微信交互卡片推送（配置公开地址后附带直达 `/me/ai-approvals?tab=workflows&interactionId=...` 深链）与签名回调（`POST /api/v1/webhooks/approvals/{interactionId}`）；企微/飞书网页静默免登、未绑定回退账密首次自动绑定及手机端轻量导航壳（仅面向业务用户与管理者，开发者路由拦截提示电脑端操作，需 `upgrade-20261208-im-mobile-sso.sql`）已通过单测与前端构建校验。真实企业飞书/钉钉/企微租户的公网 HTTPS 回调、卡片跳转免登与真机 WebView 联调仍待实网验收，相关手册截图待在一键体验环境重拍 |
| Agent 全能力模式、重复只读与风险下限 | 开启「按需查找项目业务能力」后仅对业务页面已验证员工生效（控制台调试不提供，每轮有查找与调用上限），需 Control 与 Runtime 同时升级并在真实业务系统端到端验收读写与审批。混合检索需用真实项目模型验证召回质量、大目录预热和延迟，页面需实测 SDK 跳转、撤销、确认和结果回传。结构化计划仅允许重复调用经核验的只读 Workflow，写操作及副作用不明节点不可重复。新发布 Workflow 与新 MCP 修订均冻结业务方法风险下限；缺少风险下限的旧版本在绑定 Agent 或发布 MCP 前须先重新发布，含原始 HTTP、外部 MCP 或页面动作的自由 Workflow 暂不发布到 MCP |
| 直达流程、记忆路由与流程进化 | 独立「流程进化」模块（`/evolution`）基于真实运行轨迹聚类单步/多步（1–4 步）高频推理、已固化直达流与报错热区：只读链开启「直达回答」可一键或按项目每小时自动固化以跳过规划与改写模型，含写操作链路永不静默启用，仅生成带 `HUMAN_APPROVAL` 门禁的 Studio 草稿；无持久记忆同会话完全相同且仅含 `question` 入参的问题可通过 Runtime 单实例内存路由直接命中（重启清空、多实例各自积累）。真实生产流量下的耗时与 Token 降幅及新版「流程进化」手册截图仍待在目标环境统计验收 |
| Workflow 知识写入 | Runtime 使用可信项目身份与节点位置执行，结果未知时停止传播并提示核对；Knowledge 侧按 `fileId` 分段锁与内容哈希（`source_sha256`）执行同文幂等快返，内容变更时先在事务外写入新批次向量，再在单发布事务内校验记录代次并原子切换新旧文件/切片记录与旧向量异步回收，中途嵌入或向量库失败保持原线上文档不变；跨实例并发写同一 `fileId` 触发代次冲突时拒绝覆盖并回收暂存向量 |

## 3. 身份、页面嵌入与记忆安全边界

| 范围 | 当前实现边界与待验条件 |
| --- | --- |
| 「只有登录接口」认证源与员工本人令牌 | 零代码调用业务系统登录接口核验员工身份，限流基于容器 `remoteAddr` 且状态保存在单 Control 实例内存中，反向代理可信转发头配置与多实例限流表现需在目标环境核验。「优先/只用员工本人」令牌加密落表 `control_employee_business_token`（需 `upgrade-20261206-audit-hardening.sql`），仅对与认证源登录/用户信息接口同站点且采用 Bearer / 请求头 API Key 的调用生效，401 立即吊销且写操作绝不降级共用凭据；需 Control 与全部 Runtime 同时升级并在真实员工会话下验收 |
| 嵌入会话归属、登出撤销与页面动作身份 | 会话续用、跨页重绑定及员工个人页换票均严格校验租户、应用、项目、Agent、用户、业务登录会话与 `Origin`（需应用业务会话绑定相关 upgrade SQL，旧未绑定会话不自动接管）；芋道示例的断网撤销通知队列默认关闭，跨实例退出/续签竞态与跨租户路径仍需在真实环境验收。Runtime 到内部页面桥接强制请求签名与目录摘要锁定，SDK 重报不得降低确认级别，需新旧服务与前端 SDK 协调升级后完成真实页面验收 |
| 个人 AI 工作台（`/me`） | 业务连接仅保存在当前浏览器标签页的会话存储中并按平台登录会话隔离，跨标签页/跨设备连接同步与刷新页面后的对话历史恢复暂不提供，页面表单动作仍在原业务系统页面内执行；现网真实业务身份带入与流式审批仍需端到端验收 |
| 个人记忆身份域与合规擦除 | 新版记忆按业务系统身份域隔离（旧数据留在 `LEGACY` 域，旧未升级环境仍须防范裸编号串用），支持双方会话确认或管理员登记核验依据的跨系统个人层记忆共享（员工个人页票据与会话已按 SHA-256 摘要落表 `control_employee_portal_session` 支持多 Control 实例共享，需 `upgrade-20261208-control-ha-state.sql`，未建表时自动单次告警降级单节点内存；第二个真实业务系统联调、跨实例并发确认与存量 `LEGACY` 记录归属迁移仍待完成）。跨域擦除遇到同编号多域冲突时拒绝裸编号擦除并停止自动重试，需人工核实后重试 |
| 知识库范围隔离与无证据问答 | 知识库统一按库级可见范围（`PROJECT` / `WORKSPACE` / `SHARED`）隔离管理与检索，已有数据库升级须执行 `upgrade-20261211-knowledge-cleanup.sql` 并同步升级 Control、Runtime 与 Knowledge（启用统一 `/api/knowledge/**` 路由与 `/internal/knowledge/**` 全链路服务签名）。单步只读知识问答无命中直接交付无证据回答，已发布旧 Workflow 需重新发布才会应用最新无证据措辞；多工具混合汇总场景下的无依据收敛仍需在真实业务会话中持续验证 |

## 4. 评测、运营看板与主动感知边界

| 范围 | 当前实现边界与待验条件 |
| --- | --- |
| EvalOps v2 与走查评测 | EvalOps v2 支持 Agent 与 Workflow 独立评测目标、`LLM_JUDGE` 裁判套件以及从运行反馈与初始检查点参数一键回流生成不可变评测集版本（`POST /api/runtime/evals/v2/datasets/{datasetId}/versions/from-feedback`，真实裁判模型供应商联调与新版评测截图待完成）。`scripts/assistant-eval.mjs` 浏览器走查（芋道 12/12 通过）基于关键词判定，不直接核对数据库数值 |
| 主动感知与 Skill 经验沉淀 | 主动感知（Java Starter 与 PHP SDK 上报，需 `upgrade-20261109-activity-perception.sql` 与 `upgrade-20261206-audit-hardening.sql`）已完成模拟业务系统与单测验证，真实生产流量下的路径匹配精度与大数据量统计性能仍待验收。Skill 运行捕获与版本展示名称随发布/回退切换需先升级对应 schema 与 Control（历史旧版本的名称快照无法回溯还原），完整脱敏、审核与员工下载需走端到端验收。 |
| 沙箱消费侧 | 本地采用测试身份和受控包夹具，通过真实 Worker 验证 Workflow 固定脚本模式、CSV 输入、报表内容和任务释放。真实登录下的配置保存和发布、AI 模式模型选脚本、Linux 独立代码隔离、体验站手册截图仍待验收。 |
| 沙箱与托管执行器 | [沙箱管理](admin/operations.md#在管理台管理沙箱)已用本地开发管理员和实际 OpenSandbox 服务联调，全量镜像（`sandbox-full`）多架构容器构建与运行校验、自定义镜像部署及体验环境管理页截图待验收。Skill 脚本默认关闭；`sidecar` 默认指向预装 20 项内置组件的全量镜像并已验证本地 HTTP 调用与缓存。[办公文件](agent.md#办公文件)已验证单实例签名文件接口、脚本工作区和表格、报告、演示文稿回读。独立 Office 镜像已在只读、断网、限额临时容器中跑通中文汇总和续改。本地开发环境已验证已发布助手调用真实模型生成三种文件、续改 Word 和脚本追踪落库。商城前端临时副本通过真实文件接口验证了两名合成员工间的分享和接收，商城登录与业务数据使用夹具。员工报表、文本归档及跨实例并发已有自动化测试。实际定时调度、知识库落库、目标 S3 条件写入与过期策略、真实员工登录及体验站手册截图仍待验收。`opensandbox` 已按官方 `sandbox-lifecycle.yml` 与 `execd-api.yaml` 完成生命周期（`POST /v1/sandboxes`、状态轮询、`GET /endpoints/44772`、`DELETE`）、`multipart/form-data` 文件与 `stdin`/工作区上传、SSE 事件流解析及多镜像模板/前缀白名单治理并由契约单测覆盖，真实单机环境已验证镜像上传、镜像切换与组件检测。执行器管理页已通过两个 Codex Linux 版本的离线导入、禁网检测、切换和回滚。本机 Antigravity CLI 已用独立测试工作区运行任务，未接入共享调度。托管 Worker 的 Docker、Kubernetes 和 OpenSandbox 后端仍需分别验收创建、认领、模型代理、审批、取消与回收。OpenCode 与 DeepSeek Harness 尚未完成真实 CLI 联调。AI Coding 托管入口仍只支持 Codex。 |
| 运营看板与模型错误诊断 | 运营看板当前采用采样统计与账号隔离的浏览器本地布局，跨设备服务端布局同步与独立大屏路由未纳入交付范围。模型服务上游报错已统一改为安全状态分类提示，升级前历史旧日志若含请求或供应商响应须按敏感数据管理 |

## 5. 平台 AI 连接与 AI Coding 边界

- **覆盖率与边界收口**：平台 AI 连接（`/mcp/platform`）已关联 **353 / 463** 项管理端请求链路（`unresolvedSites = 0`、`not-yet = 0`，已完整覆盖提示词库只读与需本人批准的版本/标签变更、按 `executionId` 查询工作流步级检查点/链路/反馈、执行反馈一键回流评测集版本、`ReachStore` 项目实体命名空间与检索只读诊断、外部知识库供应商目录、Skill 绑定查询及需本人批准的元数据修改/在线编写/版本编辑、模型价格修改/连接复用测试与创建/模板一步创建、页面副驾驶 Agent 批准开通、主动感知重新归纳批准触发、业务用户资料批准修改、代码定义 Workflow 参数热调批准更新、Workflow 对外 API Key 批准吊销、直达流程草稿生成、流程进化热力总览与 EvalOps v2 裁判套件创建），控制台 **42** 处浏览器本地存储已全部由 `scripts/report-platform-ai-coverage.mjs` 归类校验（无须与 AI 共享的隐藏业务状态）；剩余未开放的 **110** 项管理端请求点均为明确记录的安全红线边界（一次性密钥展示 `secret-shown-once`、人类审批与合规签署 `human-decision`、高敏或交互式人工专属操作 `human-only`、人类会话登录 `session`、其他工具等价覆盖 `covered-elsewhere` 及 A2A 写冻结 `a2a-frozen`）。
- **部署与协同要求**：启用平台 AI 写入审核须为所有 Control 实例注入相同的 `REACHAI_PLATFORM_AI_APPROVAL_KEY_ID` 与 `REACHAI_PLATFORM_AI_APPROVAL_KEY_BASE64`；`/mcp/platform/uploads` 临时上传已通过 `control_mcp_platform_upload` 支持多 Control 实例共享与原子单次消费（需 `upgrade-20261208-control-ha-state.sql` 且 MySQL `max_allowed_packet` 与入口 Nginx 请求体上限须 ≥25 MB，未建表时自动单次告警降级单机临时目录）；Control、Runtime 与 Knowledge 须协同升级以启用签名目录与修订校验接口。
- **AI Coding 任务与客户端验收**：旧版 PowerShell 交接包已彻底下线（旧入口固定返回 `410`），改由平台 MCP 与一次性领取码绑定连接；Java SDK 跨平台安装器在 macOS 目标环境、Claude Code / Codex 真实多服务部署环境下的完整领取、续接与发布验收，以及新版员工个人页与交接弹窗的手册截图刷新仍待完成。

## 业务能力验收

| 用户任务 | 成功条件 |
| --- | --- |
| U1 开发者接入与维护 | 声明只读/写方法、可信同步、正确契约与状态、真实试调用、变化影响可查；不人工复制通用 Tool |
| U2 实施人员使用方法 | 能找到并理解方法、确认操作影响、处理失败、在 Studio 映射输入输出、发布运行，并回查同一 owner 的 Trace 与使用位置 |
| U3 接入与使用 API | Starter MVC / OpenAPI 等文档来源、同源去重与冲突、跨项目隔离、必要连接、GET / POST 等方法、UNKNOWN 查询及 Workflow 执行一致；市场收录不代替验证 |
| U4 处理变化 | 展示变化与执行变化分开；草稿、发布和开放引用可定位；旧 pin 不静默迁移，接纳后显式重发布 |

整体验收还需验证旧重复维护入口不再产生资产、受影响消费者正常、真实角色可完成任务、窄屏/键盘/原生缩放可操作，并核对 SQL、表归属、服务签名、源代码与真实环境一致。引用或验证未知时明确说明，不能显示为零或已通过。

## 产品范围

当前主线聚焦**存量业务系统智能化改造（双轨接入）、员工 AI 工具与页面助手、写操作审批、运行经验自进化复用与生产治理**。外部 MCP 目录全自动入向同步消费、A2A 新增异步扩展（subscribe/push、异步授权恢复与 TCK）、业务索引的 Agent 免流程全自动检索、Managed Executor 新扩张方向及无具体用户任务的全站 UI 改造不自动启动，亦不因存在局部类型、界面或测试夹具而视为已生产开放。

后续工作从具体用户任务进入，按 [运维验收](operations.md) 验证；新增产品边界先明确用户价值与影响，不通过删改文档将待验条件或安全限制写成已完成。
