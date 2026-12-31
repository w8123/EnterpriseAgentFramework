# ReachAI Document Service

文档工作台的独立 Spring Boot 服务。Control 核验平台用户或嵌入会话后，签名调用 `POST /internal/document/commands`。Document 校验签名、时间窗与 nonce，按租户、身份来源、用户、项目隔离文档。浏览器只连接 Control。

服务拥有当前文档、版本快照和防重放表。`CREATE` 对同一范围内的业务引用去重，`SAVE` 必须指定 `baseRevision`，快照与当前版本在一个事务内提交，冲突返回 409。`LIST`、`GET`、`HISTORY`、`VERSION` 均受相同所有者约束。

PDF 草稿沿用上述范围与版本表。通过 `PDF_CREATE` 从文件重新提取分页正文，`PDF_PAGE` 按文档和版本返回页面与字形位置。`PDF_PREVIEW` 和 `PDF_APPLY` 从已保存的字节独立执行同一处替换，提交时比对原件、锚点、替换内容和渲染结果的摘要，再按基础版本提交。`PDF_RESTORE` 仅允许从本稿的历史版本创建新版本。普通 `SAVE` 只允许更新 PDF 标题和审阅信息。

服务以独立短时进程调用 PDFluent，使用 PDFium 和 Poppler 检查修改，单实例并发上限 2，单次超时 28 秒。运行环境见[配置 PDF 编辑环境](../../docs/admin/install.md#配置-pdf-编辑环境)，真实文件用例见[PDF 回归](../../docs/development.md#pdf-原文修改验证)。

使用 JDK 17 在仓库根执行 `mvn -pl :reachai-document-service -am test`。测试使用隔离的内存数据库。部署和配置见[安装手册](../../docs/admin/install.md#按需开启文档工作台)。文档表已纳入基线，已有库先做[版本检查](../../sql/README.md#版本检查与升级)。客户端接入见[开发者手册](../../docs/developer/embed-documents.md)。
