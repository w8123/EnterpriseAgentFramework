# 在 Java 项目中定义 Agent 和 Workflow

先完成 [Java Starter 接入](java-starter.md)。业务方法在 Spring Bean 上声明 `@ReachCapability`，Workflow 定义步骤和数据流，Agent 声明职责以及可以选择的 Workflow。下面以售后试算为例，模型别名 `customer-service` 需要项目管理员先[授予项目使用权](java-resources.md)。

## 让两个定义随业务系统启动登记

```java
import com.enterprise.ai.reach.sdk.agent.ReachAgent;
import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AfterSalesConfig {
    @Bean
    public ReachWorkflow<String, RefundQuote> refundQuote(RefundService refunds) {
        return ReachWorkflow.define("refund-quote", String.class, RefundQuote.class)
                .name("退款试算")
                .description("读取订单并计算当前可退金额")
                .revision(1)
                .inputName("orderId")
                .step("calculate", refunds::quote)
                .build();
    }

    @Bean
    public ReachAgent afterSales(ReachWorkflow<String, RefundQuote> refundQuote) {
        return ReachAgent.define("after-sales")
                .name("售后助手")
                .description("解释订单的退款试算结果")
                .revision(1)
                .instructions("用户询问可退金额时，调用退款试算并说明金额依据。")
                .model("customer-service")
                .workflow(refundQuote)
                .build();
    }
}
```

`RefundService` 是你自己的 Spring 业务服务。例如给它的 `quote` 方法加上以下声明，再沿用服务原来的员工权限校验、查单和计算逻辑。返回类型 `RefundQuote` 使用业务项目自己的 DTO。

```java
@ReachCapability(name = "order.refund.quote", title = "核算可退金额",
        sideEffect = ReachSideEffectLevel.READ, businessIdentityRequired = true)
public RefundQuote quote(@ReachParam(name = "orderId") String orderId) {
    return orderService.quoteRefundForCurrentEmployee(orderId);
}
```

`step` 接受单参数、有返回值的注解方法引用。连续步骤依次消费前一步的返回值，SDK 在构造定义时检查类型并生成节点契约。平台编排时，由已接入的业务服务执行 Java 方法。上例用 `inputName("orderId")` 将标量入参公开为 `{"orderId":"订单号"}`。Studio 和 MCP 都展示这个名称，类型化 Java 调用仍直接传订单号。标量和集合省略 `inputName` 时沿用 `value`，DTO 直接暴露自身字段。多个业务参数可用 `capability(节点编码, 已接纳的能力限定名).input(参数名, 表达式)` 逐项映射。需要显式分支或循环时，用 `graph(ReachGraphSpec)` 描述完整的图。

`@ReachParam(required = true, description = "商城订单号")` 会进入节点的输入契约。当第一个步骤直接使用入口标量时，入口字段也会带上必填标记和说明。DTO 的内部字段由 DTO 自己声明。给已经发布的 Workflow 更改入口名称时，提高 `revision`、更新显式映射和调用方，再重新发布。绑定历史版本的调用继续使用原字段名。

例如部分退款涉及订单号、明细行和申请数量，可以把这三个字段放进 `RefundRequest`，让第一个步骤接收这个 DTO。当前员工、租户和数据权限由业务系统的登录上下文提供。采用云端编排时，Starter 校验回调凭据，再由[业务身份桥](business-identity.md)建立上下文；采用 JVM 编排时，业务方法直接读取当前已认证的业务会话。后台任务需要宿主明确提供其执行身份。

若 Agent 需要公司的售后话术，可在构造器上追加 `.skill("company/after-sales-reply", "1.2.0")`。换成当前项目可绑定的已发布包及其精确版本。Skill 包中的脚本继续按平台沙箱策略处理。

项目已获准使用托管分析时，可追加 `.managedExecutor("order-analysis")`，在 Control 对应项目的 `executors` 配置中将该别名映射到 `ANALYZE_READONLY`。当前受托管的执行器是 Codex，使用已有的只读分析沙箱、显式选择和审计。模型、Skill、工作流及执行器分别授权。

## 核对来源并发布

1. 用接入凭据启动业务项目，在「业务能力」核对注解方法及接纳状态，在 Workflow 列表打开「退款试算」。选择 `calculate` 可以查看节点入出参。
2. 在 Workflow Studio 校验并发布代码草稿。在 Agent 列表中打开「售后助手」，在概览页的「代码定义依赖与发布核对」面板直接核对模型授权、声明的 Workflow 版本、业务方法契约与在线实例修订覆盖（缺模型别名授权时可直接点「配置模型别名授权」），确认无误后点击「发布配置」。Agent 发布时解析已上线的同项目 Workflow 并固定版本。
3. 修改 Java 定义时增加该定义的 `revision`。同一内容和修订可以由多个实例登记。线上版本随发布切换；查看历史运行时以运行关联的版本为准。

