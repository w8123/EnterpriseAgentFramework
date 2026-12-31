# 从接口资料或源码导入 HTTP API

1. 核对目标项目「{{projectCode}}」和允许接入的业务范围。用 `reachai_projects_list` 核对可见项目。没有项目时先完成项目登记。不能修改源码时，优先使用已获授权的 OpenAPI、Postman、脱敏 HAR 或接口说明。没有可用接口或认证方式时先说明缺口，不假设能安装 SDK。
2. 用 `reachai_http_apis_list` 查重，必要时用 `reachai_http_api_get` 核对已有结构。整理方法、路径、参数、响应和用途。只传结构，排除域名、请求样本、业务数据和凭据。
3. 用户授权导入后用 `reachai_http_apis_upload` 分批上传，每批最多 200 条。同一方法与路径会覆盖，先核对差异。逐项检查结果并回读。文档标签和 `businessGroups` 是来源线索。平台不会自动生成历史分类。接纳后请按 `business-resources` 指南核对正式归属。
4. 接纳与试调用是独立操作。单条接口用 `reachai_http_api_get` 读取当前来源修订后再用 `reachai_http_api_accept` 接纳。存量只读查询接口较多时，可在确认来源无副作用后用 `reachai_http_apis_batch_accept`（默认 `readOnlyOnly=true`）按项目批量接纳只读接口，写操作仍逐条核验。不可仅凭 GET 判断只读。
5. 接纳后按 `business-semantics` 指南核对可用的前后端源码、接口资料、PRD 和补充说明。用 `reachai_project_semantics_upsert` 增量上报 `assetKind="HTTP_API"` 的语义卡，保留每种真实用法的参数组合和证据。核对只读报表的指标词条、对象视角和 `fieldSemantics` 的时间、单位与范围，上传后回读确认。发布 MCP 或用 `reachai_http_api_invoke_read_only` 试调用另按授权办理。单独说明哪些接口尚未接纳、未验证或不能以员工身份调用。
