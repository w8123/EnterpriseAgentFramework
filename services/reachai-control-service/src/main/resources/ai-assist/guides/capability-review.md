# 业务方法变更评审

1. 对项目「{{projectCode}}」用 `reachai_capability_changes` 分页核对扫描变更、当前状态和影响范围，默认查询待评审项。已有方法用 `reachai_capability_references` 核对引用。按业务模块、读写风险和变更类型展示差异，标明新增参数、移除字段、读转写、不可逆及影响已发布资源的项目。
2. 用户只要求核对时停在清单。用户要求处理时，按其选择逐项用 `reachai_capability_change_request_review` 提交申请。使用原 `diffItemId`，分别区分接纳 `APPLY`、忽略 `IGNORE` 和回滚已采纳项 `ROLLBACK`。每次申请使用独立的 `invocationId`。合并展示进度，保留各项申请编号，不重复提交或替人批准。
3. 对原连接、同一项目同次同步的多项新增能力接纳申请，按每组 2–20 个不同的 `approvalIds` 用 `reachai_read` 调用 `reachai_platform_approval_group`。使用返回的 `decision.reviewPath` 让本人集中核对，可设置 `waitSeconds` 为 0–20 秒读取各项进度。单项及其他变更按通用审批规则跟踪，不混入此组。
4. 只执行已批准且返回 `approvedTool` 的对应项，逐项回读变更及 `reachai_business_methods_list` 核对接纳范围。版本或影响发生变化时先看新差异。接纳契约不会自动办理业务、开放员工调用或授予角色权限。