删除 Bean 或者停止其中一个实例后，平台保留已登记资产和历史运行。退役时应先核对 Agent 和发布连接的依赖，再停用对应入口。

旧的 `ReachGraph.agent(...)` 仍按 Workflow 图登记。纯业务方法链推荐用 `ReachWorkflow.define(...)`；需要在 Java 代码中直接编排完整工作流图（结构化/自愈重试/视觉/只读工具流式循环 `LLM`、`DOCUMENT_EXTRACT`、`IF_ELSE`、`INTENT_CLASSIFIER`、`VARIABLE_ASSIGN` 多操作符、`HTTP_REQUEST`、`CODE`、`LIST_OPERATOR`、`LOOP`、`PARALLEL` 含 `dynamicParallel(...)` 动态扇出与 `stateReducer(...)` 状态归约、有界回边 `cyclicEdge(...)`、`SUB_WORKFLOW` 含 `subWorkflowAllowPause(true)`、`INTERACTION` 含 `REVIEW_EDIT` 审阅编辑表单、`HUMAN_APPROVAL`、中间 `ANSWER` 及节点重试/超时/容错策略）时，可使用 Java 8 DSL `ReachGraph.workflow(...)` 与路径辅助类 `ReachVars`，也可在 Workflow Studio 的「Workflow 源码」抽屉导出 Java / Python / TypeScript 代码。JDK 17 模块 `reachai-workflow-jvm` 除线性 `ReachJvmWorkflows` 外，另提供 `ReachJvmGraphRunner` 用于进程内本地只读执行与单测验证 `ReachGraph`：默认对平台治理节点保持 fail-closed，支持受控回边循环、状态归约、`DYNAMIC_MAP` 动态扇出、`LocalRunOptions.interruptBefore/After(...)` 动态断点与 `forkAndReplay(...)` 本地时间旅行，单测中可显式按需启用 `enableInteractiveTesting()`（驱动 `REVIEW_EDIT` / `HUMAN_APPROVAL` 挂起与 `resume(...)` 恢复）、`toolAwareLlmBridge`（测试 `agentTools` 工具循环与结构化 Schema 自愈重试）及 `mockHttpHandler` / `mockMcpHandler` / `mockSubWorkflow` / `codeRunner` 桩。配合 `ReachEvalRunner`（精确/包含/JSON/轨迹断言与可选自动回传 `CI_EVAL` 反馈）与 `ReachTracer`（嵌套客户端 Span 采集与 `flushToExecution`）可在 CI 中完成闭环回归。代码同步的 Workflow 骨架与权限绑定保持只读，平台层支持在 Workflow Studio 通过顶栏「参数热调」抽屉（对应 `PUT /api/workflows/{id}/sdk-param-overrides`）对白名单安全参数（Prompt、温度、检索 `topK` 与 `similarityThreshold`、回复模板、审批文案）做受控热调或一键恢复代码默认，并在后续 SDK 同步中自动保留存活项。使用 `ReachAgent.define(...)` 声明会出现在 Agent 列表的智能体（支持 `.handoff(...)` 同项目专职移交与 `.contextPromptTemplate(...)` / `.allowToolsForRole(...)` / `.redactPii(...)` / `.outputBlockedKeywords(...)` / `.beforeModelCapability(...)` / `.afterModelCapability(...)` 执行前后钩子）。

Spring Boot Starter 会自动装配统一门面 `ReachAiClient`（同时保留 `ReachWorkflowClient` 与 `ReachAiResources` Bean，均自动感知 Enrollment 持久化凭据与静态凭据），业务服务可直接 `@Autowired ReachAiClient` 对本项目已发布 Workflow 发起同步 `runWorkflow(...)`、强类型 `runWorkflow(ReachWorkflow, input)` / `bindWorkflow(...)`、SSE 流式 `workflows().stream(...)`（支持 `onDelta`、`onReasoningDelta` 与 `onProgress` 自定义进度事件）、多轮 `RunOptions.conversationId(...)`、动态断点 `RunOptions.interruptBefore/After(...)`、检查点与时间旅行（`listCheckpoints` / `getCheckpoint` / `updateState` / `recover`）、执行反馈与客户端 Span 上报（`submitFeedback` / `listFeedback` / `appendClientSpans`）、异步 `start(...)` + `awaitCompletion(...)`、有界并发批处理 `runBatch(...)`、挂起恢复 `signal(...)` / `approve(...)` / `reject(...)` 或 `cancel(...)`，并可通过 `RunOptions` 传入 `idempotencyKey` 与 `businessKey`。

