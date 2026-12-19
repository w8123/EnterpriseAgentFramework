# 数据库

`initV2.sql` 是当前新库 schema、索引和必要种子的唯一基线。核心服务与可选文档服务共用 MySQL，每张表只有一个 [owner](../docs/contracts/tables.md)。

## 新环境

服务连接到空库时会自动按内置的 `initV2.sql` 建表（多个服务同时启动时用数据库锁保证只执行一次），一般不需要手动执行。需要手动初始化时，确认数据库为空后，在支持文件重定向的 Bash 或 CMD 中执行：

```bash
mysql --default-character-set=utf8mb4 -h localhost -u root -p < sql/initV2.sql
```

脚本创建并使用 `reach_ai`。PowerShell 不通过默认编码管道转发 SQL；凭据交互输入或由受保护配置提供，不写进命令历史。

## 已有环境

> **重要：存量库升级必须按文件名日期从旧到新依次执行**（新增脚本同样追加至列表末尾，切勿倒序穿插），避免后续带表存在性判断的条件升级脚本（例如 `20261206` 检查 `20261109` / `20261112` 所建表）因前置建表脚本尚未执行而静默跳过补列。

先比较实际 schema、种子与当前基线，再选择当前库尚未应用的适用脚本按时间升序执行。不在已有库重跑 `initV2.sql`；执行条件、依赖和数据影响以各 SQL 文件头部及实际结构为准。

