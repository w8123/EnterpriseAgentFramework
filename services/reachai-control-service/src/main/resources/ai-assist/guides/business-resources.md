# 接入与管理项目业务资源

> 验证情况按平台目录和工作台操作契约说明。当前账号能操作的项目、资源版本与实际结果须在线核对。

在仓库中确认目标项目「{{projectCode}}」。用 `reachai_catalog` 或 `reachai_tool_schema` 确认授权和字段。以下操作名称填入网关的 `tool`，项目编码与其他参数放在 `arguments` 中。

## 先读当前目录

通过 `reachai_read` 调用 `reachai_project_business_resources_get`，传 `projectCode`。返回项目开放摘要 `release`、正式模块 `modules` 与资源 `resources`（每项含供给侧三态 `stage`：`PENDING` 待处理、`CLOSED` 未开放、`OPEN` 已开放、`RESTRICTED` 不可开放，以及 `stageLabel`）。省略 `moduleKey` 查询全部，传 `moduleKey="~unassigned"` 查询无主归属的资源（包括已有跨模块引用的项）。传正式模块键时匹配主归属或跨模块引用，只核对归属时再检查 `primaryModuleKey`。`~unassigned` 仅供查询，不能用作实际模块键。可按 `subjectType`（`PAGE`、`BUSINESS_METHOD`、`HTTP_API`）与 `stage`（`PENDING`、`CLOSED`、`OPEN`、`RESTRICTED`）筛选，用 `keyword` 搜索名称或完整标识。`page` 从 1 开始，`pageSize` 默认 20、最多 100。`hasMore` 为真时继续翻页。检查点候选模块、旧分类和语义板块无法代替正式模块标识。

所有项目只维护正式业务模块。文档标签、源码中的类名和 `businessGroups` 只提供归类线索。

手动新增页面时可同时传 `primaryModuleKey`。编辑已有页面或补充手动动作需传 `expectedPageId`，请先用 `reachai_guide` 读取 `page-workbench` 主题。已有页面改归属仍使用下方的统一归属操作。

## 核对归类建议

有维护权限时，所有项目均可返回当前页的 `moduleSuggestions`。用资源类型与 ID 配对，查看 `groups` 的依据及 `unresolvedItems` 中缺少依据的项。只读任务请在源码中核对路由、声明和实际用途，列出建议与冲突。技术类名、同名术语和跨模块调用不能单独确定主归属。建议批量确认仅在管理端由人完成，不自动执行创建、写入或重新开放。

## 只提交用户授权的变化

以下操作使用 `reachai_write_draft`，**写入立即生效**。没有维护权限时只给出建议。接入开放完成后先回读已对齐的归属，遇到人工调整或多处匹配时先请项目维护人核对。

- `reachai_project_business_module_create` 接收 `projectCode`、`name` 和可选的 `description`。同一业务边界已有模块时复用它。
- `reachai_project_business_module_update` 接收 `projectCode`、`moduleKey`、`expectedRevision`、`name` 和 `description`。从当前模块取 `revision`。只改名时保留说明，原说明为空时传空字符串。
- `reachai_project_business_resources_assign` 接收 `projectCode` 和 `items`。每项从目录原样取 `subjectType`、`subjectId`，用资源的 `revision` 填 `expectedRevision`，并给出完整的 `primaryModuleKey` 和 `referenceModuleKeys`。后者为跨模块引用数组，不能重复或含主模块。页面和能力分别提交，每批 1 到 100 项。仅在用户明确要求清除时将主归属设为 null 或引用设为空数组。

提交后重新读取归属和版本。遇到冲突、超时或 UNKNOWN 先回读并对比，不要盲目重试。模块归档由人在平台确认。新 Agent 的整组选择只接受 `project-module:<moduleKey>`，使用主归属，详细约束见 `agent-config`。跨模块引用不授权，模块归属调整不替代动作效果审核、Agent 发布或真实验证。

## 在业务资源管理中批量接入

仅在用户明确委托批量接入业务资源时使用下列步骤。只读分析、单页登记、语义维护和归属调整无需发起批次。复用已有项目、已接入的资源和历史决定，不重复创建项目或发起基础接入任务。只有本批涉及 SDK 或页面桥时才核对相应基础条件，缺失时说明需要补齐的部分。

通过 `reachai_onboarding_resources` 获取并校验当前 `reachai-onboarding` 包，阅读其中的 `references/business-resource-onboarding.md`，按本批约定准备清单、实施和验证。无需重复运行系统接入步骤。

用 `reachai_onboarding_checkpoint` 先读当前批次。后续用 `reachai_write_draft` 调用 `reachai_onboarding_checkpoint_report`，传 `projectCode` 和当前 `revision` 对应的 `expectedRevision`，首次尚无记录时用 0。检查点是本批进度的唯一来源。需要初始准备时上报 `CONNECTING`，按实际进度和心跳更新，禁止回退已确认的阶段或替用户上报 `OPENED`。已有批次须从保存的范围、审核状态和缺口续接。仅上报结构化结果与必要证据，禁止上传源码、凭据和业务记录。

### 在对话或业务资源管理中选择接入范围

