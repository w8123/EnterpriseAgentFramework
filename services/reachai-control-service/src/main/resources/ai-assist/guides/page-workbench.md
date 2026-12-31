# 业务页面与动作登记指南

页面与动作的 `lastVerifiedAt` 仅表示最近登记或同步。按动作 ID 查看 `actionVerifications` 的浏览器执行回执，未返回回执时不得宣称验证成功。审核状态由 `actionReviewStatuses` 独立给出。

> 验证情况：按平台 MCP 工具契约提供操作步骤；实际项目的配置、权限和执行结果仍需逐项核对。

## 查看页面与动作引用

1. 调用 `reachai_page_workbench_read`（`projectCode="{{projectCode}}"`，`view="PAGES"`）查看目录，取目标页面的正整数 `id` 作为 `pageId`。查看单页动作、资源与契约时传 `view="PAGE"` 和 `pageId`。查看该页接入诊断时传 `view="PAGE_READINESS"` 和同一个 `pageId`。两种单页查询都必须传 `pageId`，不能用 `pageKey` 代替。
2. 需要确认某个页面动作被哪些草稿或已发布 Workflow 节点引用时，调用 `reachai_page_workbench_read`（`view="ACTION_REFERENCES"`，传入 `pageKey` 与 `actionKey`）。
3. 核对页面动作审核时，用 `reachai_page_action_effect_review_get` 传入 `projectCode`、`pageKey`、`actionKey`。无有效审核时，`data.decision.reviewPath` 定位到业务资源管理的对应页面与动作。接入时把同批支持集中审核的只读查询一起交给发布负责人在业务资源管理的接入批次中核对，其余按影响范围逐项处理。按 `resume` 回读，核对有效审核的契约摘要和实施版本，不能以打开链接或用户口述代替审核。

## 手动登记页面与动作

仅当用户指定手动登记时执行。业务前端已有 SDK 声明时在原仓库修改并同步。手动声明不能代替 SDK 上报、效果审核或真实验证。

1. 用 `reachai_read` 调用 `reachai_project_business_resources_get` 获取当前项目的 `projectId` 与正式模块。再调用 `reachai_page_workbench_read`，按 `view=PAGES` 核对页面键，已有页面用 `view=PAGE` 和 `pageId` 回读动作、来源和契约。
2. 经用户授权后，用 `reachai_write_draft` 调用 `reachai_page_workbench_page_create`，传 `projectCode`、`projectId`、`pageKey` 和 `name`。登记立即生效。新增时省略 `expectedPageId`，可用 `primaryModuleKey` 同时指定正式归属。同键已存在则停止并核对，不能改成编辑后自动重试。`moduleKey` 和 `moduleName` 仅提供来源线索。
3. 编辑或增补时传 `expectedPageId`，值为刚读取的页面 `id`。只有手动页能修改页面字段，其他来源只允许补充手动动作。`actions` 中每项提供明确的 `actionKey`、标题、风险、确认要求及完整契约。保留未列出的动作，不能覆盖其他来源的同键动作。已有页面改归属按 `business-resources` 指南操作。
4. 回读页面及正式归属。结果未知时先对账，不重复提交。契约变化后请在页面管理重新审核效果。
