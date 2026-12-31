# 业务系统接入 SDK

要为插件中心打包扩展、生成签名市场或迁移独立的 DSH 工具，使用[插件开发工具](plugins/)和[插件手册](../docs/developer/plugins.md)。

先看[版本与升级说明](../docs/developer/sdk-releases.md)，再从项目接入工作台下载对应语言的安装包。各语言共用[接入协议](../docs/contracts/sdk-protocol.md)和[测试向量](../shared/ai-runtime-contract/src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json)。

| 技术栈 | 接入说明与源码 |
| --- | --- |
| Java / Spring Boot | [Starter](java/reachai-spring-boot2-starter/README.md) · [核心 SDK](java/reachai-capability-sdk/README.md) · [可选 JVM 运行器](java/reachai-workflow-jvm/README.md) |
| C# / ASP.NET Core | [ReachAI.AspNetCore](dotnet/README.md) |
| Go / net/http | [reachai-go](go/README.md) |
| Node.js / Express | [@reachai/node-sdk](node/README.md) |
| PHP | [reachai/php-sdk](php/README.md) |
| Python / FastAPI | [reachai-fastapi](python/README.md) |

在页面里嵌入助手见[浏览器 SDK](../docs/developer/embed-chat.md)。维护 SDK 时按[开发手册](../docs/development.md#sdk-版本与发布)构建、验证和留存安装包。

## 业务数据索引

应用服务先用项目凭据绑定索引编码。使用 [Java](java/reachai-capability-sdk/README.md#业务数据索引)、[Python](python/README.md#业务数据索引)、[Node.js](node/README.md#业务数据索引)、[Go](go/README.md#业务数据索引)、[C#](dotnet/README.md#业务数据索引) 或 [PHP](php/README.md#业务数据索引) 对应的调用方式。以下方法名以 Java 为例。

### 声明与写入

向 `declare(definition)` 传入索引结构。可按以下示例传对象，SDK 将 `fieldSchema` 编码为字符串。新声明为 `PENDING`，由管理员检查字段、模型和使用授权。收到 `CONFLICT` 时先核对已有结构，SDK 不会自动覆盖。仅在 `ACTIVE` 后开始同步。

```json
{
  "indexName": "订单",
  "sourceSystem": "erp",
  "fieldSchema": {
    "fields": [
      {"name": "name", "label": "名称", "type": "string", "required": true, "semantic": true, "keyword": true},
      {"name": "amount", "type": "number", "filterable": true}
    ]
  }
}
```

- `upsert(record)` 和 `batchUpsert(records)` 传完整字段快照，单批 1 至 500 条。仅推送获准用于索引的字段。同一 `bizId` 的写入和删除使用业务库提供的正整数 `revision`，每次变更严格递增。Node.js 需在安全整数范围内。可选的 `sourceVersion` 用于回源比对，默认是修订号的十进制字符串。
- `delete(bizId, revision)` 使用删除事件的修订号。业务系统重建同一 ID 时也应递增。重复投递同一修订号和相同内容会返回 `UNCHANGED`。过时事件、同版本不同内容、部分失败和残缺回执都会报错。
- `status(...ids)` 每次查 1 至 100 个 ID。写入返回的 `ACCEPTED` 只表示记录已接收。逐条检查 `READY`、`PENDING`、`FAILED`、`DELETED` 和 `MISSING`，对失败项核对修订号与错误原因。

### 断点初始化与后续变更

业务写事务同时保存待投递事件，提交后由宿主任务调用 `deliver(event)`。事件使用 `{"operation":"UPSERT","record":{"bizId":"O-1","revision":1,"fields":{"name":"采购订单"}}}` 或 `{"operation":"DELETE","record":{"bizId":"O-1","revision":2}}`。业务库负责持久化事件、失败重试、告警和成功后标记完成。重试沿用原事件，SDK 不会为重试递增修订号。

先可靠记录增量变更，再以稳定主键顺序分页读取历史记录。调用 `initialize(cursor, loadPage, checkpoint)`，每次 `loadPage(cursor)` 返回 `items` 和下一页的 `nextCursor`。非空页需提供未使用过的非空字符串游标，最后返回空列表结束。Java、C# 和 Go 对应 `ReachBusinessIndex.Page`、`IndexPage` 和 `IndexPage`。只有整页的业务 ID、修订号、状态和计数都核对通过，才调用 `checkpoint(nextCursor)`。宿主将断点落入可靠存储。失败后从上次保存的断点继续，遇到过时修订号先重新读取业务快照。

### 员工搜索

`search(query)` 和 `similar(bizId, topK)` 返回业务 ID、分数及源版本，仅用于服务端筛选。`query` 示例为 `{"query":"采购","topK":5,"mode":"HYBRID","conditions":[{"field":"amount","op":"GTE","value":100}]}`。相似检索可用 `similarBizId` 替换 `query`，先验证当前用户有权读取参照对象。

展示给员工之前，使用 `searchVisible(query, loadVisible)`。回调从已登录会话取得可信用户和租户，批量检查实际业务记录的行级权限，只返回获准展示的字段，并以业务 ID 为键。SDK 按候选顺序读取映射，忽略额外记录，被拒绝、失效或不存在的对象不会以索引内容替补。结果不足时逐次扩大召回，最多查询 3 次，每次至多 50 个候选，同一 ID 只回源一次。回源异常会传给宿主。

供 Agent 或 Workflow 使用时，将查询封装为要求员工身份的只读业务方法。业务后端从受信任的调用上下文获取员工和租户，按权限批量读取记录。将该方法授权给目标 Agent，或在 Workflow 中调用。

### 校验下载包

打包后运行 `python sdks/tests/business_index_loopback.py`，或追加 `java python node go php csharp` 中的语言名选择子集。测试用本机临时 HTTP 服务独立核验下载包发送的签名、路由与字段，并检查授权顺序、重复投递和残缺回执。依赖及环境变量见[脚本](tests/business_index_loopback.py)。这项验证使用模拟业务数据。
