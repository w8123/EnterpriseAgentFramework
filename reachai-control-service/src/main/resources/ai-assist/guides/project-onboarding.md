# 从当前仓库接入 ReachAI

> 验证情况：按平台 MCP 工具契约提供操作步骤；实际项目的配置、权限和执行结果仍需逐项核对。

下文“本次用户指定”或“本次页面交接”的值来自当前任务上下文；这些说明文字不是可直接提交的参数。缺少必要信息时先查询授权目录或向用户确认。

帮我把当前业务系统接入 ReachAI。

先检查当前仓库，识别业务服务、技术栈和已有 ReachAI 配置。用 reachai_projects_list 查看有权访问的项目，确认仓库与项目的对应关系；无法确定时先问我，不要猜测项目编码。
新项目或 sdkRegistrationStatus 为 PENDING 的项目先读取 reachai_integration_guide 和 reachai_onboarding_resources，获取对应技术栈的接入指南及制品。已有安全配置的有效令牌时，使用该令牌完成 SDK 首次注册。需要签发时，用 reachai_onboarding_enrollment_request 传确认的项目编码，可附项目名称、业务后端地址和 SDK 技术栈。等我在「待办与审核」批准后调用 reachai_onboarding_enrollment_execute。签发后项目会保存在「项目管理」，状态为「待接入」。重新签发会使原令牌失效。通过受保护的环境配置提供返回的令牌，然后启动业务服务完成首次注册。不要把令牌写入仓库、日志、任务报告或聊天。
首次注册成功后，调用 reachai_project_onboarding_start，传入确认的 projectCode、sdkLanguage 和所用 executorProvider，按返回结果创建或继续任务。已接入项目可直接调用。Codex、Cursor、Trae、Claude Code 分别填写 CODEX、CURSOR、TRAE、CLAUDE_CODE，其他 MCP 编码工具填写 OTHER。返回 projectAgentProvisioning 时，如状态不是 READY，向我说明项目页面助手的待处理情况；UNKNOWN 时先检查状态，不自动重试。
领取任务后用 reachai_ai_coding_task_context 读取上下文，按其中的必读资源和要求实施；用任务工具回报真实进度、问题和结果，按上下文执行平台校验。请在真实环境可用时验证业务登录、调用及页面对话，告诉我进度和需要我在项目接入工作台验收的事项。
