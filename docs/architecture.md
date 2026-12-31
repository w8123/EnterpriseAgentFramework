# 架构

## 五个核心服务和可选文档服务

| 服务 | 职责 | 本地默认端口 |
| --- | --- | ---: |
| `reachai-control-service` | Control / Embed Gateway：公共 API、平台身份、页面接入、MCP/A2A、标准 Skill 和治理编排 | 18603 |
| `reachai-runtime-service` | Runtime Host：Agent、Workflow、GraphSpec、运行、Trace、评测和自动化 | 18604 |
| `reachai-capability-service` | Capability Catalog：注册、来源、业务方法/API、变化接纳和 API 市场 | 18605 |
| `reachai-knowledge-service` | Knowledge / Retrieval：文件、解析、知识检索、业务数据索引和记忆检索投影 | 18602 |
| `reachai-document-service` | Document Workspace，独立保存当前草稿和不可变版本，校验原始版本号，按需部署 | 18609 |
| `reachai-model-service` | Model Gateway：模型目录、实例、Chat、Embedding 和 Rerank | 18601 |

浏览器和外部协议请求由 Control 验证相应身份，再进入 owning service。Knowledge 的 context path 为 `/ai`，Model 使用 `/model`；管理端请求仍经 Control 的认证边界，不直连内部服务端口。

```mermaid
flowchart LR
    B[业务系统 / 管理端 / 外部客户端] --> C[Control]
    C --> R[Runtime]
    C --> A[Capability]
    C --> K[Knowledge]
    C --> M[Model]
    C --> D[Document]
    R --> A
    R --> K
    R --> M
```

## 数据与调用边界

- 同一部署共用 MySQL 8 或达梦 DM8，每张表只有一个 owner，详见[表所有权](contracts/tables.md)。
- `reachai-database` 负责数据库选择、驱动、版本检查和会话锁。服务按连接元数据选择 MyBatis 方言，通用 SQL 优先，厂商差异收在所属 Mapper 的 `databaseId` 分支。达梦用读已提交作为连接池默认，明确请求可重复读的快照事务映射到串行化。升级入口见[数据库说明](../sql/README.md)。
- 跨服务使用显式 client、内部 API 或服务自有 read model，不直接访问其他服务的 Mapper、Entity 或表。
- 内部请求绑定真实身份、目标资源、精确 body、时间窗与 nonce；路径叫 `/internal` 本身不构成认证。
- 当前接口按[公共路由](contracts/public-routes.md)和[内部 API](contracts/internal-apis.md)维护。Control 应保留下游明确的 4xx/5xx 语义，不用 HTTP 200 包装资源不存在或冲突。

## Runtime 内核

Runtime 的 `SupervisorPlatform` 负责计划、执行授权、交互恢复和结果交付。默认由 AgentScope Supervisor 负责理解、选择与有限重规划。[智能体主引擎](agent.md#智能体主引擎与流程策略)也可通过 `DecisionEngines` 接入服务端授权的决策提供方。`DecisionProvider` 只交换受限的结构化提议与用量，工作流内核通过 `WorkflowSopPolicy` 独立核验每次调整。[交互式查询引擎](agent.md#交互式查询引擎)通过 ReadPlanner 接口为指定 Agent 的 A2UI 回合提供只读规划，工具执行和等待恢复由 Runtime 负责。已批核的 Skill 脚本通过独立沙箱服务执行；托管执行器使用按任务创建的 Docker 容器或 Kubernetes Job。两类后端独立配置，支持范围见[当前边界](status.md)。Workflow 执行经过 `RuntimeGraphSpecExecutor`、编译器、不可变 Handler 注册表和类型化 Port。GraphSpec 是唯一执行语义，Canvas 只保存布局。节点能力、AI 编辑和发布校验必须一致，详见[Workflow](workflow.md)。

Control 管理插件草稿校验、企业发布与安装状态。Runtime 通过[插件运行进程](developer/plugins.md#插件运行进程)执行计算工具。已安装的 Agent 扩展由 Runtime 按版本与摘要向 Control 解析，复制进 Workflow 的计算节点由 GraphSpec 固定代码和执行方式。

## 服务内模块

服务内模块声明和依赖方向只维护在 [internal-module-boundaries.json](../scripts/architecture/internal-module-boundaries.json)。模块通过 application port 或不可变 contract 协作，不越过对方持久化边界，不引入循环依赖；基础设施事件通过 port 交给产品模块处理。

六个服务均检查模块声明、循环依赖和跨模块持久化引用。Capability、Knowledge 和 Model 的既有耦合按具体依赖边或「源文件与引用类型」登记。检查拒绝新增违规和已失效的例外，消除依赖时同步删除对应条目。

Control 的 Agent 配置 HTTP 入口负责请求授权与代理；[RuntimeAgentBindingGuard](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/runtime/RuntimeAgentBindingGuard.java)集中负责 Skill / A2A 绑定的草稿组装、发布前复核与项目迁移限制。普通发布和更新 Workflow 引用版本共用同一套绑定校验。

SDK 与 Starter 保持 Java 8 兼容；平台服务运行于 Java 17。公共工作区契约位于 `ai-runtime-contract`，共享基础设施位于 `ai-common`。依赖版本以根目录及模块 `pom.xml` 为准。
