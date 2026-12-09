# 接入业务系统（项目接入工作台）

> 验证情况：按平台 MCP 工具契约提供操作步骤；实际项目的配置、权限和执行结果仍需逐项核对。

下文“本次用户指定”或“本次页面交接”的值来自当前任务上下文；这些说明文字不是可直接提交的参数。缺少必要信息时先查询授权目录或向用户确认。

帮我在当前业务系统代码仓库接入 ReachAI 项目「{{projectCode}}」。

1. 检查仓库的业务服务、技术栈和现有 ReachAI 配置，确认当前仓库对应项目「{{projectCode}}」。如果项目或技术栈有歧义，先问我。
2. 用 reachai_projects_list 检查项目与访问权限。找不到时先让我核对项目编码和授权。新项目或 sdkRegistrationStatus 为 PENDING 的项目，先读取 reachai_integration_guide 和 reachai_onboarding_resources 获取教程与制品。需要签发令牌时，通过 reachai_onboarding_enrollment_request 申请本人审核，再用 reachai_onboarding_enrollment_execute 执行已批准的申请。签发会保存待接入项目，重新签发会使原令牌失效。将有效令牌提供给业务服务的受保护环境，启动服务完成首次注册。令牌不写入仓库、日志、任务报告或聊天。
3. 完成首次注册后调用 reachai_project_onboarding_start，projectCode="{{projectCode}}"，sdkLanguage 填写识别出的 java、csharp、python、node、go 或 php。Codex、Cursor、Trae、Claude Code 的 executorProvider 分别填 CODEX、CURSOR、TRAE、CLAUDE_CODE，其他 MCP 编程工具填 OTHER。按返回结果创建或续接任务；任务被其他连接占用、等待验收或返回错误时，如实说明并按提示处理。返回 projectAgentProvisioning 时，如状态不是 READY，说明项目页面助手的待处理情况；UNKNOWN 时先检查状态，不自动重试。
4. 任务已绑定当前连接时，用返回的任务编号调用 reachai_ai_coding_task_context，先读取所有 requiredBeforeEditing=true 的资源。READY/RUNNING 时按上下文用 reachai_ai_coding_task_event 写 STARTED；WAITING_USER 时先用 reachai_ai_coding_task_questions 查看问题和回答，未全部回答时不要写 STARTED 或 RESUMED。
5. 使用 reachai_ai_coding_task_event、reachai_ai_coding_task_ask 和 reachai_ai_coding_task_heartbeat 回报真实进度、提问并保持长时间任务在线。超过两分钟的构建或测试前后调用 heartbeat。完成后用 reachai_ai_coding_task_artifact 提交报告，需要平台校验时按上下文调用 reachai_ai_coding_task_verify。
6. 服务底座与全局 Page Bridge 宿主在线验证通过后不要直接结束：先调用 reachai_onboarding_checkpoint 读取平台已保存的检查点（断线续接时从断点继续）；尚未盘点模块时继续扫描前后端业务模块（自动跳过登录鉴权、菜单字典与物理删除等底层系统接口），用 reachai_onboarding_checkpoint_report（stage="SELECTING_MODULES"）汇报候选模块清单，并在对话中请我确认范围，同时调用 reachai_onboarding_await_decision 支持我在 ReachAI 页面卡片上直接勾选确认。
7. 模块范围确认后，按模块分批一鼓作气补齐前端标准 Page Bridge 操作（列表页 setFilters/search/readTable、表单页 readForm/fillDraft/submitForm）与后端 @ReachCapability 注解，用 reachai_onboarding_checkpoint_report 实时同步模块进度；常规只读与单据模块不中途打扰，仅遇到拿不准是否该开放的敏感写接口时设为 stage="AWAITING_RISK_CONFIRM" 询问。全部所选模块编译自检与 SDK 同步通过后设为 stage="READY_TO_OPEN"，说明真实测试结果并通知我回到项目接入工作台点击「确认并开放使用」。
