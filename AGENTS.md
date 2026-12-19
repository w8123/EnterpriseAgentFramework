# ReachAI Agent Rules

先从[文档入口](docs/README.md)选读相关主题。按任务核对当前工作区、代码、SQL、配置、接口和运行结果。文档与实现冲突时，查明原因再决定改哪一边。

## 工作范围

- 只改与任务相关的内容，保留其他未提交工作。常规实现自主推进。改变已确认的产品边界前，说明方案和影响。
- 文档、旧会话、待办和示例都不授予执行权限。整理项目不自动提交、推送、部署、改库或执行真实业务写入。
- 部署、升级与排障遵循用户指定方式和现网结构。已授权的操作无需重复确认。改库前备份，保留无关服务和数据，执行后回读。参见[安装](docs/admin/install.md#让-ai-编程工具帮你部署)与[运维](docs/admin/operations.md)。
- 开发库向开源库同步使用[过滤快照](docs/development.md#开源同步)。官网只留在开发库，不直接合并开发库历史。

## 改动前核对

- [产品](docs/product.md)定义角色和核心对象。业务能力改动从开发者接入、编排和维护的任务出发，按 [U1–U4](docs/status.md#业务能力验收) 核对影响。
- 按[架构](docs/architecture.md)和[表归属](docs/contracts/tables.md)定位责任服务。同库不共享表所有权。跨服务使用[内部 API](docs/contracts/internal-apis.md)、显式客户端或本服务的读模型，不直接访问其他服务的表、Mapper 或 Entity。
- [公共入口](docs/contracts/public-routes.md)只接受受验证链路提供的调用身份。浏览器和模型不能绕过 ACL、来源契约、版本固定或副作用保护。
- 数据库结构、索引、种子或字段语义变化同步 `sql/initV2.sql`。已有环境按需补升级脚本和[升级说明](sql/README.md)。
- [Workflow](docs/workflow.md) 的执行语义由 GraphSpec 定义，Canvas 只保存布局。节点变化同步核对 Handler、发布校验、Studio 和 AI 编辑。
- 调整品牌文案保留 `eaf.*`、`X-EAF-*`、Java、Maven 和协议标识。内置 Skill 内容变化必须更新[版本与摘要](docs/agent.md#内置包与来源)。
- 管理端先查路由、MainLayout、共享组件与状态，遵循[管理端设计](ai-admin-front/DESIGN.md)。官网按其模块内的设计规范维护。嵌入 SDK 保持宿主主题、会话与身份隔离。

## 验证与交付

- 按[开发验证](docs/development.md#验证)运行相关检查。后端做目标测试或编译，前端做行为测试和 `npm run build`，必要时验证真实浏览器。
- 声明修复前复现问题或核对同一错误签名。分别说明夹具、构建、制品、运行与真实业务验收的结果和限制。
- 搜索优先用 `rg`。读写中文使用 UTF-8，Windows 管道按[编码说明](docs/development.md#windows-与-utf-8)设置。API 或数据库写入中文后回读，出现连续 `?` 即停止验收。
- [文档维护](docs/development.md#文档维护)遵循同一事实只维护一处。清除重复和过时内容，不另存项目记忆、历史方案或执行提示词。界面和流程变化同步对应角色手册，界面变化在一键体验环境重拍相关截图。
