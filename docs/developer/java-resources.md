# 在业务 Java 代码中调用模型、知识库与工作流

订单系统可以在普通 Service、Agent 工具或 Workflow 的业务方法中直接注入 Starter 自动装配的统一客户端 **`ReachAiClient`**（也可继续按需单独注入 `ReachAiResources` 或 `ReachWorkflowClient`）。调用方只使用项目内的资源别名与流程编码，平台管理员决定每个别名映射到哪个具体资源，模型凭据始终保存在 ReachAI。服务端依据项目签名授权，后台任务也可使用。

从业务表按自然语言找候选记录时，使用 `client.businessIndex(code)`。字段注解、同步与可见结果读取见[业务数据索引](business-data-index.md)。

## 让管理员给项目授权

仅上报业务方法、在管理台创建项目 Agent 或在 Studio 手工编排流程时，可以跳过这一步。调用已发布的 Workflow 本身也无需开放模型直调。若流程含 SDK 定义的资源节点，执行该节点时仍会检查原授权。

有项目写权限的人员进入 **项目详情 → 项目接入工作台 → 高级开发 → SDK 资源授权**。为每个模型或本地知识库添加别名，选择资源和用途后点 **保存授权**。可同时勾选两项，也可单独撤销。别名以小写字母开头，最多 64 个字符，可含小写字母、数字、下划线和短横线。

| 用途 | 何时勾选 | 示例 |
| --- | --- | --- |
| 代码定义 | 业务项目通过 SDK 登记 Agent 或 Workflow | 代码 Agent 使用对话模型，代码 Workflow 使用模型或检索知识库 |
| 业务代码直调 | 允许持有该项目凭据的服务直接调用模型或检索知识库 | 订单服务生成摘要、定时任务查询退货政策 |

仅为代码 Agent 补授权时，保留「代码定义」即可。直调权限适用于整个项目的签名调用，业务系统仍要校验员工的数据权限。模型需为已启用的项目或可见全局实例。只读托管执行器只供代码 Agent 使用。知识库限已启用的本地库。项目库和全局共享库可省略工作区 ID，工作区共享库要填写匹配的 ID。使用相同编码重新建库后要重新授权。

### 通过配置文件或接口维护

也可以在 Control 的 Spring Boot 配置中设置基线。下例只允许代码 Agent 使用 `customer-service`，只允许业务服务直接调用 `order-summary`，两种用途都可检索 `return-policy`。

```yaml
reachai:
  project-resources:
    projects:
      order-service:
        project-id: 42
        workspace-id: default
        models:
          customer-service: { instance-id: "chat-instance", definitions: true, direct: false }
          order-summary: { instance-id: "summary-instance", definitions: false, direct: true }
        knowledge:
          return-policy: { base-id: 17, definitions: true, direct: true }
        executors:
          order-analysis: ANALYZE_READONLY
```

修改配置文件后重启全部 Control 实例。管理台和 `GET/PUT/DELETE /api/platform/project-resource-grants/{projectCode}` 可在线读取、完整替换或删除动态授权。PUT 的模型值使用 `{"instanceId":"chat-instance","definitions":true,"direct":false}`，知识库值使用 `{"baseId":17,"definitions":true,"direct":true}`。每个别名至少选择一种用途。动态清单完整覆盖 YAML，空清单也会生效。删除动态清单会恢复 YAML 基线，请先核对基线中的用途。写入会记录审计。

业务直调按当次授权解析别名。代码 Agent、Workflow 发布时固定目标，使用时复核代码定义权限、别名和目标。改绑后需提高修订、重新同步并发布。撤销某一用途仅阻止后续对应调用，已发出的供应商请求会按原调用完成。

