# 从当前仓库接入 ReachAI

> 验证情况：按平台 MCP 工具契约提供操作步骤；实际项目的配置、权限和执行结果仍需逐项核对。

下文“本次用户指定”或“本次页面交接”的值来自当前任务上下文；这些说明文字不是可直接提交的参数。缺少必要信息时先查询授权目录或向用户确认。

帮我把当前业务系统接入 ReachAI。

先检查当前仓库，识别业务服务、技术栈和已有 ReachAI 配置。用 reachai_projects_list 查看有权访问的项目，确认仓库与项目的对应关系；无法确定时先问我，不要猜测项目编码。
新项目或 sdkRegistrationStatus 为 PENDING 的项目先读取 reachai_integration_guide 和 reachai_onboarding_resources，获取对应技术栈的接入指南及制品。已有安全配置的有效令牌时，使用该令牌完成 SDK 首次注册。需要签发时，用 reachai_onboarding_enrollment_request 传确认的项目编码，可附项目名称、业务后端地址和 SDK 技术栈。等我在「待办与审核」批准后调用 reachai_onboarding_enrollment_execute。签发后项目会保存在「项目管理」，状态为「待接入」。重新签发会使原令牌失效。通过受保护的环境配置提供返回的令牌，然后启动业务服务完成首次注册。不要把令牌写入仓库、日志、任务报告或聊天。
首次注册成功后，调用 reachai_project_onboarding_start，传入确认的 projectCode、sdkLanguage 和所用 executorProvider，按返回结果创建或继续任务。已接入项目可直接调用。Codex、Cursor、Trae、Claude Code 分别填写 CODEX、CURSOR、TRAE、CLAUDE_CODE，其他 MCP 编码工具填写 OTHER。返回 projectAgentProvisioning 时，如状态不是 READY，向我说明项目页面助手的待处理情况；UNKNOWN 时先检查状态，不自动重试。
领取任务后先调用 reachai_onboarding_checkpoint 检查平台是否已保存进度检查点与模块选择（新开对话续接时直接从断点继续，不要重扫已完成的模块）；用 reachai_ai_coding_task_context 读取上下文，按其中的必读资源和要求完成服务底座与全局 Page Bridge 宿主连接。
服务连接与在线心跳验证通过后不要直接停下：继续扫描前后端业务模块（自动跳过登录鉴权、菜单字典、高危管理等系统接口），调用 reachai_onboarding_checkpoint_report（stage="SELECTING_MODULES"）将候选业务模块清单汇报到平台，在对话中列出模块请我确认（同时调用 reachai_onboarding_await_decision 支持我在 ReachAI 页面上直接点选卡片确认）。确认模块范围后，按模块一鼓作气分批补齐前端标准 Page Bridge 操作与后端 @ReachCapability 注解并实时汇报进度（仅在遇到拿不准是否该开放的敏感写接口时暂停询问），全部模块自检与 SDK 同步通过后设为 stage="READY_TO_OPEN"，引导我回 ReachAI 项目接入工作台点击「确认并开放使用」。
