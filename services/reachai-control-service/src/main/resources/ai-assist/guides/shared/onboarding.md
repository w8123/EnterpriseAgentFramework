## 注册和续接

1. 新项目或 `sdkRegistrationStatus=PENDING` 时，用 `reachai_guide` 和 `reachai_onboarding_resources` 获取相应 SDK 指引与制品。复用受保护的有效凭据。确需签发时通过 `reachai_onboarding_enrollment_request` 申请本人审核，重签会使原令牌失效。按平台审批规则查原申请，获批后由原连接执行 `reachai_onboarding_enrollment_execute`。一次性令牌只传入业务服务的受保护环境，不写入仓库、聊天、日志或报告。启动服务，核实已注册后继续。
2. 已注册项目用 `reachai_project_onboarding_start` 创建或续接基础接入任务，传 `projectCode`、实际 `sdkLanguage` 和工具契约内的 `executorProvider`，未列出的客户端用 `OTHER`。新任务默认 `embedChat=false`。明确要求嵌入对话框时传布尔值 `embedChat=true`，单独核对 `projectAgentProvisioning`，结果未知先查状态。首次嵌入仅初始化未授权业务工具的助手，已发布的配置保持不变，已有草稿不自动发布。业务工具由有权人员后续单独授权。续接时沿用任务创建时的范围，其他连接已占用时按平台提示处理。
3. 在原连接用返回的 `taskId` 读 `reachai_ai_coding_task_context`，核对目标、必读资源和 `task.executionStatus`。任务为 `READY` 且确实开始工作时，调用 `reachai_ai_coding_task_event` 传 `taskId`、唯一的 `clientEventId`、`eventType="STARTED"` 和真实中文 `message`。再读 `reachai_ai_coding_task_context` 确认 `RUNNING`。运行中不重复发送 `STARTED`。结果不明先回读，其他状态按 `ai-coding-task` 指南处理。
4. 任务记录是本次系统接入的唯一进度来源。核对 SDK 安装、项目注册、受保护的凭据存储、服务心跳与业务身份。新项目按语言指引禁用启动自动同步或使用基础挂载方式。保留已有项目的配置和声明，不发空清单，不触发业务同步。只在用户选择嵌入时接通换票、对话框和所需的全局 Page Bridge，核对退出和身份隔离。具体页面动作留给业务资源接入。

## 验收基础连接

- 按任务返回的报告契约提交项目识别、后端 SDK、网关、嵌入换票和验证结果。未选择嵌入时，将 `EMBED_TOKEN` 报告为 `SKIPPED`。未执行的测试不可填写成功，禁止虚报。
- 运行改动相关的测试，核实实际项目注册与服务心跳。按任务指引验证 `CODE_READY`、`RUNTIME_READY`。若选择嵌入，还要用授权业务账号在真实页面验证换票、会话和消息，核对任务窗口内的 `E2E_READY` 和浏览器结果。缺少授权时列明缺口。仅提交报告不代表平台验证或用户验收通过。
- 没有任何业务资源也可以完成基础接入。不要在此步骤扫描业务模块、声明方法、登记页面、提取语义或发布。用户另行明确要求接入业务资源时，按 `business-resources` 指南独立推进并分别报告，无需重复注册或再次发起基础任务。
