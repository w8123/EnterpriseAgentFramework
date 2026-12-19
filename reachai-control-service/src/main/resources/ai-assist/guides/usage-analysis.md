# 分析平台用量

先核对用户要看的业务系统、时间范围和指标。只查需要的维度。

- 查谁在使用哪些工具，用 `reachai_mcp_usage`。查发布、连接数和近期调用失败情况，用 `reachai_mcp_overview`。
- 查模型消耗和估算费用，用 `reachai_mcp_usage_cost`。对比直达流程与模型推理的耗时和消耗，用 `reachai_mcp_usage_routes`。
- 查高频页面和重复操作，用 `reachai_mcp_usage_activity`。查询指定系统已有的归纳结论，用 `reachai_mcp_usage_activity_insights`。

报告统计范围、时间和单位。没有权限、没有记录和用量为零分别说明。估算费用不能当作结算账单。
