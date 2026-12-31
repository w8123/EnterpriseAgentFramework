# C#、Python、Node.js、Go、PHP 接入

> 适合：业务系统不是 Java 的开发者。读完你会知道你的语言用哪个 SDK、怎么声明业务方法、要自己实现哪两个函数。

## 做完你会得到什么

和 Java 一样：业务系统启动后注册到 ReachAI，你显式登记的业务方法出现在「业务能力」里，AI 以员工身份调用它们。

五种 SDK 遵循同一份 [SDK 接入协议](../contracts/sdk-protocol.md)，概念完全一样，只是写法随语言变化。

## 选哪个 SDK

安装前在接入向导核对[当前版本、依赖范围和升级方法](sdk-releases.md)。

| 语言 / 框架 | SDK | 版本要求 | 详细说明 |
| --- | --- | --- | --- |
| C# / ASP.NET Core | `ReachAI.AspNetCore`（NuGet） | .NET 10 | [C# SDK](../../sdks/dotnet/README.md) |
| Python / FastAPI | `reachai-fastapi`（wheel） | Python 3.10–3.13，FastAPI 0.115+ | [Python SDK](../../sdks/python/README.md) |
| Node.js / Express | `@reachai/node-sdk`（npm 包） | Node.js 20+，Express 4.18–5.x | [Node.js SDK](../../sdks/node/README.md) |
| Go / net/http | `reachai-go`（源码包） | Go 1.22+ | [Go SDK](../../sdks/go/README.md) |
| PHP / 原生、Laravel、ThinkPHP | `reachai/php-sdk`（Composer 制品包） | PHP 7.4–8.4 | [PHP SDK](../../sdks/php/README.md) |

> 这些 SDK 都还没有发布到公共仓库，安装包在项目接入工作台下载，下载后先核对页面给出的 SHA-256。它们有完整的协议测试，但**还没有连真实 ReachAI 在生产业务系统上验收过**（PHP SDK 已在 ThinkPHP 8、Laravel 13 和原生 PHP 上用模拟平台跑通全流程），第一次接入时请预留联调时间。

其他框架（比如 Django、Koa、Gin）暂时没有官方适配。可以先用 [OpenAPI 导入](openapi-import.md) 接入 HTTP 接口。

## 所有 SDK 都要做的四件事

### 1. 配置

每个 SDK 都需要这几项，用环境变量或密钥管理服务提供，不要写进代码仓库：

| 配置 | 含义 |
| --- | --- |
| 注册地址（RegistryUrl） | ReachAI 地址 |
| 项目编码（ProjectCode） | 和平台上一致，全小写 |
| 项目环境（Environment） | 和平台项目一致，例如 `test`。接入后不能更换环境 |
| 业务地址（BaseUrl） | ReachAI 能访问到的业务系统地址 |
| 接入令牌（EnrollmentToken） | 只有第一次注册时需要 |
| 凭据存储 | 注册成功后长期凭据保存在哪里。SDK 自带加密文件存储，密钥要和文件分开保管 |
| 允许的业务页面来源 | 要嵌入助手时，业务页面的域名 |

### 2. 显式声明业务方法

每个 SDK 都要求你**明确列出**开放给 AI 的方法，并写清楚输入输出结构。例如「查询订单」：

C#：

```csharp
[ReachCapability("order.query", SideEffect = ReachSideEffect.Read, BusinessIdentityRequired = true)]
public Task<OrderView> QueryAsync([ReachParam("orderId")] string orderId) { ... }
```

Python：

```python
@reach.capability(name='order.query', title='查询订单', side_effect='READ',
                  business_identity_required=True,
                  parameter_names={'order_id': 'orderId'})
async def query_order(order_id: int) -> OrderView: ...
```

Node.js：

```ts
reach.capability({
  name: 'order.query', title: '查询订单', sideEffect: 'READ', businessIdentityRequired: true,
  inputSchema: { type: 'object', properties: { orderId: { type: 'string' } }, required: ['orderId'] },
  outputSchema: { type: 'object', properties: { id: { type: 'string' }, status: { type: 'string' } }, required: ['id', 'status'] },
  handler: async ({ orderId }) => { ... },
})
```

Go：

```go
sdk.RegisterCapability(reachai.Capability{
    Name: "order.query", Title: "查询订单", SideEffect: "READ", BusinessIdentityRequired: true,
    InputSchema:  map[string]any{ /* JSON Schema */ },
    OutputSchema: map[string]any{ /* JSON Schema */ },
    Handler: func(ctx context.Context, args map[string]any) (any, error) { ... },
})
```

PHP：

```php
$reach->capability('order.query', [$orders, 'find'], [
    'title' => '查询订单', 'sideEffect' => 'READ', 'businessIdentityRequired' => true,
    'parameters' => ['orderId' => ['type' => 'string']],
    'returns' => ['type' => 'object', 'properties' => [
        'id' => ['type' => 'string', 'required' => true], 'status' => ['type' => 'string', 'required' => true]]],
]);
```

