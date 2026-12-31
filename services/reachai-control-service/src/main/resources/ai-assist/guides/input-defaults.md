# 检查查询默认值声明

1. 核对项目「{{projectCode}}」和查询的实际来源。业务方法通过 `reachai_business_methods_list` 取 `qualifiedName`，HTTP 接口通过 `reachai_http_apis_list` 核对项目和来源。仅凭中文名称无法确定唯一来源时先澄清。
2. 用 `reachai_read` 调用 `reachai_project_input_default_policy_get`。传 `projectCode`、`sourceKind`（业务方法为 `CAPABILITY`，HTTP 接口为 `HTTP_API`）和 `sourceRef`（来源的 `qualifiedName`）。回读并核对同一项目、来源、修订和字段声明。
3. 只说明哪些字段允许设置查询默认值。这里不会读取或修改员工本人选择。需要开放字段时由有权维护人员在业务能力详情核对契约并保存，不能通过更改个人记忆代替。
