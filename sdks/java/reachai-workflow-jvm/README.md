# JVM Workflow Runner

`reachai-workflow-jvm` 为运行在 **JDK 17+** 上的 Java 业务应用提供进程内、零网络开销的只读 Workflow 本地执行与单元测试运行器，复用 [Capability SDK](../reachai-capability-sdk/README.md) 中的同一份代码定义。

```xml
<dependency>
  <groupId>com.enterprise.ai</groupId>
  <artifactId>reachai-workflow-jvm</artifactId>
  <version>2.0.1</version>
</dependency>
```

平台接入清单（`/api/ai-assist/artifacts/manifest`）在 `optionalArtifacts` 中提供本运行器的 JAR、POM 与 SHA-256 摘要。

## 两种本地运行器

| 运行器 | 适用定义 | 支持范围与安全边界 |
| --- | --- | --- |
| `ReachJvmWorkflows` | `ReachWorkflow.define(...)` 线性类型化方法链 | 在当前业务线程直接传递真实 Java DTO 对象，适合高频本地查询与试算；运行前整链预检，要求全部步骤均为显式只读（`READ`）本地方法 |
| `ReachJvmGraphRunner` | `ReachGraph.workflow(...)` GraphSpec v2 图 | 支持进程内执行条件分支、模板渲染、变量赋值、纯内存文档抽取、显式绑定的本地只读业务工具及可选注入的本地模型/知识检索桥接，适合本地编排单测与只读图加速 |

本地检索桥按库调用 `KnowledgeBridge.retrieve(knowledgeBaseCode, query, topK, similarityThreshold)`。第四个参数为可空的 `Double`。宿主应将显式阈值传给检索服务，包括 `0`。

图运行器可显式调用 `enableInteractiveTesting()` 测试审批和交互的暂停与恢复。模拟结果不授予真实审批权限。正式流程中包含写操作（`WRITE` / `IRREVERSIBLE`）、人工审批（`HUMAN_APPROVAL`）、跨系统远端能力或未桥接平台节点的流程在本地运行前即被拒绝，必须交由 ReachAI Runtime 平台编排执行。

## 宿主授权与审计上报

类型化方法链的调用方须实现宿主的 `authorize`（从当前服务端已认证业务会话校验员工、租户、项目及目标方法权限）与 `record`（记录运行编号、定义修订、步骤与状态）。如需在 ReachAI 运行中心统一查看本地运行轨迹，可在 `record` 中通过 Starter 自动装配的 `ReachAiAgentGraphClient.reportWorkflowEvent(...)` 上报事件（先同步对应 Workflow 修订，运行中心标记来源为 `JVM_HOST`）。完整用法见 [在 Java 项目中定义 Agent 和 Workflow](../../../docs/developer/java-definitions.md#在业务-jvm-内执行只读-java-方法链)。