`sideEffect` 和 `businessIdentityRequired` 的含义和 Java 相同，见 [Java 接入](java-starter.md#第-3-步声明业务方法)。

输入输出只支持明确的结构：标量、数组、有固定字段的对象。动态字典、递归对象、任意联合类型不支持。

### 3. 实现两个函数

| 函数 | 什么时候被调用 | 你要做的 |
| --- | --- | --- |
| 身份解析（PrincipalResolver） | 业务页面上的助手换令牌时 | 从业务系统**服务端已验证**的登录态里取出项目内唯一的外部用户标识和角色。平台 `attributes.tenantId` 只能省略或填 `default`，业务租户由后端按可信映射还原 |
| 身份桥（SecurityBridge） | AI 调用业务方法时 | 把平台传来的员工身份还原成业务系统的登录上下文，再执行方法 |

这两个函数是安全的关键，原则见 [业务身份桥](business-identity.md)。SDK 示例里它们都是抛异常的占位，**必须**换成你系统的真实实现。

### 4. 挂载路由，启动注册

- C#：`app.MapReachAI()`
- Python：`reach.mount(app)`。首次接入且尚未选择模块时，可先用 [工作台接入模式](../../sdks/python/README.md#工作台首次接入) 注册和验证嵌入。
- Node.js：`app.use(createReachRouter(reach))`，监听后调用 `reach.start()`
- Go：`mux.Handle("/reachai/", sdk.Handler())`
- PHP：Laravel / ThinkPHP 自动注册路由；原生 PHP 在入口文件调用 `$reach->handleGlobals()`。PHP-FPM 没有后台线程，注册和心跳用命令行（`php artisan reachai heartbeat`、`php think reachai heartbeat` 或 `vendor/bin/reachai heartbeat`），配到 cron 每分钟执行

仅对 SDK 验签的服务端回调放行业务登录拦截。浏览器换票 `POST /reachai/embed/token` 必须核验业务登录态，见[业务身份桥](business-identity.md#放行-reachai-路径)。

Python（`reachai-fastapi`）与 Node.js（`@reachai/node-sdk`）除上述服务端接入能力外，还提供与 Java 对齐的统一门面 **`ReachAiClient`**（含 `ReachAiResources` 多轮 `chat` 与 `fallbackAliases` 容灾降级、独立提示词库 `get_prompt`/`render_prompt`、项目隔离跨会话实体存储 `ReachStore` `store_put`/`storePut` / `store_get`/`storeGet` / `store_delete`/`storeDelete` / `store_search`/`storeSearch` / `store_namespaces`/`storeNamespaces`、Pydantic/JSON Schema 强类型结构化输出与自愈重试、SSE `stream_chat`/`streamChat`、`embed`、`rerank`、支持多查询 RRF 与相邻段落父上下文扩展的 `search_knowledge`/`searchKnowledge`，以及 `ReachWorkflowClient` 断点/检查点/Time-Travel/崩溃续跑/反馈与客户端 Span、`ReachAgent.define(...)` 同项目移交与钩子管线、`ReachGraph.workflow(...)` 含受控回边/状态归约/动态扇出/知识检索多查询改写与上下文窗口/`review_edit` 构建器与代码资产同步）、进程内单测运行器 **`LocalGraphRunner`**（含断点与 `fork_and_replay`）以及 CI 评测与链路埋点工具 **`ReachEvalRunner`** / **`ReachTracer`**。C#（`ReachAI.AspNetCore`）、Go（`reachai-go`）与 PHP（`reachai/php-sdk`）同样内置项目签名消费客户端 **`ReachAiResources`**（Go 为 `client.Resources()`，PHP 为 `$reach->resources()`）与 **`ReachWorkflowClient`**（Go 为 `client.Workflows()`，PHP 为 `$reach->workflows()`），覆盖模型生成/对话/向量/重排、高级知识检索、提示词中心、`ReachStore` 及工作流运行/检查点/时间旅行/反馈上报。用法见各自目录下的 README。

## 工作流流式请求如何续查

用相同幂等键重连，原执行仍在运行或取消中时，Python 与 Node.js 的 `stream` 会返回一个 `execution.snapshot` 事件。读取 `event.data["executionId"]`，交给 Python 的 `await_completion` 或 Node.js 的 `awaitCompletion` 继续查询。快照的 `event.result` 为空。遇到 `CANCELLING` 仍需等待执行方确认，已发出的写入需要回到业务系统核对。详见[工作流执行规则](../workflow.md)。

## 多实例部署要注意

- Python、Node.js、Go、PHP 的嵌入验收要核对同一项目唯一在线实例的语言、签名换票和真实问答。多个实例导致来源不唯一时，请在隔离的单实例验收环境中重新登录验证。只接入 SDK 时核对注册和心跳，不要求业务资源快照。
- 一次性令牌只能用一次。多个进程或副本时，先让**一个**实例完成注册，其他实例共用同一份受保护的凭据。
- 签名回调的防重放默认只在单进程内有效。多进程、多副本时，按各 SDK 文档注入共享的 nonce 存储。
- 业务系统用户退出时，调用 SDK 的「撤销业务会话」接口，失败要可靠重试。

## 文字识别和语音

各语言 SDK 均可直调已授权服务，调用顺序和临时文件约束见[示例](java-resources.md#调用文字识别和语音服务)。Node 和 PHP 使用 `listAvailableModels`、`uploadModelFile`、`ocr`、`synthesizeSpeech`、`transcribe`。Python 使用相应的蛇形异步方法。Go 在 Resources 上调用，C# 使用 Async 方法。

## 核对结果

启动后回 ReachAI，在[项目详情](connect-project.md#检查运行状态)核对 **平台接入检查** 与 **业务服务心跳**。手动接入时也可在 **启动、同步与自检** 核对。再到[业务能力](capabilities.md)确认你声明的方法已同步。

## 遇到问题

**注册时提示项目编码不合法。** 编码必须和平台完全一致，全小写，只能有字母、数字、下划线和连字符。

**注册响应丢了，再启动报令牌已使用。** 在「项目管理」核对项目状态。项目仍为 **待接入** 时，点 **继续接入** 重新生成令牌。项目显示 **已注册** 时，核对部署中的受保护凭据存储。凭据也丢失时，联系平台管理员核验并恢复项目凭据。

更多见 [开发者常见问题](troubleshooting.md)。

## 下一步

- [业务身份桥](business-identity.md)
- [核对业务能力](capabilities.md)
