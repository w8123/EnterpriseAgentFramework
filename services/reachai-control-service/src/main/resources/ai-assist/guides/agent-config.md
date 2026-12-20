# 创建或调整智能体

1. 核对目标项目、使用者和希望完成的业务任务。用 `reachai_agents_list` 检查是否已有相同标识。已有智能体需核对身份与版本，不能仅凭相似名称覆盖。
2. 仅在明确要求新建时调用 `reachai_agent_create` 创建身份。项目归属可只传 projectCode，由平台从可见项目中匹配。按参数契约生成并保留 agentId，结果不明按该标识查询。创建身份不会创建或发布配置。
3. 用 `reachai_agent_draft_context` 读取当前可编辑配置与 revision。按任务需要用 `reachai_tools_list`、`reachai_knowledge_bases_list`、`reachai_skills_list` 等核对候选资源与可用范围。提示词描述工作目标、何时使用工具和何时需要澄清，不能代替工具绑定、身份或审批。
4. 用 `reachai_agent_save_draft` 按修订保存草稿。只传需要改的字段。变更工具、Skill 或远程智能体绑定时先核对原列表，再提交该组的完整列表，空数组会清空该组。冲突时重读合并。报告已绑定的资源、改动前后差异和未验证的路径。
5. 用户只要求草稿时到此停止。明确要求发布时再用 `reachai_agent_request_publish` 提交审核，区分申请、批准和生效。