- [upgrade-20261019-consolidated.sql](upgrade-20261019-consolidated.sql)
- [upgrade-20261019-development-schema-reconcile.sql](upgrade-20261019-development-schema-reconcile.sql)
- [upgrade-20261023-runtime-run-started-index.sql](upgrade-20261023-runtime-run-started-index.sql)
- [upgrade-20261024-ai-tool-connections.sql](upgrade-20261024-ai-tool-connections.sql)
- [upgrade-20261024-employee-access-project-id.sql](upgrade-20261024-employee-access-project-id.sql)
- [upgrade-20261024-platform-manager-role.sql](upgrade-20261024-platform-manager-role.sql)
- [upgrade-20261025-employee-write-approval.sql](upgrade-20261025-employee-write-approval.sql)
- [upgrade-20261025-remove-embed-renderer-catalog.sql](upgrade-20261025-remove-embed-renderer-catalog.sql)
- [upgrade-20261028-knowledge-internal-auth-nonce.sql](upgrade-20261028-knowledge-internal-auth-nonce.sql)
- [upgrade-20261028-platform-ai-connections.sql](upgrade-20261028-platform-ai-connections.sql)
- [upgrade-20261028-remove-source-code-scan.sql](upgrade-20261028-remove-source-code-scan.sql)
- [upgrade-20261029-platform-ai-approvals.sql](upgrade-20261029-platform-ai-approvals.sql)
- [upgrade-20261029-merge-operator-into-manager.sql](upgrade-20261029-merge-operator-into-manager.sql)
- [upgrade-20261030-personal-memory-groups.sql](upgrade-20261030-personal-memory-groups.sql)
- [upgrade-20261101-project-request-nonce.sql](upgrade-20261101-project-request-nonce.sql)
- [upgrade-20261102-embed-business-session-revocation.sql](upgrade-20261102-embed-business-session-revocation.sql)
- [upgrade-20261102-embed-session-login-binding.sql](upgrade-20261102-embed-session-login-binding.sql)
- [upgrade-20261102-personal-memory-owner-domain.sql](upgrade-20261102-personal-memory-owner-domain.sql)
- [upgrade-20261102-personal-memory-identity-links.sql](upgrade-20261102-personal-memory-identity-links.sql)
- [upgrade-20261102-skill-version-display-name.sql](upgrade-20261102-skill-version-display-name.sql)
- [upgrade-20261104-model-internal-auth-nonce.sql](upgrade-20261104-model-internal-auth-nonce.sql)：模型服务签名鉴权上线前新增防重放表，并同时升级三个调用服务。
- [upgrade-20261104-project-business-page-url.sql](upgrade-20261104-project-business-page-url.sql)：为项目增加可选的业务系统页面地址。
- [upgrade-20261105-http-api-manual-source.sql](upgrade-20261105-http-api-manual-source.sql)：HTTP API 来源增加 MANUAL（页面手动填写、粘贴 curl、智能体通过 MCP 上传），同时从 `capability_http_api_source_binding.source_kind` 移除旧枚举值 `CONTROLLER_SCAN`（执行前请确认存量库中无残留 `source_kind = 'CONTROLLER_SCAN'` 记录，否则需先按 `upgrade-20261028-remove-source-code-scan.sql` 清理）。
- [upgrade-20261107-skill-review-for-developer-manager.sql](upgrade-20261107-skill-review-for-developer-manager.sql)：为内置角色 `DEVELOPER` 与 `MANAGER` 幂等补充 `skill:review`、`skill:publish` 权限，不改表结构（前置依赖：平台角色权限基线表 `control_platform_role` / `control_platform_permission` 已初始化；执行后已登录会话需重新登录生效）。
- [upgrade-20261108-model-usage-cost.sql](upgrade-20261108-model-usage-cost.sql)：费用统计新增两张表（Runtime 每次调用模型的 Token、模型价格），不改已有表；先执行再换 Runtime / 模型服务。
- [upgrade-20261109-knowledge-external-sources.sql](upgrade-20261109-knowledge-external-sources.sql)：外部知识库（RAGFlow / 腾讯 ima / Dify），knowledge_base 增加 source_type、external_provider、external_config、external_secret 四列；已有知识库视为本地。先执行再换知识服务。
- [upgrade-20261109-activity-perception.sql](upgrade-20261109-activity-perception.sql)：主动感知新增三张 Control 表（员工操作记录、采集设置、AI 归纳结果），不改已有表；先执行再换 Control。
- [upgrade-20261112-http-egress-host.sql](upgrade-20261112-http-egress-host.sql)：Runtime 新增内网地址白名单表 `runtime_http_egress_host`，不改已有表；先执行再升级 Runtime。
- [upgrade-20261112-page-action-contract-hash.sql](upgrade-20261112-page-action-contract-hash.sql)：Control 页面动作事件新增可空目录摘要和草稿审核 pin 列；先核对实际结构并执行，再升级 Control。旧的未完成页面动作需要重新发起。
- [upgrade-20261112-page-action-effect-review.sql](upgrade-20261112-page-action-effect-review.sql)：Control 新增页面动作效应审核与失效版本表；旧动作默认没有审核，不授予新权限。新增只读审核值 `PAGE_READ` 复用现有 `effect` 字符串字段，已有上述表和审核版本列的环境无需新增 DDL。
- [upgrade-20261112-project-eval.sql](upgrade-20261112-project-eval.sql)：Runtime 新增业务系统自动评测与自动优化设置表 `runtime_project_eval_setting`，不改已有表；先执行再升级 Runtime。
- [upgrade-20261129-sdk-pending-project.sql](upgrade-20261129-sdk-pending-project.sql) 为 SDK 接入增加项目首次注册状态、技术栈和令牌绑定字段，回填已有项目凭据的 SDK 项目。先执行脚本，再升级 Capability 服务。
- [upgrade-20261130-runtime-agent-sdk.sql](upgrade-20261130-runtime-agent-sdk.sql) 为已有 `runtime_agent` 幂等增加代码定义来源、修订号与唯一索引（前置依赖：`runtime_agent` 基线表已存在）；先执行再升级 Runtime 与 Capability。
- [upgrade-20261130-sdk-agent-registration-attempt.sql](upgrade-20261130-sdk-agent-registration-attempt.sql) 为已验签的代码 Agent 声明创建登记状态表，适用于已有库。
- [upgrade-20261205-project-resource-grants.sql](upgrade-20261205-project-resource-grants.sql) 为 Control 创建项目级模型/知识库/执行器别名动态授权表（叠加在 YAML `reachai.project-resources` 基线之上），适用于已有库。
- [upgrade-20261206-project-workflow-executions.sql](upgrade-20261206-project-workflow-executions.sql) 为 Runtime 创建项目签名 Workflow 执行记录、跨实例幂等去重、业务单号查询与 OTLP Trace 快照表，适用于已有库。
- [upgrade-20261206-workflow-external-api.sql](upgrade-20261206-workflow-external-api.sql) 为 Control 创建单个 Workflow 对外开放 API 的开关与单秘钥（SHA-256 摘要）配置表，适用于已有库。
- [upgrade-20261206-workflow-api-keys.sql](upgrade-20261206-workflow-api-keys.sql) 为 Control 创建 Workflow 多 API Key 表（命名 Key、过期时间、单 Key 限流配额与单独吊销），适用于已有库；先执行再升级 Control。
- [upgrade-20261219-runtime-user-mapping-release.sql](upgrade-20261219-runtime-user-mapping-release.sql) 修复旧版 Control 撤销员工映射后仍占用唯一位置的问题。停止映射写入并备份 `control_runtime_user_mapping`，在升级 Control 时执行一次。确认 `status='DELETED' AND deleted_at IS NOT NULL AND active_marker=1` 的记录归零，在用映射数量不变。脚本可重复执行，保留撤销历史。
- [upgrade-20261218-automation.sql](upgrade-20261218-automation.sql) 用于已有自动化表且已完成下方 Webhook 升级的 MySQL 8 环境。全新库直接使用 `initV2.sql`。本次增加草稿、版本授权、运行身份、重试依据、人工核对字段和查询索引。
  1. 进入维护窗口，停止入口写入，等在途执行收尾后停止全部旧版 Runtime 调度和 Worker。备份数据并记下 `runtime_automation_occurrence` 中 `RETRY` 的数量和编号。大表需为建索引留出时间，MySQL DDL 会隐式提交。
  2. 在目标库执行脚本。检查新增列和 `idx_automation_latest`、`idx_automation_backlog`，核对缺少未派发依据的旧 `RETRY` 均已转为 `REVIEW`。旧版本继续按其原创建人解析执行身份，旧失败记录不会自动获得重试资格。
  3. 同步更新 Runtime、Control 和管理端，再恢复入口。用无业务副作用的计划确认存草稿、启用、暂停、恢复和运行记录。核对旧待办后再决定业务补偿。
  4. 回退前停止新版本并保留切换后的运行和业务交付证据。若尚未恢复流量，可恢复配套备份与旧程序。已产生新执行时先逐笔对账并隔离存在回放风险的任务，避免恢复旧队列后再次交付。禁止新旧 Worker 混跑。