升级旧的 SDK 流程时，先给项目授权原来使用的模型和知识库，再登记和发布新修订。旧快照如果缺少可验证的资源绑定，会在使用该资源时被拒绝。项目知识库授权仅开放检索，含 `KNOWLEDGE_WRITE` 的 SDK 图会在登记时被拒绝。完整兼容规则见 [SDK 接入协议](../contracts/sdk-protocol.md)。

如果同一个方法签名背后的业务规则会变化，可以在 `@ReachCapability` 上声明 `implementationRevision = "refund-rule-v2"`。升级同一方法编码时，分别核对项目契约和目标实例：

| 阶段 | 已发布并固定旧修订的 Workflow / Agent |
| --- | --- |
| 新旧实例同时上报心跳，项目来源和已接纳契约仍匹配旧发布 | 平台可派发。到旧修订宿主按原规则执行，到不提供该修订的宿主会被拒绝。 |
| 扫描并同步了同编码的新修订，来源与已接纳契约发生漂移 | 平台在派发前拒绝旧调用，即使旧宿主在线。 |
| 已接纳新契约 | 旧发布的固定契约与当前契约不匹配。发布使用新契约的 Workflow，并按需重新发布引用它的 Agent 或 MCP 工具。 |

如果旧审批必须在过渡期继续执行旧规则，给新规则使用新的方法编码，让两套方法同时出现在项目的完整同步清单中，并在接收流量的副本提供对应实现。未声明修订的方法保留原调用方式。

发布代码 Workflow 时，在「发布 Workflow 版本」窗口核对每个声明修订的业务方法。对应代码 Agent 详情页的「代码定义依赖与发布核对」、项目详情顶部的提示抽屉以及存在代码 Agent 或待处理登记时的接入工作台，也会显示当前代码所需修订，以及已发布 Agent 实际固定的 Workflow 版本。点击「刷新心跳」可重新统计最近 5 分钟在线的实例。匹配数表示这些实例上报了所需方法和修订，其他修订或缺失该版本路由计入「无对应修订」。旧 SDK 或清单读取失败计入「未知」。当各在线实例分别上报独立可达地址时，平台在派发带 `implementationRevision` 锁定的调用时会优先路由至匹配该修订的在线实例；若多副本共用同一网关入口地址，则仍按网关地址转发，混部期间到达其他修订仍可能返回 409。

同一项目的并发副本使用不同的 `reachai.project.instance-id`。可用 Pod 名称或实例槽位标识；未配置时 Starter 在进程启动时生成唯一标识，重启后的旧记录在心跳过期后退出统计。

## 从业务代码调用已发布的资产

调用其他业务应用开放的 Workflow 或方法时，在 MCP 互联中心配置发布和授权。使用该连接可见的 **Tool 名称** 调用。应用连接和员工个人连接各有自己的工厂方法。以下是 Java 8 调用例子。

```java
ReachAiPublishedTools tools = ReachAiPublishedTools.employee(controlUri, employeeTokenSupplier);
JsonNode available = tools.list();
ReachAiPublishedTools.CallResult result =
        tools.call(publishedToolName, Collections.singletonMap("orderId", orderId));
if (result.isError()) {
    handleRefusal(result.getErrorCode(), result.getPublicMessage(), result.getTraceId());
} else {
    displayResult(result.getOutput(), result.getRunId());
}
```

上例类型位于 `com.enterprise.ai.reach.sdk.client`，`JsonNode` 来自 Jackson。应用发布连接使用 `ReachAiPublishedTools.application(controlUri, publicationTokenSupplier)`。审批、工具可见性和身份范围由连接决定。响应超时后，有副作用的调用应先按业务编号核对执行结果。

对于自己有 Java 类型定义的 Workflow，推荐在应用装配时绑定一次。平台模式在每次运行时从此连接获准的发布中查找对应 Workflow，JDK 17 本地模式使用下一节的宿主。两种绑定都返回 `com.enterprise.ai.reach.sdk.workflow.ReachWorkflowCall<I, O>`，订单服务可以把它当作依赖注入。

