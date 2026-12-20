# AI 改造业务能力与汇报改造记录

> 验证情况：按平台 MCP 工具契约提供操作步骤；能力是否真正同步、接纳与对外开放，始终以 ReachAI 平台实时核验事实为准，文字汇报本身不构成上线证据。

下文“本次用户指定”或“{{projectCode}}”来自当前项目与用户对话；缺少项目编码时先调用 `reachai_projects_list` 核实，不猜测内部标识。

目标项目：`{{projectCode}}`

1. **先看现有边界**：调用 `reachai_retrofit_records`（`projectCode="{{projectCode}}"`）查看项目历次改造方案与已排除的高危边界，必要时查看项目现有能力目录，避免重复声明。可从 `{{reachaiUrl}}/api/ai-assist/skills/reachai-capability-retrofit/latest.zip` 获取 `reachai-capability-retrofit` Skill 参考六种语言的完整声明写法。
2. **在当前对话中确认方案**：扫描当前业务代码仓库，按用户诉求找出合适的业务方法（优先 Service 层）或 HTTP 接口；若用户仅需方案评估，直接用 `reachai_retrofit_record`（`stage="PLANNED"`）把评估方案与排除边界存到平台；若用户要实施改造，在当前对话里列出拟开放能力（标清 `READ` / `WRITE` / `IRREVERSIBLE` 与员工身份要求）请用户确认，**无需让用户去网页打勾**。
3. **本地改造与测试**：按用户确认的范围补充 SDK 能力声明（或整理 OpenAPI 文档），保留原业务系统的事务、登录与行级数据权限；运行编译和相关测试。
4. **汇报 AI 改造记录并实时对账**：调用 `reachai_retrofit_record`（`projectCode="{{projectCode}}"`，`stage="IMPLEMENTED"`），如实汇报 `title`、`objective`、`planSummary`、`capabilities`、`excludedItems`、`changedFiles`、`tests`（以及你的工具名称 `clientTool`，如 `WorkBuddy`、`Codex`、`Claude Code`）。若 SDK 业务服务已用新代码重启在线，可设 `triggerSdkSync=true` 顺带触发签名同步；同一需求补充修改时传入原 `recordCode` 更新同一条记录。
5. **核对对账结果并引导上线**：若返回的实时对账提示读写级别不一致（`hasRiskDowngrade=true`），立即修正代码注解后重同步；无误后告知用户记录编号，引导其前往 ReachAI 项目详情「**AI 改造记录**」核对接纳能力并一键发布给员工 AI 工具。
