# Capability SDK

Java 8 兼容的业务能力声明、代码即定义（Agent / Workflow）与签名客户端核心库，不依赖 Spring 运行时。业务领域模块引入本依赖声明契约与流程；Spring Boot 启动模块配合引入 [Spring Boot Starter](../reachai-spring-boot2-starter/README.md)。

```xml
<dependency>
  <groupId>com.enterprise.ai</groupId>
  <artifactId>reachai-capability-sdk</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

实际接入时使用平台项目接入工作台（onboarding manifest）给出的版本、安装脚本与 SHA-256 摘要校验制品，不猜测外部制品仓库地址。

## 核心契约与客户端

| 包 / 核心类型 | 用途 |
| --- | --- |
| `@ReachCapability`、`@ReachParam`、`@ReachOutput`、`ReachSideEffectLevel` | 显式声明开放给 AI 的 Java 业务方法、入出参契约、副作用等级、业务身份要求（`businessIdentityRequired`）、角色要求与规则修订（`implementationRevision`） |
| `ReachBusinessRefusal` | 单步只读业务方法向调用方返回可安全展示的业务拒绝提示（映射为 `CAPABILITY_BUSINESS_REFUSED`） |
| `ReachWorkflow`、`ReachGraph`、`ReachVars` | 在 Java 8 代码中声明类型化业务方法链或完整 GraphSpec v2 工作流图（支持分支、循环、并行、结构化/多模态/只读工具循环 LLM、文档抽取、代码、人工确认与重试容错策略） |
| `ReachAgent` | 在 Java 代码中声明智能体身份、系统指令、项目授权模型别名、可调用 Workflow、精确版本标准 Skill 与获准的只读分析执行器 |
| `ReachWorkflowClient` | 使用项目凭据精确请求体 HMAC 签名直接调用 `/api/project-workflows/{projectCode}/...`，支持同步 `run`、SSE 流式 `stream`、异步 `start` / `awaitCompletion`、有界并发批处理 `runBatch`、交互恢复 `signal` / `approve` / `reject` 与 `cancel`（支持 `idempotencyKey` 与 `businessKey`） |
| `ReachAiResources` | 通过项目签名与管理员授权的资源别名在普通 Java 业务代码中安全调用平台大模型（`generate` / `generateJson`）与本地 `ALL_CALLERS` 知识库检索（`search`），模型密钥不落业务端 |
| `ReachAiPublishedTools`、`ReachAiPublishedAgent` | 通过员工个人连接或应用客户端凭证调用 MCP 开放服务（含 `reachai/workflows/call` 类型化契约指纹核验）与 A2A 发布智能体 |
| `bizindex`（`ReachBusinessIndexAccessScope` 等） | 构造带版本的回源鉴权结果，核对当前已验签员工、租户、项目与业务对象可见性 |

注解与客户端不替代业务系统自身的鉴权：最终租户隔离、行级数据权限和数据库事务仍由宿主业务服务负责。完整接入步骤见 [系统接入](../../../docs/integration.md)，代码定义与调用示例见 [Java 代码定义 Agent 和 Workflow](../../../docs/developer/java-definitions.md) 及 [Java 调用模型与知识库](../../../docs/developer/java-resources.md)。
