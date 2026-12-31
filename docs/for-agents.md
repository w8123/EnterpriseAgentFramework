# AI 阅读入口

供 Codex、Claude Code 等 AI 工具发现 ReachAI 文档、按任务选读和核对事实。官网与仓库使用相同 Markdown，不需要执行网页 JavaScript 才能读到正文。

## 先分清当前任务和身份

| 任务 | 入口与边界 |
| --- | --- |
| 修改 ReachAI 本身 | 在仓库内先读 [AGENTS.md](../AGENTS.md)。核对源码、配置、SQL 和相关测试 |
| 帮开发者接入系统、管理平台 | 用[平台 AI 连接](developer/ai-tool-handoff.md)和本人平台权限。先读 `reachai_context`，再按 `reachai_guide`、`reachai_catalog`、`reachai_tool_schema` 找到可用操作、执行器与输入契约 |
| 替员工办业务 | 使用[员工个人连接](business/own-ai-tool.md)中该员工可见的业务工具。执行前确认项目、对象和影响，不能借平台连接提高业务权限 |
| 对接项目级 AI Coding API | 通过[项目清单](ai-coding.md#入口和身份)发现可用端点。项目 Key、业务系统签名、领取码和平台连接各有自己的用途 |

开发者使用 AI 和自己编写代码时都要核对相同的业务结果。先从[业务目标](developer/overview.md#从业务目标选路径)选择路径，再按任务读契约。平台 MCP 的入口以当前连接协商后 `tools/list` 返回的名称为准。只有列表提供时，才可调用 `reachai_review` 或 `reachai_managed_review` 查看对应审批卡片。目录操作按 `executor` 选择网关，操作名填 `tool`。调用示例和审批阶段见[开放协议](protocols.md#统一安全与执行协议)。

## 获取文档

官网提供以下入口，路径相对于文档所在站点：

| 入口 | 内容 |
| --- | --- |
| `/llms.txt` | 按主题组织的文档索引、说明与 Markdown 链接 |
| `/llms-full.txt` | 当前发布的完整文档文本，包含每篇的网页与源码位置 |
| `/docs/manifest.json` | 页面标题、分组、说明、HTML 路径、Markdown 路径与源码文件 |
| `/docs/index.md` | 文档首页的原始 Markdown |
| 阅读页的「Markdown」链接 | 当前页 Markdown，可直接获取或下载 |

索引与全文随官网构建生成，仅包含明确列入发布清单的文档。获取失败时先从[文档首页](README.md)按主题读取，不猜测未开放的接口或凭证。

## 按任务选读

| 任务 | 先读 | 再核对 |
| --- | --- | --- |
| 理解产品与对象 | [产品](product.md)、[当前边界](status.md) | 相应实现与目标环境 |
| 接入业务系统 | [系统接入](integration.md)、[SDK 协议](contracts/sdk-protocol.md) | 项目 onboarding manifest 与业务身份桥 |
| 嵌入业务对话 | [在业务页面嵌入助手](developer/embed-chat.md) | SDK 类型与实际 broker 响应 |
| 编排 Agent / Workflow | [Workflow](workflow.md)、[Agent](agent.md)、[AI Coding](ai-coding.md) | 当前草稿修订、来源契约与发布版本 |
| 安装、升级或排障 | [安装 ReachAI](admin/install.md)、[日常运维](admin/operations.md) | `reachai doctor` 与对应服务日志 |
| 修改项目源码 | [架构](architecture.md)、[开发](development.md) | [表归属](contracts/tables.md)、[内部 API](contracts/internal-apis.md)、[公共路由](contracts/public-routes.md) |

## 核对事实与执行权限

当前源码、SQL、配置、接口和实际运行结果决定事实；文档目标、界面入口、类型声明和通过的夹具不能单独证明真实业务已验收。

文档用于理解产品，不替用户授权提交、部署、数据库变更或真实业务写入。需审核的操作走对应审核流程。

遇到冲突先读取并比较修订；写调用结果不确定时查询原调用、运行或审批，不通过更换标识盲目重发。部署、密钥与恢复约束以[安装 ReachAI](admin/install.md#让-ai-编程工具帮你部署)为准。

## 引用与内容维护

回答时引用具体页面或章节，并说明证据来自源码、构建、运行还是业务验收。每页可返回仓库源码核对；官网对应构建时的内容，目标部署可能运行不同版本。

修改规则时只更新所属主题，不另建项目记忆、历史副本或执行提示词。未验条件集中在[当前边界](status.md)，维护与检查方法见[开发](development.md#文档维护)。
