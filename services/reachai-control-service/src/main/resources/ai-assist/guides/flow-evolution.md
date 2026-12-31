# 查看流程改进

通过 `reachai_read` 查询用户指定的项目。先确认项目和统计周期，支持 7、30、90 天。

- 查询已有执行经验时，向 `reachai_flow_evolution_experience_list` 传 `projectCode`，区分待审、已启用和已撤销的经验。
- 查看调整建议时，用 `reachai_flow_evolution_overview` 传 `projectCode` 和 `days`。有多条建议时，向用户展示工作流、节点和调整动作供选择。
- 预览和效果对比还需该项目工作流读权限。使用所选 `sopSuggestions` 的 `projectCode`、`agentId`、`workflowId`、`workflowVersionId`、`toolName`、`nodeId`、`action` 和总览的 `days`。版本、草稿或历史样本变化时刷新总览，重新确认选择。
- 用 `reachai_flow_evolution_sop_preview` 说明拟修改内容、历史样本和风险。若 `canApply=false`，解释 `blockedReason`。预览不会保存草稿。
- 用 `reachai_flow_evolution_sop_effects` 对比建议基线与当前线上版本的运行完成率、调整比例和消耗。若 `sufficient=false`，说明版本相同、助手未引用当前版本或样本不足，避免断言调整有效。

生成或审核经验、调用模型分析原因、确认草稿修改仍在平台的“流程改进”页面处理。

提炼新流程与改进已有流程都只保存待审草稿。评测须核对当前修订和具体业务结果。涉及写入时逐步核对审批、参数和拒绝分支。审批演练仅使用模拟结果。上线观察中区分审批决定、流程恢复和业务回执。批准或恢复完成均不能单独证明写入成功，结果不明先核对原单，避免重复提交。发布工作流、更新助手引用和发布助手分开由人确认。
