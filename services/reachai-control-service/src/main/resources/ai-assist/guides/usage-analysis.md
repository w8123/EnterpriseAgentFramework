# 分析平台用量

先核对用户要看的业务系统、时间范围和指标。只查需要的维度。

- 查谁在使用哪些工具，用 `reachai_mcp_usage`。查发布、连接数和近期调用失败情况，用 `reachai_mcp_overview`。
- 核对明细时，先用 `reachai_mcp_usage` 读取指定项目报表，再用 `reachai_mcp_usage_evidence` 传相同的 `projectCode`、`days` 和报告返回的 `asOf`。来源 `kind` 分为员工工具调用 `CALL`、助手工具调用 `ASSISTANT`、员工写审批 `APPROVAL` 和嵌入对话 `CHAT`。只查失败项用 `failures=true`。按 `hasMore` 和 `offset` 分页，每页最多 20 条。时间窗口失效时重新读取报表。只返回元数据，CHAT 还需同项目运行中心读权限且不支持按工具名过滤。
- 查模型消耗和估算费用，用 `reachai_mcp_usage_cost`。对比直达流程与模型推理的耗时和消耗，用 `reachai_mcp_usage_routes`。
- 查高频页面和重复操作，用 `reachai_mcp_usage_activity`。查询指定系统已有的归纳结论，用 `reachai_mcp_usage_activity_insights`。
- 核对指定项目的采集范围、搜索记录开关、姓名隐藏和保留天数，用 `reachai_mcp_usage_activity_settings`。变更采集策略由有权限的管理人员在平台处理。

报告统计范围、时间和单位。没有权限、没有记录和用量为零分别说明。估算费用不能当作结算账单。
