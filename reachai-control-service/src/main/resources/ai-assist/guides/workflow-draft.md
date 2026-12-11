# 用一句话建一个 Workflow

> 验证情况：按平台 MCP 工具契约提供操作步骤；实际项目的配置、权限和执行结果仍需逐项核对。

下文“本次用户指定”或“本次页面交接”的值来自当前任务上下文；这些说明文字不是可直接提交的参数。缺少必要信息时先查询授权目录或向用户确认。

帮我在 ReachAI 里做一个 Workflow（项目：{{projectCode}}；已有 Workflow：本次用户指定的已有 Workflow）。我要它做的事：本次用户的真实需求

1. 有已有 Workflow 就先 reachai_workflow_working_copy 读工作副本；没有就 reachai_workflow_create_draft 新建（先用 reachai_workflows_search 确认没有同名）。
2. 用 reachai_workflow_node_types、reachai_business_methods_list 和 reachai_models_list（优先选真实可用的已启用 LLM，勿选 Mock/Test 模型）选节点、能力和模型。
3. 每次改动先 reachai_workflow_preview_patch 预览，再 reachai_workflow_save_patch 保存（用刚读到的 revision）。
4. reachai_workflow_validate_release 校验通过后，用 reachai_workflow_trial_read_only 只读试运行一次。
5. 把流程图用文字讲给我听，我同意后再 reachai_workflow_request_publish 申请发布。

## GraphSpec v2 最小参考（常用节点与变量）

- **入口节点（`START`）**：用 `inputSchema` 声明流程入参，在下游节点通过双花括号引用 `params.字段名`（不要写成 `start.字段名`）。
- **能力调用节点（`TOOL_CALL`）**：指定 `toolName`（取自 `reachai_business_methods_list` 返回的 `invocationName` / `keySlug`）与 `arguments`，上游输出可在下游通过双花括号引用 `nodeOutput.节点ID` 或 `lastOutput`。
- **模型节点（`LLM_CALL`）**：指定 `modelInstanceId`（来自 `reachai_models_list`）、`systemPrompt` 与 `userPrompt`（支持双花括号引用 `params.xxx`、`nodeOutput.xxx`、`lastOutput`）。
- **回复节点（`ANSWER`）**：用 `answerTemplate`（如双花括号包裹 `lastOutput`）输出最终结果；若为纯只读流程且希望智能体直达交付，可在回复节点配置 `directAnswer: true`。
- **8 工具 Facade 模式提示**：若当前 MCP 仅暴露门面工具，上述动作均通过对应读写/编排/试跑/发布门面工具传入 `action` 参数调用。
