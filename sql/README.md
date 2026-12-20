# 数据库

一次部署使用一个数据库。五个核心服务和可选文档服务共用 MySQL 8 或达梦 DM8。各服务只维护[自己负责的表](../docs/contracts/tables.md)。切换配置不会搬迁业务数据。新装、升级和跨库迁移需要分别验收。

## 新环境

推荐用专用空库或空模式启动。启用首次初始化时，首个服务获取数据库会话锁、创建结构和种子、写入版本记录并回读。其他服务等待后复核。所有服务共用一份 `REACHAI_HOME` 和同一套数据库配置。已有数据时不会自动重放初始化脚本或升级。

| 引擎 | 连接与准备 | 新库文件 |
| --- | --- | --- |
| MySQL 8 | 建好 UTF-8（utf8mb4）空库。兼容原有 `AI_MYSQL_*` 配置，默认库名 `reach_ai`。需要执行基线中的存储过程和 DDL 的权限。 | [initV2.sql](initV2.sql) |
| 达梦 DM8 | 在应用专用模式验证。已测原生模式 `COMPATIBLE_MODE=0`、UTF-8、区分大小写、保留空串、32 KB 页。模式名采用普通大写标识符。应用用户可读本模式元数据，初始化需要建表、建索引等权限。确认可调用 `DBMS_LOCK.REQUEST/RELEASE` 和 `DBMS_CRYPTO.HASH`（来源契约及发布快照校验）。 | [dm/init.sql](dm/init.sql) |

