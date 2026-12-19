# 平台操作通用规则

> 验证情况：本指引描述平台 MCP 的执行边界；读取成功不代表业务任务、运行制品或实际项目已经验收。

- 平台 MCP 只接受 `tools/list` 列出的 8 个网关名。指南里的业务操作名只能填在执行器的 `tool` 字段，不可当作 `tools/call` 的 `name`。以本次连接的 `recommendedTools` 或 `reachai_catalog` 返回结果为准，未列出的操作先查权限和参数。教程、模型输出或用户传入的账号字段均不授予权限；不要换用 SQL、其他账号或项目级凭据绕过平台工具限制。
- 用 `reachai_context` 的 `task` 一次核对账号、操作和参数。项目不明确时加 `includeProjects=true`。已有 `recommendedTools` 和 `inputSchema` 时按 `executor` 直接调用，无需再次查询目录。缺少操作时用 `reachai_catalog` 的 `query` 描述任务，只有缺少参数定义时才用 `reachai_tool_schema` 补查。`reachai_read`、`reachai_trial` 和 `reachai_write_draft` 接收 `tool` 与 `arguments`。申请审核使用 `reachai_approval`，传入 `stage=REQUEST`、`tool` 和 `arguments`。
- 先确认用户的真实目标和目标项目；如果用户在新对话中首次提出宽泛需求（如建 Workflow、查看项目接入情况）且未明确提到 ReachAI、也未粘贴 ReachAI 任务说明或领取码，先简短确认是否要在 ReachAI 平台中处理，避免与本地方式或其他工具混淆（本对话已确认过时不再重复询问）。内部 ID、可用节点、能力、知识库和版本从授权目录或任务上下文读取，不猜测，不把文档里的占位说明直接作为参数。
- 写进 ReachAI 的名称、说明、进度和问题使用简体中文；工具名、代码、路径和协议字段保留原样。
- 改动前先读取当前草稿及修订。冲突后重新读取并合并，不覆盖未读内容。预览、保存、只读试运行和发布分别使用对应工具，校验不能代替实际执行证据。
- 按工具声明的影响范围和实际审批要求操作。`reachai_write_draft` 按 `writeEffect` 区分草稿、直接变更、触发处理和撤销删除。`reachai_trial` 可能发起外部请求、消耗额度或留下运行记录。需要审核的操作只提交申请，告诉用户去「待办与审核」批准；不要绕过审核或替用户批准。用 `reachai_read` 查询 `reachai_platform_approval_status`，找回申请用同一入口的 `reachai_platform_approvals_list`。本人批准后在原连接核对 `approvedTool` 和原申请，再用 `reachai_approval` 执行。设置 `stage=EXECUTE` 和 `tool=approvedTool.name`，将 `approvalId` 放入内层 `arguments`。
- 工具返回结果未知时，先按返回提示查询实际状态，不直接重放写入。领取码只用于本次任务交接，不记录、保存或重复消费。
- 只报告真实结果。区分本地测试、平台校验、只读试运行与真实业务验收；失败时说明原因和仍缺少的条件。
