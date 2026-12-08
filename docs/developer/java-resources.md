# 在业务 Java 代码中调用模型、知识库与工作流

订单系统可以在普通 Service、Agent 工具或 Workflow 的业务方法中直接注入 Starter 自动装配的统一客户端 **`ReachAiClient`**（也可继续按需单独注入 `ReachAiResources` 或 `ReachWorkflowClient`）。调用方只使用项目内的资源别名与流程编码，平台管理员决定每个别名映射到哪个具体资源，模型凭据始终保存在 ReachAI。服务端依据项目签名授权，后台任务也可使用。

## 让管理员给项目授权

1. 在 ReachAI 查看已经接入的项目编码与数字 ID，在模型中心选择启用的对话模型实例，记下实例 ID。模型可以归属本项目，也可以是平台全局模型。直接通过 `ReachAiResources` 生成文本或 JSON 时，选择使用 OpenAI 兼容协议的实例。
2. 知识库请选择本项目或明确授权工作区的本地知识库，确认它已启用，访问模式为 `ALL_CALLERS`，文件已经解析。记录知识库的数字 ID。删除后重新用相同编码创建知识库，需要重新授权新的数字 ID。
3. 在 **Control 服务** 的 Spring Boot 配置中添加别名映射。以下项目、资源 ID 为示例，替换成当前环境的实际值。

```yaml
reachai:
  project-resources:
    projects:
      order-service:
        project-id: 42
        workspace-id: default
        models:
          order-summary: "llm-instance-actual-id"
        knowledge:
          return-policy: 17
```

`workspace-id` 绑定项目可访问的工作区。读取工作区共享库时此项必填，并须与知识库现有工作区相同。读取项目库时可省略，知识服务始终核对项目归属。

例如，保存为 `project-resources.yml` 后，可在原 Control 启动命令末尾追加 `--spring.config.additional-location=file:./project-resources.yml`。保留部署现有的附加配置位置。按部署方式重启全部 Control 实例。

**推荐免重启可视化配置**：具备对应项目写权限的管理员可直接打开管理端「**项目详情 → 项目资源 → 项目资源授权**」（或在代码 Agent 缺模型/执行器授权提示处一键打开），也可以调用 `GET/PUT/DELETE /api/platform/project-resource-grants/{projectCode}` 动态维护数据库授权（表 `control_project_resource_grant`，并记审计）。保存动态授权后即以当前别名清单为准，在界面删除任意别名（含原 YAML 基线中的别名）立即撤权生效；点击「恢复 YAML 基线」删除动态记录后回退到 YAML 基线。相同项目编码关联的数字 ID 发生变化时，既有授权自动失效。

此外，业务代码通过统一的 `ReachAiClient`（或其底层 `ReachWorkflowClient`）即可对本项目已发布 Workflow 发起同步 `run` / 强类型 `runWorkflow(ReachWorkflow, input)` / `bindWorkflow(...)`、SSE 流式 `stream`、多轮 `RunOptions.conversationId(...)`、异步 `start` + `awaitCompletion`、有界并发批处理 `runBatch`、`signal`/`approve`/`reject` 与 `cancel`，无需先把 Workflow 发布到 MCP；需要跨系统或携带员工/应用连接身份调用 MCP / A2A 资产时，同样从 `reachAi.publishedToolsAsEmployee(...)`、`reachAi.publishedToolsAsApp(...)` 或 `reachAi.publishedAgent(...)` 获取对应客户端。

代码定义的 Agent、Workflow 会固定发布时使用的模型、知识库或托管执行器绑定。运行需要这些资源时，Runtime 向 Control 复核项目、原别名与实际目标。撤销别名、将别名改指其他资源，或者 Control 暂时不可达，都会阻止后续受该授权保护的调用。更换资源应重新同步并发布。已经发出的供应商请求按原调用完成。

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

`generate(alias, prompt)` 返回文本。`generateJson(alias, prompt, type)` 要求供应商支持 JSON 对象输出，在应用侧映射到 DTO；字段必填、金额范围等业务约束由业务方法校验。生成的 JSON 无法解析或映射时抛出异常。单次生成输入最多 16,000 个 UTF-16 代码单元，输出最多 2,048 个 token，有更小的实例上限时使用实例上限。

`search(alias, query, topK)` 返回证据段列表，包含 `fileId`、`chunkId`、标题、评分和正文。问题长度上限 2,000，`topK` 取 1 到 20。没有命中返回空列表，检索服务失败则抛出异常。平台单次最多释放 24,000 个正文字符，每段最多 4,000。此入口使用项目身份，逐文件授权、个人私有知识库和外部知识源不在可检索范围。业务系统提交当前员工的数据给模型前，仍须通过自己的业务鉴权。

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
