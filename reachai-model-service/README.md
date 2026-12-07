# ReachAI Model Service

`reachai-model-service` 负责官方模型目录同步、提供商账号、模型实例（含输入/输出单价元数据）以及统一签名的 Chat（含逐块流式与 OpenAI Vision `image_url` 多模态透传）、Embedding 与 Rerank 网关调用。只读写自有表；跨服务通过带请求体签名与防重放 Nonce 的显式内部 API 协作，同库不改变所有权。

- 源码：`src/main/java/`，配置：`src/main/resources/application.yml`。
- 公共请求、身份和调用方向见[架构](../docs/architecture.md)与[公共路由](../docs/contracts/public-routes.md)。
- 精确表归属见[所有权清单](../docs/contracts/tables.md)，服务间调用见[内部 API](../docs/contracts/internal-apis.md)。

在仓库根目录运行相关模块测试：

```powershell
mvn -pl reachai-model-service -am test
```

本地构建/启动见[开发](../docs/development.md)，正式环境配置与验收见[运维](../docs/operations.md)。模块源码、配置和实际运行结果决定当前行为，本页不复制另一份端口、字段或部署状态表。
