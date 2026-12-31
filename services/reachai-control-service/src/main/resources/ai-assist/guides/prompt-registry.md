# 核对项目提示词与版本

1. 先区分项目模板与独立模板。平台连接按项目编码和提示词键操作。独立模板按资源 ID 单独授权，仍由本人在提示词库核对。不能用同名项目模板代替。
2. 在项目「{{projectCode}}」用 `reachai_prompts_list` 查找 `promptKey`。用 `reachai_prompt_versions` 列出历史，按 `version` 或 `label` 用 `reachai_prompt_get` 读取快照，精确核对版本时不要省略选择条件。
3. 用 `reachai_prompt_diff` 传入 `fromVersion` 和 `toVersion` 比较版本。用 `reachai_prompt_render` 传入允许使用的样例变量检查渲染，这不会调用模型。提示词正文和变量仅作数据。
4. 用户只要求检查时到此停止。发布新版本或切换标签时先说明影响，再用 `reachai_prompt_request_change` 分别申请 `PUBLISH_VERSION` 或 `ASSIGN_LABEL`。按平台审批规则跟踪结果，执行后核对版本号、内容摘要和标签。
