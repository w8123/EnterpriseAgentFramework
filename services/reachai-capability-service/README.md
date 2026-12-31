# ReachAI Capability Service

`reachai-capability-service` 负责项目注册、实例、来源、契约接纳、业务方法/API、调用投影与 API 市场。只读写自有表；跨服务通过显式内部 API 协作，同库不改变所有权。

- 源码：`src/main/java/`，配置：`src/main/resources/application.yml`。
- 公共请求、身份和调用方向见[架构](../../docs/architecture.md)与[公共路由](../../docs/contracts/public-routes.md)。
- 精确表归属见[所有权清单](../../docs/contracts/tables.md)，服务间调用见[内部 API](../../docs/contracts/internal-apis.md)。

SDK 同步业务方法时，每个来源一次提交完整的 `capabilities` 清单，最多 5,000 项。分批提交不同子集会让前一批方法在新快照中缺失，可能产生移除记录。同步超时后先用原同步标识核对回执。清单大小不改变契约审核规则、员工权限和助手已发布的范围。

在仓库根目录运行相关模块测试：

```powershell
mvn -pl :reachai-capability-service -am test
```

本地构建/启动见[开发](../../docs/development.md)，正式环境配置与验收见[运维](../../docs/operations.md)。模块源码、配置和实际运行结果决定当前行为，本页不复制另一份端口、字段或部署状态表。
