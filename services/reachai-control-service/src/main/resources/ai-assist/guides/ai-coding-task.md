# 继续 AI 编程任务

> 验证情况：按平台 MCP 工具契约提供操作步骤；实际项目的配置、权限和执行结果仍需逐项核对。

下文“本次用户指定”或“本次页面交接”的值来自当前任务上下文；这些说明文字不是可直接提交的参数。缺少必要信息时先查询授权目录或向用户确认。

1. 找不到任务编号时先按项目用 `reachai_ai_coding_tasks` 查找。有多个候选时核对任务目标，不能凭最新时间决定。用 `reachai_ai_coding_task_get` 读取详情或检查验收缺口。只查询进度时到此停止。
2. 已领取的任务直接用原连接读取 `reachai_ai_coding_task_context`。仅在首次领取或重新交接时用 `reachai_ai_coding_task_claim`，传入本次页面签发的 `taskId` 和 `claimCode`。领取后重新读取上下文。
3. 通过 `reachai_ai_coding_task_event` 写进度，必要时用 `reachai_ai_coding_task_ask` 提问。先用 `reachai_ai_coding_task_questions` 回读已记录的答案。对仍为 OPEN 的普通问题，用户已在对话明确回答且有权限时，可用 `reachai_ai_coding_question_answer` 提交对应的 `taskId`、`questionId` 和 `answer`。回读答案，遇到冲突先核对。不能用任务回答代替审核、授权或验收。
4. 用 `reachai_ai_coding_task_artifact` 和任务要求的验证工具提交证据，如实说明任务状态。

任务规则：
- 读取或修改仓库前先读取任务 context；下载并打开 requiredBeforeEditing=true 的 requiredResources，遵守 scope、protocolGuide 和 Artifact 契约。不要扫描无关模块。
- READY 时按 context 的事件规则写 STARTED，RUNNING 直接继续。WAITING_USER 先读取问题，存在未回答问题时不要写 STARTED 或 RESUMED，全部回答且已读取后才写 RESUMED。RESULT_APPLIED 不要重新写 STARTED，先核对平台验证缺口。
- 读任务上下文、查事件或问题、写进度、提问、提交成果和验证都会刷新在线状态。长时间构建或测试期间若没有这些请求，仍在工作时每两分钟用 reachai_ai_coding_task_heartbeat 补一次心跳。已有客户端在维护同一任务的心跳时无需重复发送。同一 Artifact 内容重试保持 artifactKey，内容修正按契约使用新的 revision key。
- 换对话后使用原平台连接继续已领取的任务，不要再次使用已消费的领取码。连接失效时请用户重新生成领取码；不要打印、保存或提交领取码和凭据。
- 不安装常驻程序或后台进程；保留已有改动。执行任务要求的测试和浏览器自检，只报告真实证据。停止或暂离本地会话前，若尚未提交最终结果，应调用 reachai_ai_coding_task_event 写入 DISCONNECTED，让平台立即显示「已断开」；ReachAI 不会自动唤醒本地会话，后续可继续用原连接推进。
- 仅当返回 ACCEPTANCE_READY 或 COMPLETED 时提示用户回到 ReachAI 验收；RESULT_APPLIED 表示结果已回传但仍待平台验证，其余状态如实说明。
