# 管理自动化任务与定时运行

1. 用 `reachai_automations_list` 找到目标。用 `reachai_automation_get` 核对执行授权人和员工账号要求、触发条件、执行目标与修订，用 `reachai_automation_readiness` 查看就绪条件。排查漏跑或重复运行时再查 `reachai_automation_occurrences`。
2. 暂停会立即生效。仅在用户要求暂停时，用刚读取的修订调用 `reachai_automation_pause`。新建、修改、恢复或归档通过 `reachai_automation_request_change` 申请审核，修改时提交合并后的完整配置。
3. `reachai_automation_run_now` 按生效版本的授权和身份策略真实运行一次。仅在用户明确要求执行且目标和影响已核对时使用。提交后按运行记录报告状态，不能把接收请求当成运行成功。结果不明时先查记录。
4. 编辑有草稿的计划时，先核对草稿内容并带上 draftVersionId。activate=false 保存草稿，保留当前调度。更换授权人或配置 Webhook 请在自动化中心操作。
5. 只有 retryAllowed 为 true 的失败记录才可按原输入、原版本重试。REVIEW 表示结果不明，先核对实际业务回执并在自动化中心记录依据。不得通过立即运行或重发事件绕过核对。