达梦配置示例见[安装](../docs/admin/install.md#使用达梦-dm8)。服务自带两种驱动。不要给应用配置 DBA 账号。需要 DBA 预建时，先导出目标实例的空库计划并核对，使用对应客户端按顺序执行，遇到错误立即停止。直接用 MySQL 客户端执行 `initV2.sql` 会选择 `reach_ai`。命令行导出已去掉建库和切换库语句。达梦脚本只可执行一次，不要在达梦执行 MySQL 历史脚本。

预建后自行配置并保管全套安装密钥。已有表时服务不会自动补发密钥。若运行账号没有 DDL 权限，可以设置 `REACHAI_BOOTSTRAP_SCHEMA_INIT=false`，保留启动校验。请同时备份数据库、配置、密钥及本地制品。

## 版本检查与升级

在安装目录用**目标版本**的镜像和应用数据库配置执行。管理台「开始使用 → 系统体检 → 服务 → 数据库」只读显示版本和历史。CLI 的 `plan` 和 `export` 不改库。

```bash
reachai db plan
reachai db export - > reviewed.sql
```

源码或 JAR 部署可指定受保护的 `REACHAI_CONFIG_FILE`，或通过进程环境传入相同配置。示例从仓库根目录执行。将末尾 `plan` 换成 `export reviewed.sql` 可写入一个新文件。

```bash
java -Dloader.main=com.enterprise.ai.database.DatabaseCommand \
  -cp services/reachai-control-service/target/reachai-control-service-1.0.0-SNAPSHOT.jar \
  org.springframework.boot.loader.launch.PropertiesLauncher plan
```

| 结果 | 操作 |
| --- | --- |
| `EMPTY` | 确认目标，按新环境安装。 |
| `READY` | 已登记到程序要求的版本，检查关键数据和业务功能。 |
| `LEGACY` | 未登记，结构符合首个受管版本的检查项。先核对下方历史升级、种子、字段语义和回填结果。 |
| `PENDING` | 已登记，核对待执行版本及导出的 SQL。 |
| `DRIFT` | 缺表、列或受检查的唯一键。对照输出和对应版本脚本修复，重新检查。 |
| `INCOMPLETE`、`CONFLICT` | 安装未完成、历史有缺口、摘要不匹配或程序版本落后。停写，核对备份、实际结构与制品，不要手工伪造成功记录。 |

1. 核对目标实例、模式和账号。检查导出的 SQL，在副本演练。停止相关写入，完成并验证备份。外部库由 DBA 另行备份。
2. 用相同连接参数重新执行 `plan`，核对版本和 `plan-sha256`。摘要绑定连接目标、账号与脚本文本。仅执行符合当前状态的一条命令。`--backup-confirmed` 只表示操作者已确认备份。
3. 执行后再次 `plan`，应显示 `READY` 且待处理列表为空。核对版本、索引、关键数据、中文、权限、后台任务和服务健康。发生错误立即停止。DDL 可能已经提交，按执行位置和备份决定修复或整体恢复，不能假定自动回滚。

```bash
# 将 PLAN_SHA256 设为刚核对的 plan-sha256 值，仅选择适用的一条命令
# 仅限已经核对完历史升级的旧库首次登记
reachai db apply "$PLAN_SHA256" --backup-confirmed --adopt-legacy
# 后续已登记库的版本升级
reachai db apply "$PLAN_SHA256" --backup-confirmed
```

后续增量会先写入 `STARTED`，成功后才标记为 `UPGRADE`。执行中断时，工具会阻止重复执行。首个受管版本为 `20261219.01`。登记脚本只建立 `control_schema_history` 并记录版本、脚本摘要、来源与时间。结构检查覆盖表、列、MySQL 唯一键列组合与达梦基线命名的唯一索引。它不能证明字段类型、默认值、授权或历史数据迁移已正确完成。

## 已有环境

以下为**登记前已有 MySQL 库**的历史清单。已有达梦数据需先在副本上人工核对结构和数据映射。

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

## 20261220.01 模型中心

升级或扩容时，所有 Model 副本必须沿用与数据库匹配的 `MODEL_CREDENTIAL_SECRET`。按[运维手册](../docs/admin/operations.md)一起备份数据库和密钥。重启后先确认原有实例和厂商账号可以读取。若日志出现 `Decrypt model credential failed`，先核对密钥来源并恢复匹配的配置，避免覆盖已有连接。

先备份，再使用受管升级添加模型调用明细和项目限额表，随后配套升级 Model、Control、Runtime 和管理端。只对新表建索引，不回填旧费用，不改已有模型与授权。首次启用限额前核对项目编码和币种。回退应用时保留新增表和版本登记，旧版无法调用新增模型类型，回退前请先解除其引用。

## 修改规则

1. 结构、索引、种子和字段语义变化同步 `initV2.sql`。在 [versions.txt](database/versions.txt) 追加递增版本 `YYYYMMDD.NN`，提供 `database/<版本>.sql`。需要方言时放在 `database/mysql/` 或 `database/dm/`，同版本优先使用方言文件。已发布的迁移和结构清单不可改写。每个版本都要在新库基线末尾登记对应迁移的 SHA-256（UTF-8、LF）。变更必须能解释对已有数据、锁和回退的影响。
2. 在一次性的 MySQL 8 空库上用受限账号运行生成器，凭据只放在受保护的客户端配置中。安装 PyMySQL 并准备 MySQL 命令行。示例 `python scripts/database/generate-dm-schema.py --defaults-file /secure/client.cnf --database reachai_codegen_release`。生成器执行基线，从实际元数据与种子生成达梦建库脚本和当前版本结构清单。人工复核生成列、空值唯一约束、时间、长文本和种子主键。
3. 分别验证空库初始化、旧版本升级、二次检查和失败阻断。针对两种真实引擎，在专用隔离库（如 `reachai_test_ci` 或 `RALABCI`）设置进程环境 `REACHAI_DB_*` 和与实际模式完全一致的 `REACHAI_DB_TEST_SCHEMA`，再运行下方命令。未设置测试模式时真实库用例跳过。行级测试写入后回滚，仍可能推进自增序列。调度器测试需要空任务队列，会提交一次性测试任务并校验消费清理。

```bash
mvn -pl :reachai-control-service,:reachai-runtime-service,:reachai-capability-service,:reachai-model-service -am \
  "-Dtest=*DatabaseEngineTest,DatabaseSettingsTest" -Dsurefire.failIfNoSpecifiedTests=false test
```
