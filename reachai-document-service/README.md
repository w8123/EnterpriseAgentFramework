# ReachAI Document Service

文档工作台的独立 Spring Boot 服务。Control 核验平台用户或嵌入会话后，签名调用 `POST /internal/document/commands`。Document 校验签名、时间窗与 nonce，按租户、身份来源、用户、项目隔离文档。浏览器只连接 Control。

服务拥有当前文档、版本快照和防重放表。`CREATE` 对同一范围内的业务引用去重，`SAVE` 必须指定 `baseRevision`，快照与当前版本在一个事务内提交，冲突返回 409。`LIST`、`GET`、`HISTORY`、`VERSION` 均受相同所有者约束。

使用 JDK 17 在仓库根执行 `mvn -pl reachai-document-service -am test`。测试使用隔离的内存数据库。部署、配置和已有库升级见[安装手册](../docs/admin/install.md#按需开启文档工作台)与[数据库清单](../sql/README.md)。客户端接入见[开发者手册](../docs/developer/embed-documents.md)。