此外，业务代码通过统一的 `ReachAiClient`（或其底层 `ReachWorkflowClient`）即可对本项目已发布 Workflow 发起同步 `run` / 强类型 `runWorkflow(ReachWorkflow, input)` / `bindWorkflow(...)`、SSE 流式 `stream`、多轮 `RunOptions.conversationId(...)`、异步 `start` + `awaitCompletion`、有界并发批处理 `runBatch`、`signal`/`approve`/`reject` 与 `cancel`，无需先把 Workflow 发布到 MCP；需要跨系统或携带员工/应用连接身份调用 MCP / A2A 资产时，同样从 `reachAi.publishedToolsAsEmployee(...)`、`reachAi.publishedToolsAsApp(...)` 或 `reachAi.publishedAgent(...)` 获取对应客户端。

## 调用文字识别和语音服务

先为以下三个别名勾选「业务代码直调」 `scan`、`voice`、`meeting`。以下示例的 `reachAi` 是已配置项目凭据的 `ReachAiClient`。

```java
JsonNode allowed = reachAi.listAvailableModels();
String image = reachAi.uploadModelFile("scan", pngBytes, "image/png");
String text = reachAi.ocr("scan", image).path("text").asText();
byte[] audio = reachAi.synthesizeSpeech("voice", text, null);
String recording = reachAi.uploadModelFile("meeting", audio, "audio/mpeg");
String transcript = reachAi.transcribe("meeting", recording).path("text").asText();
```

能力查询只返回允许该项目直调且已启用的模型。用 `capabilities` 筛选有效能力（如 `vision`、`tools`、`parallel`、`reasoning`、`stream`、`json` 和 `schema`），再检查 `capabilitySources` 和 `tests`。例如 `tests["vision-check"]` 为 `OK` 表示当前配置通过读图验证，时间见 `capabilityTestTimes` 的同名字段（毫秒时间戳）。`capabilityLimits` 只包含已知的 Token 上限。`capabilityMode` 为 `DYNAMIC` 时能力随路由变化，`DECISION` 不适用普通对话。旧平台可能省略这些字段。

文件句柄有效期 15 分钟，绑定数字项目 ID 和模型实例，使用时再次核验别名。给视觉模型上传图片时用该对话模型的别名，将返回的句柄放入用户消息的 `imageUrls`。单个文件最大 8 MiB。请勿把临时句柄作为长期地址保存。

## 在业务方法里调用

引入与平台版本匹配的 `com.enterprise.ai:reachai-spring-boot2-starter`，并按[Java 接入](java-starter.md)配置 ReachAI 地址、项目编码和项目凭据（或一次性 Enrollment Token）。以下示例运行于 JDK 8 或以上，推荐统一注入 `ReachAiClient`：

```java
import com.enterprise.ai.reach.sdk.client.ReachAiClient;
import com.enterprise.ai.reach.sdk.client.ReachAiResources;
import com.enterprise.ai.reach.sdk.client.ReachWorkflowClient;
import java.util.Collections;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class ReturnPolicyService {
    private final ReachAiClient reachAi;

    public ReturnPolicyService(ReachAiClient reachAi) {
        this.reachAi = reachAi;
    }

    public List<ReachAiResources.Evidence> evidence(String question) {
        return reachAi.searchKnowledge("return-policy", question, 5);
    }

    public Summary summarize(String approvedOrderFacts) {
        return reachAi.generateJson("order-summary",
                "根据订单事实生成一个 JSON 对象，字段 summary 是一段中文简述。订单事实：" + approvedOrderFacts,
                Summary.class);
    }

    public ReachWorkflowClient.WorkflowExecutionResult triggerReview(String orderId) {
        return reachAi.runWorkflow("order-refund-check", Collections.singletonMap("orderId", orderId));
    }

    public static class Summary {
        public String summary;
    }
}
```

原有直接注入 `ReachAiResources` 与 `ReachWorkflowClient` 的写法继续保持完全兼容。

