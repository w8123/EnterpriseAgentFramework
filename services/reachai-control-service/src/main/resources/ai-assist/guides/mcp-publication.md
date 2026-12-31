# 把能力开放给员工的 AI 工具

1. 核对目标项目「{{projectCode}}」。未指定时用 `reachai_projects_list` 确定范围。用 `reachai_mcp_publications_list` 检查现有发布，避免重复创建。
2. 从 `reachai_business_methods_list`、`reachai_http_apis_list`、`reachai_workflows_list` 中选取完成任务所需的最小范围，按只读、写入与不可逆分组。员工个人连接不开放不可逆操作。
3. 按用户选定的范围用 `reachai_mcp_publication_create` 创建草稿，用 `reachai_mcp_publication_add_item` 或 `reachai_mcp_publication_add_items_batch` 添加条目（`sourceKind` 支持 `CAPABILITY`、`HTTP_API`、`WORKFLOW`，其中 `HTTP_API` 的 `sourceRef` 填已接纳 HTTP API 的 `qualifiedName`）。用 `reachai_mcp_publication_precheck` 核对解析和风险，再按要求用 `reachai_mcp_publication_request_change` 申请 PUBLISH。
4. 发布生效后，用 `reachai_mcp_publication_employee_access` 核实员工接入和写审批设置。需要改变这些设置时另行申请 EMPLOYEE_ACCESS，明确说明直接写入的影响。员工账号能否调用还取决于业务身份、连接和权限，不能凭发布成功宣称已办成业务。

员工看不到已发布工具时，用 `reachai_guide` 读取 `tool-acl` 主题，核对发布版本、工具标识和角色组合。同一能力可能同时供页面助手使用，变更前说明两端影响。

查询员工写操作审批时，用 `reachai_mcp_employee_write_approvals` 查列表，`reachai_mcp_employee_write_approval_get` 查详情。由有权审批的人在页面处理。审批通过后由服务端复核并以该员工身份执行，不能用平台发布审批代替，也不要再次发送写入。
