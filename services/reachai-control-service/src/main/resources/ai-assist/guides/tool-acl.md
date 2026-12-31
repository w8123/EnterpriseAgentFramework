# 核对调用权限与申请角色授权

1. 确认项目「{{projectCode}}」、员工实际角色组合、业务能力和使用入口。用 `reachai_tool_acl_roles` 查已有规则的角色，不能把它当作员工角色清单。用 `reachai_tool_acl_list` 核对现有规则与项目范围。
2. 对员工 MCP，用 `reachai_mcp_publications_list` 定位发布，核对当前发布版本。用 `reachai_mcp_publication_resolve_preview` 取解析成功的 `tool.sourceRef`，不能用顶层 sourceRef、别名或工具名代替。预览来自当前配置，与线上版本不一致时先核对差异。
3. 通过 `reachai_tool_acl_explain` 传项目、实际角色组合和目标列表，逐项解释允许或拒绝的原因。查询权限到此停止。助手固定能力、员工 MCP 发布、角色权限和业务系统自身授权需分别核对。
4. 用户要求变更时，先列出目标角色、影响入口、读写范围、覆盖或重新启用的规则及未涉及的权限。页面助手和员工 MCP 共用规则时说明对两端的影响。项目授权须明确项目范围，不得省略范围或扩大为 ALL。单条修改用 `reachai_tool_acl_request_change`，同一项目、同一角色、同一权限可用 `reachai_tool_acl_request_batch_grant` 一次申请 1–100 项。每项给出 `kind=TOOL` 和准确的 `name`。
5. 按平台审批规则跟踪原申请。执行后回读规则并复查允许项及应拒绝的对照项。未验证具体员工的真实调用时如实说明。
