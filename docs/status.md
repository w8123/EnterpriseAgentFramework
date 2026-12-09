# 当前边界

本页集中说明各模块当前的实现边界、升级依赖与仍需在目标部署环境继续验证的条件。产品概念与正式规则见各主题参考文档；本页不保存历史批次、提交记录或执行授权。

## 全局升级前提

模型服务内部签名鉴权在已有环境上线前，须先按 [数据库升级清单](../sql/README.md) 补齐防重放表 `model_internal_auth_nonce`，配套同时升级三个下游调用服务，并在真实环境中验收模型管理、流式对话与知识向量化；本地单元测试与隔离夹具不代表目标现网环境已完成升级。

## 1. 接入、SDK 与 HTTP API 边界

| 范围 | 当前实现边界与待验条件 |
| --- | --- |
| Java 代码定义与本地运行 | Java 8 应用主推混合模式（`@ReachCapability` 业务方法 + Starter 自动装配的统一 `ReachAiClient` 调用平台模型/知识库/工作流），同时可选通过代码登记 Agent 与 Workflow 草稿（`ReachWorkflow.define(...)` 与全节点 `ReachGraph.workflow(...)`）；管理端已打通「项目详情 → 项目资源授权」动态别名配置抽屉与 Workflow Studio「参数热调」白名单热调抽屉；Studio 源码抽屉支持实时导出 Java / Python / Node.js 代码；Agent 可绑定获准项目的 Codex 只读分析执行器。JDK 17 `reachai-workflow-jvm` 进程内运行仅限只读方法链/只读图，含写操作、人工审批或未桥接平台节点的流程须走平台编排；新版 Studio / 项目资源授权 / Agent 概览手册截图待在一键体验环境重拍 |
| 多语言 SDK（C# / Python / Node.js / PHP / Go） | 五种语言 SDK（ASP.NET Core 10、FastAPI、Express、原生 PHP/Laravel 8+/ThinkPHP 6–8、Go `net/http`）均已完成共享签名协议向量、参数契约、身份桥、Embed 换票、会话撤销与业务索引的单元/模拟联调（其中 Python / Node.js 亦提供 `ReachWorkflowClient` 与 `ReachGraph`，PHP 提供主动感知中间件）。其他非官方适配 Web 框架暂先通过 OpenAPI 导入接入；多进程/多副本部署需由宿主注入共享原子 Nonce 存储并保障登出撤销可靠重试，各语言真实生产业务系统与目标环境仍需端到端验收 |
| 业务方法、HTTP API 与「接入即可用」 | 业务方法与 HTTP API 拥有独立 owner、来源接纳、Console 受控试运行、「接入进度」向导与固定版本引用（验收须覆盖下表 U1–U4）。「发布给员工和助手」支持将已接纳的 `GET`/`POST`/`PUT`/`PATCH`/`DELETE` 接口包装为单步流程并由本项目模型建议中文名（加入后需重新发布 MCP 服务生效）；批量导入默认直接接纳只读 `GET` 并将 `POST` 按 `WRITE` 防护；显式分页契约缺省自动补第 1 页每页 10 条。真实生产环境的大批量生成与调用仍需端到端验收 |
| 接口鉴权与内网热白名单 | 支持「登录换令牌」（校验 HTTP 200 包裹业务错误，定时续期，仅只读/幂等请求遇 401 重登重试一次；更新凭据后本项目 `ACTIVE` 只读查询流程自动用新凭据）。内网或本机接口调用与接口文档导入共用「接口鉴权 · 内网地址白名单」（支持限定端口与项目、5 秒热生效、固定 IP 连接池防 DNS Rebinding，云元数据与平台自身端口永不放行；Runtime 不可用时导入不额外放行），已有库需先执行 `upgrade-20261112-http-egress-host.sql` 与 `upgrade-20261206-audit-hardening.sql` |

## 2. Workflow、Agent 与运行时内核边界

