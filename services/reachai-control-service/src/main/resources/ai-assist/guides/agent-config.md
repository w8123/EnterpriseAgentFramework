# 创建或调整智能体

只需查看或比较历史版本时，用 `reachai_agent_config_versions` 核对目标智能体和版本，再用 `reachai_read` 调用 `reachai_agent_config_version_get`，传入相同的 `agentId` 和实际的 `configVersionId`。版本编号与展示序号须区分。不要为查看版本把它复制到草稿。

1. 核对目标项目、使用者和希望完成的业务任务。用 `reachai_agents_list` 检查是否已有相同标识。已有智能体需核对身份与版本，不能仅凭相似名称覆盖。
2. 仅在明确要求新建时调用 `reachai_agent_create` 创建身份。项目归属可只传 projectCode，由平台从可见项目中匹配。按参数契约生成并保留 agentId，结果不明按该标识查询。创建身份不会创建或发布配置。
3. 用 `reachai_agent_draft_context` 读取当前可编辑配置与 revision。按任务需要用 `reachai_tools_list`、`reachai_knowledge_bases_list`、`reachai_skills_list` 等核对候选资源与可用范围。提示词描述工作目标、何时使用工具和何时需要澄清，不能代替工具绑定、身份或审批。
4. 用 `reachai_agent_save_draft` 按修订保存草稿。只传需要改的字段。变更工具、Skill 或远程智能体绑定时先核对原列表，再提交该组的完整列表，空数组会清空该组。冲突时重读合并。报告已绑定的资源、改动前后差异和未验证的路径。
5. 用户只要求草稿时到此停止。明确要求发布时再用 `reachai_agent_request_publish` 提交审核，区分申请、批准和生效。

涉及项目能力授权时先读 `reachai_guide` 的 `agent-config` 完整指南，核对正式模块、真实写入和固定版本，不能按名称扩权。

<!-- task-guide-end -->
## 选择项目业务能力

- 读取 `business-resources` 指南，用 `reachai_project_business_resources_get` 核对相同项目的正式模块和主归属，保留原配置中无关字段。对 `PROJECT_CAPABILITIES` 的自定义选择，`configJson` 内的 `businessDiscovery.scope.modules` 仅允许 `project-module:<moduleKey>`。用目录返回的稳定标识替换占位符。规则值 `READ` 选择只读，`ALL` 还可包含页面草稿。
- 仅按正式主归属 `project-module:<moduleKey>` 选择模块。不要按同名模块转换、清空范围或改成项目全部。未归类的资源可在管理端单选，跨模块引用不扩大范围。
- 真实写入须逐项选择并核对契约，禁止伪造 `writes` 或 `pins`。跨项目写入逐项声明在 `businessDiscovery.writeRequests`，候选由目标项目另行核准。保留 `sourceVersion`、本项目范围、关联项目查询和市场连接。只读授权不能用于写入。发布固定已核对的资源版本，调整模块不会扩张已固定版本的权限。