`generate(alias, prompt)` 返回文本；`generateJson(alias, prompt, type)` 在应用侧映射到 DTO。需要完整多轮对话、函数工具绑定（`ToolDefinition.fromInputType(...)`）、多模态图片（`ChatMessage.userWithImages(...)`）、容灾降级链路（`ChatOptions.fallbackAliases(...)` 以及模型实例配置的 `fallbackInstanceIds`，遇 `408`/`429`/`5xx`/网络超时自动切主备，流式仅在首块输出前切备，`400` 校验错误不切换）、服务端 JSON Schema 强校验加自动自愈重试（`schemaRepairRetries`，默认 `1` 次，上限 `2` 次）时，使用 `chat(alias, messages, options)` 或一步强类型 `chatStructured(alias, messages, OutputDto.class)`；需要逐 Token 实时输出（含 `content.delta`、`reasoning.delta`、`tool_call.delta` 与 `usage`）时，使用 `streamChat(alias, messages, options, listener)`。对于混合检索与业务侧 RAG，还可调用 `embed(alias, texts[, fallbackAliases])` / `embedOne(alias, text)`（对应 `EMBEDDING` 实例）与 `rerank(alias, query, documents, topN[, fallbackAliases])`（对应 `RERANKER` 实例）。需要解耦发版管理提示词时，可在管理台左侧 **「智能体开发 → 提示词库」**（`/prompts`）发布不可变提示词版本、对比双版本 Diff、在线校验变量渲染效果并一键切换 `production` / `staging` / `canary` 环境标签，业务代码通过 `getPrompt(promptKey, version, label)` 与 `renderPrompt(promptKey, variables, version, label)`（配合 `RenderedPrompt.toChatMessages()`，或直接复制抽屉内的 Java / Python / Node.js 代码片段）拉取渲染。单次文本生成输入最多 16,000 个 UTF-16 代码单元，多轮对话最多 64 条消息，单次请求输出 Token 受平台与模型实例较小上限约束。

`search(alias, query, topK)`（及高级重载 `search(alias, query, topK, queries, contextWindowChunks)` / `reachAi.searchKnowledge(...)`）返回证据段列表，包含 `fileId`、`chunkId`、标题、评分、正文以及可选 `sectionPath`（章节路径）与 `parentContext`（开启 `contextWindowChunks` 1–3 时按同文档相邻切片拼接并自动去除首尾重叠边界的父段落上下文）；传入 `queries`（最多 6 条改写查询）时由知识服务执行多查询 RRF（Reciprocal Rank Fusion）融合排序。问题长度上限 2,000，`topK` 取 1 到 20。没有命中返回空列表，检索服务失败则抛出异常。平台单次最多释放 24,000 个正文字符，每段最多 4,000。此入口使用项目身份，个人私有知识库和外部知识源不在可检索范围。业务系统提交当前员工的数据给模型前，仍须通过自己的业务鉴权。

需要跨会话保存客户偏好、工单摘要或业务实体长期记忆时，可直接调用项目隔离的 **`ReachStore`** 接口：`storePut(namespace, key, value[, indexText, embeddingAlias, ttlSeconds])`、`storeGet(namespace, key[, valueType])`、`storeDelete(namespace, key)`、`storeSearch(StoreSearchOptions)` 与 `storeNamespaces(prefix, maxDepth, limit)`。命名空间支持 `1..6` 级层级路径（如 `Arrays.asList("customer", "cust_1024")`），单条 JSON 值上限 64 KB，支持点分路径元数据过滤（如 `tier`、`profile.region`）、中英文词法打分以及绑定已授权 `EMBEDDING` 别名的余弦向量混合检索，所有数据严格按项目数字 ID 隔离在 `control_project_entity_store`。

普通 Java 项目可以只引入 `com.enterprise.ai:reachai-capability-sdk`，自己创建同一个客户端。

```java
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import com.enterprise.ai.reach.sdk.client.ReachAiResources;

ReachAiResources resources = new ReachAiResources(ReachAiClientConfig.builder()
        .endpoint(System.getenv("REACHAI_CONTROL_URL"))
        .projectCode("order-service")
        .appKey(System.getenv("REACHAI_APP_KEY"))
        .appSecret(System.getenv("REACHAI_APP_SECRET"))
        .build());
String summary = resources.generate("order-summary", "用一句话归纳以下已授权的订单事实……");
```
