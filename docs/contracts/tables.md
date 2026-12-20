# 表所有权

每张表只有一个 owning service，同库不允许跨服务直接访问。新增或修改表同时更新 `sql/initV2.sql` 与本清单，必要的例外在 Additional direct access 写明访问服务和原因。

检查覆盖 Entity、MyBatis 注解/XML SQL 与 JdbcTemplate；服务协作通过内部 API 或自有 read model。字段及完整 schema 以 [SQL 基线](../../sql/initV2.sql)为准，本清单只维护归属。

| Table | Owner service | Additional direct access | Notes |
| --- | --- | --- | --- |
| `control_schema_history` | `reachai-control-service` | 数据库安装与升级工具 | 结构版本、脚本摘要和成功时间，管理端只读 |
| `control_page_action_effect_generation` | `reachai-control-service` | - | 页面动作审核失效的单调版本 |
| `control_project_resource_grant` | `reachai-control-service` | - | Control 动态维护的项目模型/知识库/执行器别名授权（叠加在 YAML 基线之上） |
| `control_workflow_api_access` | `reachai-control-service` | - | 单个 Workflow 对外暴露 API 的开关、单秘钥 SHA-256 摘要、轮换版本与最近使用时间 |
| `control_workflow_api_key` | `reachai-control-service` | - | 单个 Workflow 的命名多 API Key（SHA-256 摘要、有效期、单 Key 每分钟限流与单独吊销） |
| `control_sdk_agent_registration_attempt` | `reachai-control-service` | - | 已验签项目中各代码 Agent 最近修订的登记结果及脱敏诊断 |
| `control_page_action_effect_review` | `reachai-control-service` | - | 项目发布者对动作效应作出的不可变审核与撤销历史 |
| `control_ai_tool_connection` | `reachai-control-service` | - | Employee's personal connection from their own AI tool (Claude Code, Codex…); key stored only as SHA-256 |
| `control_ai_tool_connection_system` | `reachai-control-service` | - | Business systems an employee ticked for one personal AI-tool connection |
| `control_activity_event` | `reachai-control-service` | - | 主动感知：业务系统 SDK 上报的员工操作和搜索（不含请求内容，已脱敏） |
| `control_activity_setting` | `reachai-control-service` | - | 主动感知：每个业务系统的采集开关、搜索词、隐藏姓名和保留天数 |
| `control_activity_insight` | `reachai-control-service` | - | 主动感知：归纳出的常用流程、易错步骤，以及推荐给员工的快捷操作 |
| `control_employee_business_token` | `reachai-control-service` | - | 员工登录业务系统后托管的 AES-GCM 加密业务令牌（支持多实例 Control 共享与重启保留） |
| `control_employee_portal_session` | `reachai-control-service` | - | 员工个人页一次性换票与会话元数据（仅存 SHA-256 `token_digest`，支持多实例 Control 共享与跨节点即时登出吊销） |
| `control_mcp_platform_upload` | `reachai-control-service` | - | `/mcp/platform/uploads` 平台 AI 连接临时文件暂存（上限 20 MB、1 小时 TTL、按连接隔离与原子单次消费） |
| `control_project_retrofit_record` | `reachai-control-service` | - | 项目 AI 改造记录：外部 AI 编程工具汇报的改造方案、排除边界、验证摘要与涉及能力快照；能力接纳与开放状态实时回源核对 |
| `control_project_onboarding_checkpoint` | `reachai-control-service` | - | 项目接入工作台模块级检查点：保存工程技术栈摘要、业务模块卡片、双端选择确认、敏感接口处理决定、工作记录与最近心跳时间，用于跨窗口/断线续接 |
| `control_prompt_template` | `reachai-control-service` | - | 项目级独立版本化提示词目录与环境标签指针（`production` / `staging` / `canary`） |
| `control_prompt_version` | `reachai-control-service` | - | 不可变提示词版本快照、变量 JSON Schema 契约与 SHA-256 内容摘要 |
| `control_project_entity_store` | `reachai-control-service` | - | 项目隔离的通用业务实体存储（`ReachStore`：多级命名空间、结构化 JSON 载荷、可选 TTL 与语义检索向量） |
| `control_a2a_publication` | `reachai-control-service` | - | A2A Hub local Agent publication aggregate and current immutable revision |
| `control_a2a_publication_revision` | `reachai-control-service` | - | Immutable A2A 1.0 Agent Card publication snapshot and conformance evidence |
| `control_a2a_remote_agent` | `reachai-control-service` | - | Stable remote Agent catalog identity, trust and health state |
| `control_a2a_remote_agent_revision` | `reachai-control-service` | - | Immutable remote Agent Card revision and verification evidence |
| `control_a2a_trust_profile` | `reachai-control-service` | - | A2A authentication, authorization, data and quota policy |
| `control_a2a_principal` | `reachai-control-service` | - | Authenticated A2A principal and owner scope |
| `control_a2a_credential` | `reachai-control-service` | - | Hashed, encrypted or externally referenced A2A credential material |
| `control_a2a_context` | `reachai-control-service` | - | Principal-scoped A2A conversational context |
| `control_a2a_task` | `reachai-control-service` | - | A2A Task current projection, owner scope and Runtime/Trace linkage |
| `control_a2a_outbound_execution` | `reachai-control-service` | - | Immutable outbound Task acceptance snapshot, polling schedule and distributed lease |
| `control_a2a_message` | `reachai-control-service` | - | Encrypted A2A Message resource and safe summary |
| `control_a2a_artifact` | `reachai-control-service` | - | Encrypted or externalized A2A Task Artifact |
| `control_a2a_task_event` | `reachai-control-service` | - | Immutable ordered A2A Task event ledger |
| `control_a2a_push_notification_config` | `reachai-control-service` | - | Task webhook configuration and credential reference |
| `control_a2a_transport_event` | `reachai-control-service` | - | A2A protocol audit without raw request or response bodies |
| `control_a2a_rate_limit_window` | `reachai-control-service` | - | Multi-instance Principal/publication request-rate windows |
| `control_a2a_conformance_run` | `reachai-control-service` | - | A2A TCK and publication preflight evidence |
| `control_a2a_outbox` | `reachai-control-service` | - | Durable A2A dispatch and notification outbox without content bodies |
| `runtime_automation` | `reachai-runtime-service` | - | Automation aggregate, current immutable version and optional independent draft pointer |
| `runtime_automation_version` | `reachai-runtime-service` | - | Exact Agent/Workflow target, schedule or inbound Webhook trigger (auth/secret/mapping), policy, explicit run-as authorizer, employee requirement and input snapshot |
| `runtime_automation_occurrence` | `reachai-runtime-service` | - | Idempotent nominal occurrence, lease, replay eligibility and review evidence |
| `runtime_automation_attempt` | `reachai-runtime-service` | - | Per-lease Automation attempt, effective identity mode and bounded result evidence |
| `runtime_automation_event` | `reachai-runtime-service` | - | Metadata-only Automation lifecycle and operator audit ledger |
| `runtime_automation_engine_command` | `reachai-runtime-service` | - | Durable Automation-definition to cluster-clock synchronization command |
| `runtime_automation_execution_slot` | `reachai-runtime-service` | - | Cross-replica Automation concurrency-policy lease slot |
| `runtime_scheduler_task` | `reachai-runtime-service` | - | Embedded db-scheduler cluster clock; no Agent/Workflow business result |
| `runtime_eval_target_snapshot` | `reachai-runtime-service` | - | Server-derived immutable Eval target snapshot and canonical fingerprint |
| `runtime_eval_dataset` | `reachai-runtime-service` | - | EvalOps versioned dataset catalog |
| `runtime_eval_dataset_version` | `reachai-runtime-service` | - | Immutable published Eval dataset version |
| `runtime_eval_dataset_item` | `reachai-runtime-service` | - | Version-pinned Eval input and expected-result item |
| `runtime_eval_evaluator_suite_version` | `reachai-runtime-service` | - | Immutable deterministic evaluator-suite version |
| `runtime_eval_experiment` | `reachai-runtime-service` | - | Baseline/candidate Eval experiment aggregate |
| `runtime_eval_experiment_variant` | `reachai-runtime-service` | - | Experiment target variant and server snapshot fingerprint |
| `runtime_eval_experiment_item` | `reachai-runtime-service` | - | Per-variant, per-item, per-repeat execution result |
| `runtime_eval_score` | `reachai-runtime-service` | - | First-class evaluator score and evidence |
| `runtime_eval_task` | `reachai-runtime-service` | - | Recoverable MySQL 5.7-compatible Eval worker lease |
| `runtime_managed_execution` | `reachai-runtime-service` | - | Managed Executor aggregate, policy snapshot, execution-scoped worker token digest and lease |
| `runtime_managed_execution_event` | `reachai-runtime-service` | - | Strictly ordered sanitized Worker event ledger without reasoning or raw output deltas |
| `runtime_managed_artifact` | `reachai-runtime-service` | - | Object-store Artifact digest, validation, scan and retention metadata |
| `runtime_managed_execution_outbox` | `reachai-runtime-service` | - | Durable metadata-only Managed Executor status and Artifact notification outbox |
| `control_managed_execution_inbox` | `reachai-control-service` | - | Idempotent Runtime event receipt and Control-side Managed Execution projection state |
| `runtime_run` | `reachai-runtime-service` | - | RunOps root execution fact used by lists, KPIs, diagnostics, and replay |
| `runtime_model_usage` | `reachai-runtime-service` | - | Per model call token usage (no content), joined with `runtime_run` for AI usage cost |
| `runtime_console_capability_invocation` | `reachai-runtime-service` | - | Typed Console BUSINESS_METHOD / HTTP_API trial-call idempotency, safe result retention, and UNKNOWN recovery record |
| `runtime_http_api_connection` | `reachai-runtime-service` | - | Revisioned per-API override of the project default connection (origin, auth mode, PROJECT credential reference, `override_active`); no secret material |
| `runtime_http_api_project_connection` | `reachai-runtime-service` | - | Revisioned project + environment default HTTP API connection inherited by APIs without an active override; no secret material |
| `runtime_workflow_http_api_pin` | `reachai-runtime-service` | - | Immutable Workflow API release pin for owner contract and connection/credential revisions; no origin or secret |
| `document_internal_auth_nonce` | `reachai-document-service` | - | Control 调用文档服务的签名防重放 |
| `document_workspace_doc` | `reachai-document-service` | - | 当前草稿，限定租户、身份来源、用户、项目与业务引用 |
| `document_workspace_version` | `reachai-document-service` | - | 同一文档按修订号追加的版本快照 |
| `runtime_internal_auth_nonce` | `reachai-runtime-service` | - | Control→Runtime HMAC nonce anti-replay store (multi-instance safe) |
| `runtime_conversation_session` | `reachai-runtime-service` | - | Trusted tenant/user/Agent session ownership, turn/lifecycle leases, Legal Hold, and retention state machine |
| `runtime_conversation_event` | `reachai-runtime-service` | - | Durable full conversation event ledger; not canonical long-term personal memory |
| `runtime_session_retention_policy` | `reachai-runtime-service` | - | Tenant-scoped active/cleared session retention policy; Control administers it only through Runtime internal APIs |
| `runtime_session_retention_audit` | `reachai-runtime-service` | - | Metadata-only policy, Legal Hold, clear, purge, recovery, and failure audit; no conversation body or raw actor ID |
| `runtime_tool_result_artifact` | `reachai-runtime-service` | - | Session-scoped encrypted large Tool output with bounded read and ciphertext TTL scrubbing; not personal memory |
| `runtime_trace_span` | `reachai-runtime-service` | - | Runtime generic trace span child event |
| `runtime_http_egress_host` | `reachai-runtime-service` | - | Workflow HTTP 出站目标的项目级主机批准记录 |
| `runtime_project_eval_setting` | `reachai-runtime-service` | - | 项目级只读直达流程自动启用设置（流程进化） |
| `runtime_agent_workflow_credential` | `reachai-runtime-service` | - | Workflow credential vault metadata |
| `runtime_agent` | `reachai-runtime-service` | - | Runtime agent catalog and project-owned SDK definition revision and digest |
| `runtime_agent_config_version` | `reachai-runtime-service` | - | Versioned Agent Supervisor configuration |
| `runtime_agent_workflow_tool` | `reachai-runtime-service` | - | Workflow-as-Tool allow-list per Agent configuration version |
| `runtime_agent_skill_binding` | `reachai-runtime-service` | - | Exact published Agent Skill package plus visibility/project snapshot bound to an Agent configuration version |
| `runtime_agent_remote_agent_binding` | `reachai-runtime-service` | - | Exact remote Agent revision delegated by a published Agent configuration; Runtime validates through Control internal API |
| `model_template` | `reachai-model-service` | - | Model Center V2 catalog templates (no secrets) |
| `model_instance` | `reachai-model-service` | - | Model Center V2 executable instances (stable modelInstanceId) |
| `model_invocation` | `reachai-model-service` | - | 厂商请求、能力验证、实际计量与当时估价，不含请求内容 |
| `model_project_limit` | `reachai-model-service` | - | 项目并发、频率、日请求及月预算策略 |
| `model_instance_price` | `reachai-model-service` | - | Price per million input/output tokens, used only to estimate AI usage cost |
| `model_internal_auth_nonce` | `reachai-model-service` | - | Model signed-ingress HMAC nonce anti-replay store |
| `model_provider_account` | `reachai-model-service` | - | Provider base URL and API key stored once and referenced by model instances |
| `model_catalog_source` | `reachai-model-service` | - | Official provider source metadata and safe fetch policy; no credentials |
| `model_catalog_setting` | `reachai-model-service` | - | Singleton automatic-sync setting; defaults to manual-only mode |
| `model_catalog_sync_run` | `reachai-model-service` | - | One recoverable leased synchronization slot per source and business day |
| `model_catalog_snapshot` | `reachai-model-service` | - | Immutable normalized public source snapshot and bounded analyzer output |
| `model_catalog_change` | `reachai-model-service` | - | Validated candidate diff, evidence and guarded publication result |
| `capability_project_instance` | `reachai-capability-service` | - | SDK access-instance heartbeat |
| `capability_external_api_source` | `reachai-capability-service` | - | API 市场来源、信任级别与同步策略；不保存调用凭据 |
| `capability_external_api_provider` | `reachai-capability-service` | - | 外部 API 提供方身份目录 |
| `capability_external_api_entry` | `reachai-capability-service` | - | 可发现的外部 API 聚合目录条目 |
| `capability_external_api_version` | `reachai-capability-service` | - | 外部 API 不可变版本与契约来源快照 |
| `capability_external_api_operation` | `reachai-capability-service` | - | 版本内 Operation 及明确参数位置、schema、响应媒体/成功状态；缺失不可猜测执行事实 |
| `capability_external_api_verification` | `reachai-capability-service` | - | 无响应正文、无秘密的质量验证证据摘要 |
| `capability_external_api_sync_run` | `reachai-capability-service` | - | 来源同步批次与人工发布统计 |
| `capability_project_external_api` | `reachai-capability-service` | - | 固定项目/环境目录选择与显式选择修订；READY 不是验证，检测失效锁定 BROKEN，恢复须显式重选 |
| `capability_project_external_api_operation` | `reachai-capability-service` | - | 固定 Operation→HTTP API owner 指针，由服务器适配；无 Runtime 或跨服务 FK |
| `runtime_workflow` | `reachai-runtime-service` | - | Workflow runtime definition |
| `runtime_workflow_version` | `reachai-runtime-service` | - | Workflow release snapshot |
| `runtime_workflow_release_event` | `reachai-runtime-service` | - | Append-only Workflow publication and rollback history |
| `runtime_workflow_draft_submission` | `reachai-runtime-service` | - | Workflow task draft submission fingerprints and last applied revisions; no raw request or credentials |
| `runtime_workflow_capability_reference` | `reachai-runtime-service` | - | Transactional Workflow reverse references and index coverage |
| `runtime_workflow_resource_binding` | `reachai-runtime-service` | - | Workflow to PAGE and other stable resource bindings |
| `capability_catalog_group_member` | `reachai-capability-service` | - | Typed owner catalog grouping; no asset contract |
| `capability_catalog_classification_state` | `reachai-capability-service` | - | Persistent owner classification revision and manual empty selection; no asset contract |
| `knowledge_business_index` | `reachai-knowledge-service` | - | Knowledge business index |
| `knowledge_business_index_record` | `reachai-knowledge-service` | - | Knowledge business index record |
| `capability_apply_record` | `reachai-capability-service` | - | Capability review apply history |
| `capability_diff_item` | `reachai-capability-service` | - | Capability diff item |
| `capability_snapshot` | `reachai-capability-service` | - | Capability snapshot |
| `capability_source_state` | `reachai-capability-service` | - | Latest verified source contract and catalog consistency |
| `capability_business_method_asset` | `reachai-capability-service` | - | Declared Java business operation identity and current accepted revision; independent of Tool projection and Runtime connection credentials |
| `capability_business_method_revision` | `reachai-capability-service` | - | Immutable acceptance reference to the SDK source snapshot; separate business, invocation and transport binding fingerprints |
| `capability_http_api_asset` | `reachai-capability-service` | - | Capability-owned HTTP API logical operation identity, aggregate status, and reserved accepted-contract/Tool projection fields; stable identity uses projectCode/environment while projectId remains internal; no base URL or credentials |
| `capability_http_api_source_binding` | `reachai-capability-service` | - | Capability-owned source observation, normalized secret-free contract hash, source location/revision, conflict/equivalence/removal lifecycle; no cross-service FK |
| `capability_http_api_inventory_state` | `reachai-capability-service` | - | Latest supported/partial source inventory token, completeness, and actionable reason |
| `capability_http_api_inventory_member` | `reachai-capability-service` | - | Per-binding confirmation against the latest inventory token |
| `capability_http_api_acceptance` | `reachai-capability-service` | - | Immutable current-source-set acceptance evidence; no duplicate contract store |
| `capability_sync_log` | `reachai-capability-service` | - | Capability sync log |
| `capability_sync_receipt` | `reachai-capability-service` | - | Project-scoped sync identity and snapshot binding |
| `knowledge_internal_auth_nonce` | `reachai-knowledge-service` | - | Knowledge signed-ingress HMAC nonce anti-replay store (replaces Redis) |
| `knowledge_chunk` | `reachai-knowledge-service` | - | Knowledge knowledge_chunk storage |
| `control_personal_memory` | `reachai-control-service` | - | Canonical personal long-term memory owned by (tenant, runtime user), layered as personal or per-project and grouped; shared across Agents and AI tools; physical delete |
| `control_personal_memory_group` | `reachai-control-service` | - | Owner-defined personal memory groups under the personal layer or a project layer |
| `control_personal_memory_identity_link` | `reachai-control-service` | - | Explicit cross-system memory identity relation and immutable account snapshots |
| `control_personal_memory_identity_link_event` | `reachai-control-service` | - | Cross-system memory identity relation verification and revocation events |
| `control_personal_memory_identity_challenge` | `reachai-control-service` | - | Short-lived one-time self-service identity confirmation hashes |
| `control_personal_memory_outbox` | `reachai-control-service` | - | Transactional personal-memory projection outbox; Control canonical write boundary |
| `control_memory_erasure_request` | `reachai-control-service` | - | Durable cross-domain Agent-memory erasure request, lease, retry, and aggregate completion state |
| `control_memory_erasure_domain` | `reachai-control-service` | - | Per-domain automated/manual erasure evidence without object identifiers or content |
| `control_runtime_user_mapping` | `reachai-control-service` | - | Platform user to Runtime user mapping (identity) |
| `knowledge_personal_memory_index` | `reachai-knowledge-service` | - | Rebuildable owner-hashed lexical/vector search projection; never canonical |
| `knowledge_personal_memory_index_event` | `reachai-knowledge-service` | - | Idempotent personal-memory projection consumption ledger |
| `control_ai_coding_task` | `reachai-control-service` | - | ReachAI-wide AI Coding task root |
| `control_ai_coding_task_artifact` | `reachai-control-service` | - | Generic contracted artifacts and domain apply results |
| `control_ai_coding_task_event` | `reachai-control-service` | - | Immutable AI Coding task events |
| `control_ai_coding_task_handoff` | `reachai-control-service` | - | One-time activation and short-lived task connection facts |
| `control_ai_coding_project_policy` | `reachai-control-service` | - | Per-project handoff activation and task-token TTL policy |
| `control_ai_coding_task_question` | `reachai-control-service` | - | AI Coding questions and user answers |
| `control_ai_coding_task_target` | `reachai-control-service` | - | Typed task targets and access scope |
| `control_business_user` | `reachai-control-service` | - | Control business user directory |
| `control_embed_chat_event` | `reachai-control-service` | - | Embed chat transcript |
| `control_embed_session` | `reachai-control-service` | - | Embed session state |
| `control_embed_token_revocation` | `reachai-control-service` | - | Durable Embed business-session revocation tombstones |
| `control_external_user_binding` | `reachai-control-service` | - | External user binding |
| `control_external_user_role_binding` | `reachai-control-service` | - | External user role binding |
| `control_page_action_event` | `reachai-control-service` | - | Browser page action event |
| `control_page_action` | `reachai-control-service` | - | Stable page action contract exposed through Control internal API |
| `control_page_analysis_finding` | `reachai-control-service` | - | Per-page read-only AI Coding analysis results |
| `control_project_page` | `reachai-control-service` | - | Canonical project page definition |
| `control_project_page_resource` | `reachai-control-service` | - | Page routes, components, APIs, permissions, config and test locations |
| `runtime_executable_debug_session` | `reachai-runtime-service` | - | Runtime executable debug session |
| `knowledge_file_info` | `reachai-knowledge-service` | - | Knowledge file metadata |
| `knowledge_document_import_job` | `reachai-knowledge-service` | - | Durable source/artifact and job state, server-captured replacement file identity, global active-file reservation and transactional cancellation; Knowledge owns all mutations |
| `knowledge_document_index_execution` | `reachai-knowledge-service` | - | Immutable vector manifests, operation/target snapshots, publication deadlines and exact replaced/deleted-file vector retirement progress |
| `knowledge_collection_lifecycle` | `reachai-knowledge-service` | - | Single creation intent, metadata publication and durable retirement of immutable physical collections; unknown creation outcomes remain reclaimable |
| `knowledge_document_artifact_lifecycle` | `reachai-knowledge-service` | - | Immutable object writes, reference publication and durable reclamation scoped to the owning storage backend |
| `runtime_guard_decision_log` | `reachai-runtime-service` | - | Runtime guard decision log |
| `runtime_interaction_event` | `reachai-runtime-service` | - | Runtime interaction event |
| `runtime_interaction_session` | `reachai-runtime-service` | - | Runtime interaction session |
| `runtime_project_workflow_execution` | `reachai-runtime-service` | - | Runtime project workflow executions, cross-instance idempotency keys, businessKey index, and OTLP trace snapshots |
| `runtime_workflow_checkpoint` | `reachai-runtime-service` | - | Runtime step-level workflow checkpoints for dynamic breakpoints (`interruptBefore` / `interruptAfter`), crash recovery, and Time-Travel state patching/forking |
| `runtime_execution_feedback` | `reachai-runtime-service` | - | Runtime execution-level user, developer, and CI evaluation feedback/score records |
| `runtime_workflow_conversation` | `reachai-runtime-service` | - | Runtime multi-turn workflow conversation variables (`conversation.*`) and bounded turn history scoped by `(scope_key, workflow_id, conversation_id)` |
| `knowledge_base` | `reachai-knowledge-service` | - | Knowledge base |
| `knowledge_hit_log` | `reachai-knowledge-service` | - | Knowledge retrieval hit log |
| `control_market_item` | `reachai-control-service` | - | Control marketplace item |
| `control_agent_skill` | `reachai-control-service` | - | Scope-keyed standard Agent Skill installation identity plus enforced PRIVATE owner / PROJECT scope / SHARED / PUBLIC visibility |
| `control_agent_skill_version` | `reachai-control-service` | - | Immutable package version, artifact digest, validation and compatibility snapshot |
| `control_agent_skill_review` | `reachai-control-service` | - | Human review decision for a standard Agent Skill package version |
| `control_agent_skill_market_source` | `reachai-control-service` | - | External Agent Skill search/transport/curated source catalog and explicit trust classification; contains no credentials |
| `control_agent_skill_market_import` | `reachai-control-service` | - | Immutable marketplace provider, public GitHub commit/path and digest provenance for a governed Skill import |
| `control_internal_auth_nonce` | `reachai-control-service` | - | Runtime→Control HMAC nonce anti-replay store shared by Control replicas |
| `control_mcp_call_log` | `reachai-control-service` | - | MCP 开放 call audit (current OUTBOUND callers; INBOUND is reserved for the frozen external-server design) |
| `control_mcp_client` | `reachai-control-service` | - | MCP 开放 client credential scoped to a single publication; terminal credential states are non-reversible |
| `control_mcp_employee_access` | `reachai-control-service` | - | Which MCP publication employees of one business system may use from their own AI tools (one per system) |
| `control_mcp_write_approval` | `reachai-control-service` | - | Approval request for a write-type tool call an employee's own AI tool made over MCP; the call runs only after approval |
| `control_mcp_publication` | `reachai-control-service` | - | MCP 开放 outbound publication aggregate with state machine and current revision pointer |
| `control_mcp_publication_item` | `reachai-control-service` | - | MCP 开放 draft publication item referencing a Capability or a published Workflow |
| `control_mcp_publication_revision` | `reachai-control-service` | - | MCP 开放 immutable tool-projection snapshot; the only source of truth for tools/list and tools/call |
| `control_platform_auth_provider` | `reachai-control-service` | - | Platform auth provider |
| `control_platform_auth_audit_event` | `reachai-control-service` | - | Non-secret audit for platform auth and high-risk runtime-user identity mapping changes |
| `control_platform_ai_connection` | `reachai-control-service` | - | Platform user AI delegation credentials and permission snapshots |
| `control_platform_ai_approval` | `reachai-control-service` | - | Encrypted, owner-reviewed platform AI action approvals |
| `control_platform_login_session` | `reachai-control-service` | - | Platform login session |
| `control_platform_permission` | `reachai-control-service` | - | Platform permission catalog |
| `control_platform_role` | `reachai-control-service` | - | Platform role |
| `control_platform_role_permission` | `reachai-control-service` | - | Platform role permission binding |
| `control_platform_user` | `reachai-control-service` | - | 企业人员主键与登录身份 |
| `control_personnel_version` | `reachai-control-service` | - | 目录和项目授权写入修订号 |
| `control_personnel_profile` | `reachai-control-service` | - | 企业工号与档案来源 |
| `control_personnel_identity` | `reachai-control-service` | - | 业务主体到人员的显式归属 |
| `control_personnel_unit` | `reachai-control-service` | - | 组织层级、岗位和团队 |
| `control_personnel_appointment` | `reachai-control-service` | - | 人员的组织与岗位任职 |
| `control_personnel_team` | `reachai-control-service` | - | 团队成员 |
| `control_project_access_rule` | `reachai-control-service` | - | 按任职和团队匹配的自动授权 |
| `control_project_suspension` | `reachai-control-service` | - | 人员在具体项目的授权暂停 |
| `control_project_grant_expiry` | `reachai-control-service` | - | 按直接授权 ID 记录到期时间 |
| `control_platform_user_role` | `reachai-control-service` | - | Platform user role |
| `capability_registry_project_credential` | `reachai-capability-service` | - | SDK registry credential |
| `capability_registry_enrollment_token` | `reachai-capability-service` | - | One-time SDK enrollment proof digest |
| `capability_internal_auth_nonce` | `reachai-capability-service` | - | Control-to-Capability internal HMAC replay ledger |
| `capability_registry_request_nonce` | `reachai-capability-service` | - | Body-bound project credential request replay ledger |
| `capability_scan_module` | `reachai-capability-service` | - | Capability scan module |
| `capability_scan_project` | `reachai-capability-service` | - | Capability project identity; non-null project_code is unique across registration and catalog writes |
| `capability_scan_project_tool` | `reachai-capability-service` | - | Capability scan project tool |
| `control_tool_acl` | `reachai-control-service` | - | Control tool ACL |
| `runtime_tool_call_log` | `reachai-runtime-service` | - | Runtime Tool call audit |
| `capability_tool_definition` | `reachai-capability-service` | - | Runtime Tool projection for governed Capability/API execution; not a product asset |
