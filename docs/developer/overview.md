# 开发者从这里开始

先选一件员工确实要办的事，把它走通。以“分析销售额”为例，先确定销售额是否扣除退款、员工能看哪些门店、结果是给本人看还是每天发给团队。这些决定会影响要开放的接口、执行身份、流程和交付方式。

## 从业务目标选路径

| 我想做什么 | 先做的决定 | 接着看 |
| --- | --- | --- |
| 让 ERP 支持 AI 对话和操作 | 查业务数据、填写页面草稿、正式提交分别由谁执行 | [身份桥](business-identity.md) → [嵌入助手](embed-chat.md) → [芋道实战](yudao-example.md) |
| 让员工用自己的 Codex 办业务 | 哪些能力对哪些员工可见，写操作是否需要审批 | [发布 MCP](publish-mcp.md) → [开通员工使用](../manager/open-to-employees.md) → [连接个人工具](../business/own-ai-tool.md) |
| 用自然语言找订单或设备 | 选择可检索字段、实时回源的权限和更新方式 | [业务数据索引](business-data-index.md) → [身份桥](business-identity.md) |
| 创建分析销售数据的智能体 | 固定指标口径，决定哪些查询步骤允许模型选择 | [核对业务能力](capabilities.md) → [配置 Agent](agent.md) → [运行记录](../manager/run-center.md) |
| 让 AI 阅读合同并填写业务表单 | 确定可读的文件、可填的字段以及谁确认提交 | [文档工作台](embed-documents.md) → [页面桥与回执](../integration.md#嵌入业务页面) |
| 每天自动生成经营分析报告 | 选定执行身份、触发时间和报表接收者，处理重复交付 | [编排流程](first-workflow.md) → [报表交付](../workflow.md#文件输入与报表交付) → [自动化](../manager/automations.md) |
| 给无法改源码的老系统接入 AI | 核对已有 HTTP 接口和员工身份能否用于调用 | [导入接口](openapi-import.md) → [连接与试调用](../workflow.md#试调用与连接) |
| 把企业已有知识交给 AI 使用 | 划定可见范围和引用要求，约定查不到依据时怎么回答 | [创建知识库](knowledge-base.md) → [检索与证据](../data.md#知识库) |
| 把员工反复执行的操作固化成流程 | 从运行记录区分固定步骤、例外和人工决定 | [流程改进](../manager/evolution.md) → [编排与发布](../workflow.md#graphspec-与发布) |
| 把多种扩展一起交给其他团队 | 选择可共享的模板和接口定义，移除本地绑定，核对版本 | [开发与使用插件](plugins.md) |

## 系统怎么运作

1. **接入与授权**。业务系统声明可供调用的方法或提供 HTTP API。平台接纳契约，验证调用者和目标，原系统保留数据权限和事务。见[一次 ERP 操作](../start/how-it-works.md)和[身份传递](../principles/identity.md)。
2. **决策与执行**。步骤固定时可以直接用 Workflow。需要理解意图、追问或选择路径时用 Agent。员工个人工具也可以通过 MCP 调用已发布能力。三者按任务组合。
3. **交付与核对**。读一次运行记录，确认谁调用了哪个版本、从哪里取数、结果去了哪里。至少用一个有权限和一个无权限的账号验证。发生写入时回到原系统核对结果。

服务如何分工见[架构与调用链](../principles/architecture.md)。需要确认配置、签名、重试与版本冲突时，查[系统接入](../integration.md)、[Workflow](../workflow.md)和 [Agent](../agent.md)。

## 让你的 AI 帮你接

用[平台 AI 连接](ai-tool-handoff.md)让自己的 AI 读取目标项目、可用工具和参数契约。交代业务目标、允许改动的范围、必须保留的权限和验收样例。让 AI 先说明要调用哪个系统、哪些步骤会产生写入，再核对实际差异与运行记录。

第一次接入可跟随[项目接入工作台](connect-project.md)。在[业务资源管理](capabilities.md#接入业务资源)按模块接入页面、能力和语义，在 [AI 改造记录](retrofit.md)回查历史方案。

## 自己编写代码或配置

- 接入业务后端可选 [Java / Spring Boot](java-starter.md)、[其他语言 SDK](other-sdks.md) 或 [OpenAPI](openapi-import.md)。SDK 回调需要平台能访问业务后端。
- 需要从应用代码定义和调用流程时，参考 [Java 定义](java-definitions.md)和[模型与知识资源](java-resources.md)。精确的注册、签名和身份约定见 [SDK 协议](../contracts/sdk-protocol.md)。
- 需要模型时，先核对项目授权和[模型配置](model-setup.md)。可复用的消息与变量放在[提示词库](prompts.md)。

想先看一个接好的系统，可从[一键体验](../start/try-in-10-minutes.md)进入芋道 ERP。
