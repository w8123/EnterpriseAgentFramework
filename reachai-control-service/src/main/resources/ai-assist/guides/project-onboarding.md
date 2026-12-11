# 从当前仓库接入 ReachAI

> 验证情况：按平台 MCP 工具契约提供操作步骤；实际项目的配置、权限和执行结果仍需逐项核对。

下文“本次用户指定”或“本次页面交接”的值来自当前任务上下文；这些说明文字不是可直接提交的参数。缺少必要信息时先查询授权目录或向用户确认。

帮我把当前业务系统接入 ReachAI。

先检查当前仓库，识别业务服务、技术栈和已有 ReachAI 配置。用 reachai_projects_list 查看有权访问的项目，确认仓库与项目的对应关系；无法确定时先问我，不要猜测项目编码。
新项目或 sdkRegistrationStatus 为 PENDING 的项目先读取 reachai_integration_guide 和 reachai_onboarding_resources，获取对应技术栈的接入指南及制品。已有安全配置的有效令牌时，使用该令牌完成 SDK 首次注册。需要签发时，用 reachai_onboarding_enrollment_request 传确认的项目编码，可附项目名称、业务后端地址和 SDK 技术栈。等我在「待办与审核」批准后调用 reachai_onboarding_enrollment_execute。签发后项目会保存在「项目管理」，状态为「待接入」。重新签发会使原令牌失效。通过受保护的环境配置提供返回的令牌，然后启动业务服务完成首次注册。不要把令牌写入仓库、日志、任务报告或聊天。
首次注册成功后，调用 reachai_project_onboarding_start，传入确认的 projectCode、sdkLanguage 和所用 executorProvider，按返回结果创建或继续任务。已接入项目可直接调用。Codex、Cursor、Trae、Claude Code 分别填写 CODEX、CURSOR、TRAE、CLAUDE_CODE，其他 MCP 编码工具填写 OTHER。返回 projectAgentProvisioning 时，如状态不是 READY，向我说明项目页面助手的待处理情况；UNKNOWN 时先检查状态，不自动重试。
领取任务后先调用 reachai_onboarding_checkpoint 检查平台是否已保存进度检查点与模块选择（新开对话续接时直接从断点继续，不要重扫已完成的模块）；用 reachai_ai_coding_task_context 读取上下文，按其中的必读资源和要求完成服务底座与全局 Page Bridge 宿主连接。
服务连接与在线心跳验证通过后不要直接停下：继续静态扫描前后端全部业务模块、页面路由与后端接口清单（自动跳过登录鉴权、菜单字典、高危管理等系统接口），调用 reachai_onboarding_checkpoint_report（stage="SELECTING_MODULES"）将完整模块清单汇报到平台，并在对话中列出供我确认（同时调用 reachai_onboarding_await_decision 支持我在 ReachAI 页面上直接点选卡片确认）。
- **大小项目分批策略**：若候选核心模块 ≤ 6 个、业务页面 ≤ 15 张且后端业务接口 ≤ 30 个（小项目），默认全选并建议一次完成全量接入；若任一维度超过阈值（大项目），全量扫描建档照常上报，但仅默认预选 2~3 个高频/只读优先的核心试点模块（尽量控制在约 10 页 / 20 接口以内），其余未勾选模块仅保留扫描清单（页面在平台展示为「该页面未接入」），**严禁为未勾选模块生成任何后端注解或前端页面桥代码**。
- **后端注解约定与增量接入**：确认模块范围后，仅对已勾选（或增量新增的 `status=QUEUED`）模块补齐前端标准 Page Bridge 操作与后端 `@ReachCapability` 独立外观类（现阶段统一采用 `@ReachCapability` 注解模式；增量扩模块时不要改动已 `OPENED` 的模块，也不要改动未勾选的仅扫描模块），遇到拿不准的敏感写接口暂停询问；全部自检与 SDK 同步通过后设为 stage="READY_TO_OPEN"，引导我回 ReachAI 项目接入工作台点击「确认并开放使用」（大项目开放后可随时点击「继续接入剩余模块」分批续接）。

> 补充提醒：
> - 若当前平台 MCP 为 8 工具 Facade 模式，本指引中的工具名均通过对应指南/读写/编排/试跑/发布/任务门面工具传入 `action` 参数调用。
> - 项目确认开放并发布员工 MCP 后，由于调用权限（Tool ACL）默认拒绝未配置角色，请同步提醒管理员在「管理人员工作台 -> 员工与权限 -> 调用权限」为对应业务角色（如普通员工/业务用户角色）添加允许规则，否则真实用户对话调用业务能力会命中 `TOOL_ACL_DENIED`。
