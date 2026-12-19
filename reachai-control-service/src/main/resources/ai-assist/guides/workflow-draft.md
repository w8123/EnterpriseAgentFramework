# 从需求到 Workflow 草稿

> 验证情况以当前项目返回的草稿修订、校验结果和试运行记录为准。工具可见不代表流程已验证。

帮我在 ReachAI 的 {{projectCode}} 项目里实现本次说明的业务流程。先核对触发方式、输入、输出、失败分支和可能产生的业务写入。缺少真实项目或目标信息时先查授权目录，仍不能确定时问我。

## 读取、修改和验证

1. 用 reachai_workflows_search 找到目标。已有流程通过 reachai_workflow_working_copy 读取工作副本。确需新建时用 reachai_workflow_create_draft 创建空草稿，项目草稿可只传 projectCode，由平台按可见项目精确匹配。匹配失败时核对编码与权限，不能改为创建平台级草稿。创建结果不明时先按 keySlug 查找。
2. 用 reachai_workflow_node_types 核对节点类型和开放范围。按需用 reachai_business_methods_list、reachai_models_list 查真实能力与已启用模型。不要编造业务 ID 或把测试模型当作真实模型。
3. 用工作副本的 revision 作为 baseRevision，先 reachai_workflow_preview_patch，再把同一组 operations 交给 reachai_workflow_save_patch。检查 saved 和 validation。遇到冲突重新读取并比较差异，不直接覆盖。
4. 用 reachai_workflow_validate_release 检查已保存的工作副本。仅当整图符合只读试运行条件且当前授权允许时，调用 reachai_workflow_trial_read_only。说明实际执行范围、未验证分支与阻断原因。
5. 讲清流程、固定的依赖和风险。我同意后再 reachai_workflow_request_publish 申请发布。提交申请后报告审批状态，不宣称已经上线。

## GraphSpec v2

- 图用 `entryNodeId` 和 `exitNodeIds` 指向真实节点。需要用户输入时用 `USER_INPUT`，下游通过双花括号引用 `params.字段名`。
- `TOOL` 的 `ref` 来自已接纳的能力，输入按已声明参数映射。`LLM` 使用授权模型和节点配置。沿用工作副本的节点结构，按实际工具 schema 生成补丁。
- `ANSWER` 的 `config.answerConfig.template` 可引用 `lastOutput` 或 `nodeOutput.节点ID`。只有符合直达要求的只读流程才考虑 `directAnswer`。
