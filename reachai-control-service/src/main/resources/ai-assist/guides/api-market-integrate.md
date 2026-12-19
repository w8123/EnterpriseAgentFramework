# 从 API 市场接入外部接口

1. 用 `reachai_api_market_entries` 查找候选，用 `reachai_api_market_entry` 核对接口、版本与操作范围。用 `reachai_api_market_integrations` 查看目标项目现有接入。
2. 确认目标项目、版本和操作后，才用 `reachai_api_market_select` 保存选择。若结果不明，重新读取项目接入列表，不要重复提交。
3. 说明已选定的操作和仍需配置的运行凭据。配置记录不能证明 Workflow 已能成功调用外部服务。不要要求用户把凭据粘贴到对话。
