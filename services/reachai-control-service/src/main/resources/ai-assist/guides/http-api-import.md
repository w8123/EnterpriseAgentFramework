# 从接口资料或源码导入 HTTP API

1. 核对目标项目「{{projectCode}}」和允许接入的业务范围。用 `reachai_projects_list` 核对可见项目。没有项目时先完成项目登记。不能修改源码时，优先使用已获授权的 OpenAPI、Postman、脱敏 HAR 或接口说明。没有可用接口或认证方式时先说明缺口，不假设能安装 SDK。
2. 用 `reachai_http_apis_list` 查重，必要时用 `reachai_http_api_get` 核对已有结构。整理方法、路径、参数、响应和用途。只传结构，排除域名、请求样本、业务数据和凭据。
3. 用户授权导入后用 `reachai_http_apis_upload` 分批上传，每批最多 200 条。同一方法与路径会覆盖，先核对差异。逐项检查结果并回读。
4. 接纳与试调用是独立操作。仅对已确认的接口，用 `reachai_http_api_get` 读取当前来源修订，再用 `reachai_http_api_accept` 接纳。核对认证、身份范围和副作用后，按需用 `reachai_http_api_invoke_read_only` 做只读试调用。单独说明哪些接口尚未接纳、未验证或不能以员工身份调用。