| 范围 | 当前实现边界与待验条件 |
| --- | --- |
| 流式 LLM、多模态与沙箱节点 | Agent/Embed 与 Studio 工作副本均支持逐块 `message.delta` Token 流式输出（其中经 `RuntimeModelStreamHttpClient` 透传的模型流支持硬中断取消；GraphSpec 节点边界及 OpenFeign 同步调用采用节点边界协作式取消，不强行中断进行中的同步 socket 且不回滚已发生的外部副作用）；`LLM` 支持嵌套 `outputSchema` 递归校验、多轮记忆窗口、OpenAI 多模态图片（URL / Base64 / `reachai-file://`）及 1–6 轮有界只读 `agentTools` ReAct 循环；`CODE` 支持受限 GraalJS 与隔离 `python -I -S`（带并发信号量保护） / HTTP Sidecar 沙箱；`DOCUMENT_EXTRACT` 支持纯内存文本/表格及经知识服务无持久化 Docling 解析 PDF/Office/图片；`MCP_CALL` 支持受控 Streamable HTTP 外部 MCP 调用；23 类 Studio 节点已收敛为 `STABLE`（`INTERACTION` 开放 `PRESENT_OUTPUT` / `COLLECT_INPUT` / `USER_CHOICE` / `CONFIRM_ACTION` 四变体，`REVIEW_EDIT` 与 `CUSTOM` 保持关闭）；引擎支持 2–8 路无条件出边隐式 DAG 并发扇出自动汇合。真实外部 Docling 容器解析二进制文档、真实多模态/工具模型供应商联调与反向代理流式 flush 配置仍需在目标环境核验 |
| 持久对话变量、对外 API 与项目驱动执行 | GraphSpec `conversation.*` 跨轮次变量（需 `upgrade-20261206-workflow-conversation.sql`）、项目签名 Workflow API（跨实例幂等、单号反查、OTLP Trace，需 `upgrade-20261206-project-workflow-executions.sql`）、单工作流对外开关与命名多 API Key 限流（需 `upgrade-20261206-workflow-external-api.sql` 与 `upgrade-20261206-workflow-api-keys.sql`）、员工个人页工作流应用、自动化入站 Webhook 触发（需 `upgrade-20261206-automation-webhook-trigger.sql`）及项目资源动态授权表（需 `upgrade-20261205-project-resource-grants.sql`）已通过测试与本地五服务联调；目标生产库建表、OTLP Collector 实网推送与员工个人页真实业务会话联调仍待验收 |
| 人工确认超时、IM 卡片与移动端免登 | `HUMAN_APPROVAL` 支持超时自动走 `route:timeout` 分支、安全 Markdown 渲染及飞书 / 钉钉 / 企业微信交互卡片推送（配置公开地址后附带直达 `/me/ai-approvals?tab=workflows&interactionId=...` 深链）与签名回调（`POST /api/v1/webhooks/approvals/{interactionId}`）；企微/飞书网页静默免登、未绑定回退账密首次自动绑定及手机端轻量导航壳（仅面向业务用户与管理者，开发者路由拦截提示电脑端操作，需 `upgrade-20261208-im-mobile-sso.sql`）已通过单测与前端构建校验。真实企业飞书/钉钉/企微租户的公网 HTTPS 回调、卡片跳转免登与真机 WebView 联调仍待实网验收，相关手册截图待在一键体验环境重拍 |
| Agent 全能力模式、重复只读与风险下限 | 开启「可使用本项目全部已接入能力」后仅对业务页面已验证员工生效（控制台调试不提供，每轮有查找与调用上限），需 Control 与 Runtime 同时升级并在真实业务系统端到端验收读写与审批。结构化计划仅允许重复调用经核验的只读 Workflow，写操作及副作用不明节点不可重复。新发布 Workflow 与新 MCP 修订均冻结业务方法风险下限；缺少风险下限的旧版本在绑定 Agent 或发布 MCP 前须先重新发布，含原始 HTTP、外部 MCP 或页面动作的自由 Workflow 暂不发布到 MCP |
| 直达流程、记忆路由与流程进化 | 独立「流程进化」模块（`/evolution`）基于真实运行轨迹聚类单步/多步（1–4 步）高频推理、已固化直达流与报错热区：只读链开启「直达回答」可一键或按项目每小时自动固化以跳过规划与改写模型，含写操作链路永不静默启用，仅生成带 `HUMAN_APPROVAL` 门禁的 Studio 草稿（原 `/usage`「自动优化」内嵌列表保留兼容并逐步废弃）；无持久记忆同会话完全相同且仅含 `question` 入参的问题可通过 Runtime 单实例内存路由直接命中（重启清空、多实例各自积累）。真实生产流量下的耗时与 Token 降幅及新版「流程进化」手册截图仍待在目标环境统计验收 |
| Workflow 知识写入 | Runtime 使用可信项目身份与节点位置执行，结果未知时停止传播并提示核对；Knowledge 侧按 `fileId` 分段锁与内容哈希（`source_sha256`）执行同文幂等快返，内容变更时先在事务外写入新批次向量，再在单发布事务内校验记录代次并原子切换新旧文件/切片记录与旧向量异步回收，中途嵌入或向量库失败保持原线上文档不变；跨实例并发写同一 `fileId` 触发代次冲突时拒绝覆盖并回收暂存向量 |

## 3. 身份、页面嵌入与记忆安全边界