- 首次盘点前后端业务模块、页面和接口，排除登录、菜单字典、物理删除等系统或高危操作。用 `stage="SELECTING_MODULES"` 上报全部候选。平台推荐和预选仅供参考，优先展示已选范围与新发现的差异。
- 开发者在本次任务已明确范围且与本批候选一致时直接沿用。尚未决定时在对话中给出多选或简短选项，也可在业务资源管理中处理。等待用户决定用 `reachai_onboarding_await_decision` 短等，`decisionReady=true` 后按实际决定继续，不要求用户回来报信。
- 对话选择先回读检查点。已在业务资源管理中确认就直接接续。仍在 `SELECTING_MODULES` 时，通过 `reachai_write_draft` 调用 `reachai_onboarding_modules_select`，传 `projectCode`、本批全部已选 `moduleKey` 组成的 `selectedModuleKeys`、检查点 `revision` 对应的 `expectedRevision`。提交即开始改造。仅在用户明确要求增量接入时从 `OPENED` 提交新增模块，保留既有发布。
- 回读 `selectionConfirmed`、`selectionSource`、`modules[].selected` 和当前阶段。冲突或结果未知先回读，禁止覆盖另一端的决定。候选或范围改变只问差异。未确认前不按预选值实施，不生成未选模块的代码。

### 改造和验收

1. 仅在确认后按 `RETROFITTING` 分批处理。按来源复用或补齐声明，核对已有方法、HTTP API 和页面，避免重复登记。需要 SDK 方法时按对应语言的指南声明。逐页接入适用的 Page Bridge 动作，保留筛选、排序、分页、明细和受控写入。按真实来源列出 `modules[].operations`，核对 `coverage.items` 并补齐缺口或说明排除原因。按 `page-workbench` 指南验证真实页面的动作、参数、实现版本和回执。HTTP API 的接纳和发布单独核对。
   接入时读取 `reachai_guide` 的 `business-semantics` 指南。由你在开发者本地分析前后端源码、可用的 PRD 和补充提示，提取业务名称、术语、码值、页面和真实的参数组合。一个接口的多种用法放在同一张卡的 `usages` 中。开发者负责业务口径，证据冲突时记录分歧，不猜测。
   核实报表的统计对象、指标、视角、单位和时间口径，在 `glossary`、`objects[].perspectives`、只读卡片 `fieldSemantics` 中登记。有明确依据才能用 `targetTermKey` 关联目标。接纳后按指南增量上传并回读。
2. 敏感写接口待裁决时汇报 `AWAITING_RISK_CONFIRM`，`pendingRiskItems` 只报 `PENDING`。由有权人员在业务资源管理中处理，短等或回读实际决定。聊天回复不能代替审核。继续处理不依赖该决定的工作。
3. 本批明确需要同步 SDK 声明时，先保留同来源完整清单，不能用空清单或局部清单覆盖其他方法。Python 若以 `onboarding=True` 挂载，先声明所选方法并以正常模式重启。核对实际来源、变更范围和授权，编译自检后，在「业务资源管理 → 业务能力」同步 SDK，或通过 `reachai_write_draft` 调用 `reachai_business_system_sdk_sync_scan`，传平台返回的 `projectId`。结果不明时先回读，不重复触发。通过 `reachai_capability_changes` 核对待审变更和影响，需采纳时按项走 `reachai_capability_change_request_review`。审核方法契约不会办理业务。
   同项目同次同步的多项新增业务方法 `APPLY` 申请，按 `capability-review` 指南用 `reachai_platform_approval_group` 集中核对。向本人展示同一 `decision.reviewPath`，按 `items[]` 分别核对决定，只执行已批准项，不为分组重新申请。
   能力接纳后先读 `reachai_project_semantics_get`，用 `displayInventory=true` 单独核对展示项。按 `business-semantics` 从所选模块的页面追溯到准确字段并回查旧接口。通过 `reachai_write_draft` 的 `reachai_project_semantics_upsert` 先以 `expectedRevision` 和 `preview=true` 预览，核对后增量上传并回读。举例，已核实的用法可以是 `{"key":"open","title":"待处理订单","fixedArgs":{"status":0},"requiredArgs":["month"],"evidence":[{"path":"src/orders.ts","symbol":"listOpen"}]}`。仅提交当前项目有依据的值。后续新增或变更的能力同样处理。
4. 覆盖核对就绪后汇报 `READY_TO_OPEN`，列明本批开放范围、提交策略、语义回读结果、缺口和待审核的页面动作。由有权人员在业务资源管理中「核对并发布」。回读 `OPENED`，按上方目录核对正式模块和人工调整。后续日常改造按 `capability-retrofit` 汇报。
5. 分别核对员工 MCP 发布、页面助手内部授权及版本、角色权限、页面动作审核和真实结果。按 `tool-acl` 指南用 `reachai_tool_acl_explain` 核对角色。需要改权限时先说明受影响的入口和覆盖规则，经用户授权后，同项目同角色可用 `reachai_tool_acl_request_batch_grant` 申请集中审核。按平台审批规则执行后复查权限和未授权角色。
