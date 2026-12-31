# AI 改造业务能力与汇报改造记录

> 验证情况：按平台 MCP 工具契约提供操作步骤；能力是否真正同步、接纳与对外开放，始终以 ReachAI 平台实时核验事实为准，文字汇报本身不构成上线证据。

下文“本次用户指定”或“{{projectCode}}”来自当前项目与用户对话；缺少项目编码时先调用 `reachai_projects_list` 核实，不猜测内部标识。

目标项目：`{{projectCode}}`

1. **先看现有边界**：调用 `reachai_retrofit_records`（`projectCode="{{projectCode}}"`）查看项目历次改造方案与已排除的高危边界，必要时查看项目现有能力目录，避免重复声明。可从 `{{reachaiUrl}}/api/ai-assist/skills/reachai-capability-retrofit/latest.zip` 获取 `reachai-capability-retrofit` Skill 参考六种语言的完整声明写法。
2. **在当前对话中确认方案**：扫描当前业务代码仓库，按用户诉求找出合适的业务方法（优先 Service 层）或 HTTP 接口；若用户仅需方案评估，直接用 `reachai_retrofit_record`（`stage="PLANNED"`）把评估方案与排除边界存到平台；若用户要实施改造，在当前对话里列出拟开放能力（标清 `READ` / `WRITE` / `IRREVERSIBLE` 与员工身份要求）请用户确认，**无需让用户去网页打勾**。
3. **本地改造与测试**：按用户确认的范围补充 SDK 能力声明（或整理 OpenAPI 文档），保留原业务系统的事务、登录与行级数据权限；运行编译和相关测试。
   对新增或变更的能力，按 `business-semantics` 指南在本地核对前后端源码、PRD 和补充说明。接纳后用 `reachai_project_semantics_upsert` 增量上传有依据的用法、对象视角和只读指标字段并回读。契约变化时一并复核卡片的对象与指标绑定，明确标出失效用法、尚未接纳的契约和证据缺口。
4. **汇报 AI 改造记录并实时对账**：调用 `reachai_retrofit_record`（`projectCode="{{projectCode}}"`，`stage="IMPLEMENTED"`），如实汇报 `title`、`objective`、`planSummary`、`capabilities`、`excludedItems`、`relatedAssets`（若涉及前端页面或 PageBridge 动作，按 `kind="EMBED_PAGE", key="<pageKey>"` 及 `kind="PAGE_ACTION", key="<pageKey>:<actionKey>"` 登记以便平台实时对账）、`changedFiles`、`tests`（以及你的工具名称 `clientTool`，如 `WorkBuddy`、`Codex`、`Claude Code`）。若 SDK 业务服务已用新代码重启在线，可设 `triggerSdkSync=true` 顺带触发签名同步；同一需求补充修改时传入原 `recordCode` 更新同一条记录。
5. **核对对账结果与授权边界**。若读写级别不一致（`hasRiskDowngrade=true`），先核对副作用与契约，修正后再同步。告知用户记录编号和未完成项。需要接纳方法时用 `reachai_guide` 读取 `capability-review`。明确要求开放员工 MCP 时，按 `mcp-publication` 核对范围并申请发布。用户也可以在项目详情的「AI 改造记录」查看进度。