| 范围 | 当前实现边界与待验条件 |
| --- | --- |
| 「只有登录接口」认证源与员工本人令牌 | 零代码调用业务系统登录接口核验员工身份，限流基于容器 `remoteAddr` 且状态保存在单 Control 实例内存中，反向代理可信转发头配置与多实例限流表现需在目标环境核验。「优先/只用员工本人」令牌加密落表 `control_employee_business_token`（需 `upgrade-20261206-audit-hardening.sql`），仅对与认证源登录/用户信息接口同站点且采用 Bearer / 请求头 API Key 的调用生效，401 立即吊销且写操作绝不降级共用凭据；需 Control 与全部 Runtime 同时升级并在真实员工会话下验收 |
| 嵌入会话归属、登出撤销与页面动作身份 | 会话续用、跨页重绑定及员工个人页换票均严格校验租户、应用、项目、Agent、用户、业务登录会话与 `Origin`（需应用业务会话绑定相关 upgrade SQL，旧未绑定会话不自动接管）；芋道示例的断网撤销通知队列默认关闭，跨实例退出/续签竞态与跨租户路径仍需在真实环境验收。Runtime 到内部页面桥接强制请求签名与目录摘要锁定，SDK 重报不得降低确认级别，需新旧服务与前端 SDK 协调升级后完成真实页面验收 |
| 个人 AI 工作台（`/me`） | 业务连接仅保存在当前浏览器标签页的会话存储中并按平台登录会话隔离，跨标签页/跨设备连接同步与刷新页面后的对话历史恢复暂不提供，页面表单动作仍在原业务系统页面内执行；现网真实业务身份带入与流式审批仍需端到端验收 |
| 个人记忆身份域与合规擦除 | 新版记忆按业务系统身份域隔离（旧数据留在 `LEGACY` 域，旧未升级环境仍须防范裸编号串用），支持双方会话确认或管理员登记核验依据的跨系统个人层记忆共享（员工个人页票据与会话已按 SHA-256 摘要落表 `control_employee_portal_session` 支持多 Control 实例共享，需 `upgrade-20261208-control-ha-state.sql`，未建表时自动单次告警降级单节点内存；第二个真实业务系统联调、跨实例并发确认与存量 `LEGACY` 记录归属迁移仍待完成）。跨域擦除遇到同编号多域冲突时拒绝裸编号擦除并停止自动重试，需人工核实后重试 |
| 知识库逐文件授权与无证据问答 | 因平台账号与业务用户裸编号可能重合，运行时、RAG 与语义查重暂只检索 `ALL_CALLERS` 知识库（仅 `PLATFORM` 身份域受控支持文件级 ACL，`FILE_GRANTS` 的业务身份域迁移仍待完成）。单步只读知识问答无命中直接交付无证据回答，已发布旧 Workflow 需重新发布才会应用最新无证据措辞；多工具混合汇总场景下的无依据收敛仍需在真实业务会话中持续验证 |

## 4. 评测、运营看板与主动感知边界

| 范围 | 当前实现边界与待验条件 |
| --- | --- |
| 业务系统自动评测与 EvalOps v2 | 按系统自动出题评测需建表 `upgrade-20261112-project-eval.sql` 并开启 `reachai.runtime.eval.worker-enabled=true`；EvalOps v2 支持 Workflow 独立评测目标与 `LLM_JUDGE` 裁判套件（真实裁判模型供应商联调与新版评测截图待完成）。`scripts/assistant-eval.mjs` 浏览器走查（芋道 12/12 通过）基于关键词判定，不直接核对数据库数值 |
| 主动感知与 Skill 经验沉淀 | 主动感知（Java Starter 与 PHP SDK 上报，需 `upgrade-20261109-activity-perception.sql` 与 `upgrade-20261206-audit-hardening.sql`）已完成模拟业务系统与单测验证，真实生产流量下的路径匹配精度与大数据量统计性能仍待验收。Skill 运行捕获与版本展示名称随发布/回退切换需先升级对应 schema 与 Control（历史旧版本的名称快照无法回溯还原），完整脱敏、审核与员工下载需走端到端验收 |
| 运营看板与模型错误诊断 | 运营看板当前采用采样统计与账号隔离的浏览器本地布局，跨设备服务端布局同步与独立大屏路由未纳入交付范围。模型服务上游报错已统一改为安全状态分类提示，升级前历史旧日志若含请求或供应商响应须按敏感数据管理 |

## 5. 平台 AI 连接与 AI Coding 边界

- **覆盖率与待开放项**：平台 AI 连接（`/mcp/platform`）已关联 **346 / 461** 项管理端请求链路（`unresolvedSites = 0`，业务只读诊断类 `GET` 已全部开放），控制台 **44** 处浏览器本地存储已全部由 `scripts/report-platform-ai-coverage.mjs` 归类校验（无须与 AI 共享的隐藏业务状态）。除明确属于人类秘密生成、人工批准签署、不受限交互调试、独立员工门户会话与 A2A 冻结的红线入口外，当前 `not-yet` 仍待迁移开放的 **18** 个接口全部收敛为写操作或触发类接口（除仅服务于前端新建下拉的 `GET /ai/knowledge/external/providers` 外）：**页面副驾驶 Agent 一键创建发布、模型价格修改/连接复用测试与模板一步创建、业务用户资料修改、主动感知重新归纳、代码定义 Workflow 参数热调、生成直达流程草稿、业务系统自动评测配置与出题/运行及 EvalOps v2 裁判套件创建、HTTP API 流程批量生成/凭据刷新/命名建议、Workflow 对外 API Key 吊销**。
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