```java
ReachWorkflowCall<String, RefundQuote> calculate = tools.bind(refundQuote);
// JDK 17 本地执行时，改用 new ReachJvmWorkflows(host).bind(refundQuote)
ReachWorkflowResult<RefundQuote> result = calculate.run(orderId);
if (result.isSuccess()) {
    displayRefund(result.getOutput());
} else if (result.isPending()) {
    showApproval(result.getApprovalId());
} else {
    handleRefusal(result.getErrorCode(), result.getPublicMessage(), result.getTraceId());
}
```

类型化发布需要图的终点具有明确的输出契约。例如退款方法返回 `RefundQuote`，调用方拿到的就是这个 DTO。复杂图可以设置一个输出节点整理对外字段。平台在发起写审批或执行前核对项目、Workflow 编码和该固定版本的输入、输出契约。需要固定连接上的 Tool 名称时，使用 `tools.bind(refundQuote, publishedToolName)`。同一个 MCP 服务只允许添加同一来源一次。员工连接有多个系统时，用 `tools.forProject("order-service").bind(refundQuote)` 指定项目。可以组合项目和别名。

没有匹配的授权发布时，`getErrorCode()` 返回 `MCP_WORKFLOW_BINDING_NOT_FOUND`。检查连接权限、Java 定义与已发布版本，并确认管理员已在升级 Control 后重新发布对应的 MCP 服务。多个匹配返回 `MCP_WORKFLOW_BINDING_AMBIGUOUS`，多系统连接缺少项目返回 `MCP_WORKFLOW_BINDING_PROJECT_REQUIRED`。旧版 Control 未实现此协议方法时，SDK 返回 `MCP_WORKFLOW_BINDING_UNSUPPORTED`。

单步只读方法用 `ReachBusinessRefusal` 返回可向用户展示的拒绝原因时，调用方从 `getPublicMessage()` 读取提示。该值为空时，界面使用自己的通用提示。开发者可以用错误码、运行编号和追踪号排查。

当单个只读业务方法明确拒绝查询时，`result.isSuccess()` 为 `false`。`getErrorCode()` 返回 `CAPABILITY_BUSINESS_REFUSED`，`getPublicMessage()` 返回业务系统专门为用户编写的提示；云端运行还可用 `getRunId()` 和 `getTraceId()` 在平台查找调用。其他错误的 `getPublicMessage()` 返回 `null`。参见 [Java 方法中的业务拒绝](java-starter.md)。

对已通过 A2A 发布的 Agent，使用**该发布的主机地址**和 A2A 调用方凭据。提交后保存任务 ID，根据任务状态读取结果。

```java
ReachAiPublishedAgent agent = new ReachAiPublishedAgent(publicationUri, a2aKeySupplier);
JsonNode task = agent.send(messageId, "解释这次退款的处理流程");
JsonNode latest = agent.getTask(task.get("id").asText());
```

## 在业务 JVM 内执行只读 Java 方法链

JDK 17 及以上的业务程序可额外引入 `com.enterprise.ai:reachai-workflow-jvm:1.0.0-SNAPSHOT`，并把同一个 `ReachWorkflow` 交给 `com.enterprise.ai.reach.jvm.ReachJvmWorkflows`。该运行器在当前业务线程上传递实际 Java 对象，适合本地查询和试算。

打开自建平台的 `/api/ai-assist/artifacts/manifest`，在 `optionalArtifacts` 找到该运行器的安装命令、JAR、POM 及对应的 SHA-256。已有环境升级平台时先按 [SQL 清单](../../sql/README.md) 安装 Agent 来源字段。

```java
ReachJvmWorkflows runner = new ReachJvmWorkflows(host);
ReachJvmWorkflows.Result<RefundQuote> result = runner.run(refundQuote, orderId);
RefundQuote quote = result.output();
```

宿主实现 `ReachJvmWorkflows.Host` 的两个方法。`authorize` 从当前已验证的业务会话检查员工、项目及每个方法的权限。`record` 接收运行编号、定义修订、节点、时间和状态，接入业务审计。运行器在开始前检查整条链；含写操作、远端能力、模型节点、审批或自定义字段映射的流程使用平台编排。业务参数和计算结果由业务进程持有。

要在 ReachAI 查看本地方法链的运行记录，将 Starter 的 `ReachAiAgentGraphClient` 注入宿主，在 `record` 中调用：

```java
registry.reportWorkflowEvent(event.runId(), event.workflowCode(), event.sourceRevision(),
        event.stepId(), event.state().name(), event.time().toEpochMilli());
```

先同步 Workflow 修订，再上报该修订的运行。隔离网络的业务系统可以在宿主记录事件并按顺序补报。运行中心把这些事件标记为 `JVM_HOST`。