- [upgrade-20261206-automation-webhook-trigger.sql](upgrade-20261206-automation-webhook-trigger.sql) 为 Runtime `runtime_automation_version` 幂等追加自动化入站 Webhook 触发所需的鉴权模式、秘钥摘要/密文/提示与 Payload 映射列，适用于已有库；先执行再升级 Runtime 与 Control。
- [upgrade-20261206-audit-hardening.sql](upgrade-20261206-audit-hardening.sql) 为 Control `control_activity_insight` 幂等追加 `tenant_id` 租户隔离列与索引、为 Control 新建 `control_employee_business_token` 加密员工业务令牌表（支持多实例共享）、为 Runtime `runtime_http_egress_host` 追加可选 `port`/`project_code` 细粒度列与唯一索引，并为 Runtime `runtime_trace_span` 追加直达流程发现复合索引 `idx_runtime_trace_span_agent_cap`，适用于已有库（脚本内置目标表存在性检查；若需要主动感知或内网白名单功能，请确保已先执行 `upgrade-20261109-activity-perception.sql` 与 `upgrade-20261112-http-egress-host.sql`）；先执行再升级 Control、Runtime 与 Capability。
- [upgrade-20261206-workflow-conversation.sql](upgrade-20261206-workflow-conversation.sql) 为 Runtime 创建工作流多轮对话变量与对话历史持久化表 `runtime_workflow_conversation`（支持外部 API、员工个人页与 Studio 多轮对话记忆），适用于已有库；先执行再升级 Runtime 与 Control。
- [upgrade-20261208-im-mobile-sso.sql](upgrade-20261208-im-mobile-sso.sql) 为 Control `control_platform_user` 与 `control_business_user` 幂等追加企微/飞书绑定列 `wecom_user_id`、`feishu_user_id`（`utf8mb4_bin` 区分大小写）及唯一索引，支持企微/飞书移动端网页免登、回退账密首次自动绑定与 PC 后台管理；先执行再升级 Control。
- [upgrade-20261208-control-ha-state.sql](upgrade-20261208-control-ha-state.sql) 为 Control 创建多实例共享的员工个人页票据/会话表 `control_employee_portal_session`（仅存 SHA-256 摘要，不存明文令牌）与平台 MCP 临时上传表 `control_mcp_platform_upload`（上限 20 MB、1 小时过期、原子单次消费），适用于已有库；先执行再升级 Control（未执行时自动单次告警并降级单节点内存/本地临时目录）。
- [upgrade-20261208-project-retrofit-record.sql](upgrade-20261208-project-retrofit-record.sql) 为 Control 创建项目 AI 改造记录表 `control_project_retrofit_record`（保存外部 AI 编程工具汇报的改造目标、技术方案、排除边界、代码验证摘要与涉及能力声明快照，支持按 `client_key_hash` 幂等去重与多轮修订），适用于已有库；先执行再升级 Control。
- [upgrade-20261209-onboarding-module-checkpoint.sql](upgrade-20261209-onboarding-module-checkpoint.sql) 为 Control 创建项目接入全闭环检查点表 `control_project_onboarding_checkpoint`（保存连接服务、模块选择、自动接入进度队列、敏感接口确认及断连续接轻量上下文），并为 `control_page_action` 幂等追加页面提交确认策略列 `submit_policy`，适用于已有库；先执行再升级 Control。
- [upgrade-20261211-remove-legacy-capability-artifacts.sql](upgrade-20261211-remove-legacy-capability-artifacts.sql) 在部署新版 Capability、Control 与前端后，幂等清理已退场的接口关系图表（`capability_api_graph_layout`、`capability_api_graph_edge`、`capability_api_graph_node`）、独立 AI 语义文档表（`capability_semantic_doc`）及 `capability_scan_project_tool.sensitive_data_json` 列；正式业务方法、HTTP API 资产与业务分类保留。
- [upgrade-20261211-knowledge-cleanup.sql](upgrade-20261211-knowledge-cleanup.sql) 在部署新版 Knowledge、Control、Runtime 与前端后，幂等删除已退场的文件级授权表 `knowledge_user_file_permission` 与业务索引附件表 `knowledge_business_index_attachment`，移除 `knowledge_base`（`llm_model_instance_id`、`access_mode`、`project_id`、`environment`、`tenant_id`）、`knowledge_file_info.raw_text`、`knowledge_document_import_job.extra_params_json`、`knowledge_business_index`（`project_id`、`environment`、`chunk_size`、`chunk_overlap`、`split_type`、`status`）与 `knowledge_business_index_record`（`has_attachment`、`status`）上的历史冗余列，并统一 `project_code` 为 `VARCHAR(96)`；已有知识库、文件分段与业务索引主记录保留。
- [upgrade-20261212-p1-developer-platform.sql](upgrade-20261212-p1-developer-platform.sql) 为 Runtime 新增步级检查点表 `runtime_workflow_checkpoint`（断点、崩溃续跑与时间旅行）与执行反馈表 `runtime_execution_feedback`（用户反馈与 CI 评测打分），为 Control 新增独立版本化提示词注册表 `control_prompt_template` 与 `control_prompt_version`；纯增量建表，不改已有表，先执行再升级 Runtime 与 Control。
- [upgrade-20261212-p2-developer-platform.sql](upgrade-20261212-p2-developer-platform.sql) 为 Control 新增项目隔离的跨会话通用业务实体存储表 `control_project_entity_store`（`ReachStore`：多级命名空间、结构化 JSON KV、可选 TTL 过期及词法/语义混合检索）；纯增量建表，不改已有表，先执行再升级 Control。
- [upgrade-20261213-schema-alignment.sql](upgrade-20261213-schema-alignment.sql) 为已有库幂等对齐核心标识列宽度、默认值与修订号类型：将 `control_employee_business_token.project_code`、`runtime_http_egress_host.project_code`、`model_instance.project_code`（含生成列 `project_scope_key`）与 `control_employee_portal_session.tenant_id` 统一扩宽至 `VARCHAR(96)`，将 `knowledge_business_index.tenant_id` 空值回填并收敛为 `DEFAULT 'default'`，并将 `control_mcp_publication_revision.revision_no` 对齐为 `INT NOT NULL`；内置表与列存在性检查，可安全重复执行。
- [upgrade-20261215-project-background.sql](upgrade-20261215-project-background.sql) 为 Capability `capability_scan_project` 幂等追加可选的项目背景说明列 `project_background`（纯文本或 Markdown，不含凭据，不推测或回填已有项目），适用于已有库；先执行再升级 Capability。
- [upgrade-20261215-document.sql](upgrade-20261215-document.sql) 启用文档工作台前执行。新增文档、不可变快照与内部防重放表，不修改业务表。
- [upgrade-20261216-personnel.sql](upgrade-20261216-personnel.sql) 在升级 Control 和管理端前，备份并暂停身份、授权和业务登录写入。预检发现非默认历史分区或项目内置角色编码冲突会报错，必须停止，先核对归属。禁止忽略报错继续。脚本保留已有人员 ID，逐个回填 SDK 业务身份，不按姓名或邮箱归并。核对业务主体与人员关联行数、三个项目角色和授权后再恢复服务。自定义角色需单独复核 `agent:delete`、`workflow:delete`、`workflow:rollback`，普通写入和发布权限不再包含这三项。旧 SDK 如传非默认分区，须先由宿主改为项目内唯一人员标识。
- [upgrade-20261217-agent-cleanup.sql](upgrade-20261217-agent-cleanup.sql) 用于已有库。备份、完成或取消等待中的 Agent 交互、暂停相关写入，核对线上版本指针。脚本遇到异常版本、未知引擎或未知策略会中止。将 STRICT 归入 STANDARD，长期记忆只保留关闭和明确写入。顶层策略字段移入 `config_json.policy`，遇到两处同时定义或未识别的策略键时停止，核对后重跑。删除配置表固定引擎列，检查输出 `retired_column_count` 为 0，确认版本总数与备份一致。与 Control、Runtime、管理端及调用方一起升级。原先未显式开启沙箱的脚本需重新配置。核对 Workflow 参数改用 params，重新打开编辑页和调试会话。回退要一起恢复备份与原制品。

MySQL DDL 可能隐式提交。执行前核对目标与恢复路径；执行后回读表、列、索引、必要种子及中文，确认业务配置保留。升级完成不自动更新发布 pin、重启进程或证明业务验收通过。

## 修改规则

schema、索引、种子和字段语义变化同步 `initV2.sql`；已有环境需要升级时新增有明确影响说明的幂等 upgrade SQL，核对 MySQL 8.0+ 语法及 owning service。不要为了兼容未知旧数据建立永久双读或双写。
