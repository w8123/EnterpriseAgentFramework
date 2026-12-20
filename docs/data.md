# 数据与模型

## 知识库

Knowledge 服务拥有知识库、文件、切片段落、解析工件与检索投影；Runtime 消费结构化证据并生成带依据的回答。知识库详情提供资料管理或外部连接、检索验证、使用与质量、设置。操作步骤见[创建知识库](developer/knowledge-base.md)。

| 设置 / 类型 | 语义与边界 |
| --- | --- |
| 本地知识库（`LOCAL`） | 平台托管文档上传、Docling / 文本解析、切片与 Milvus 向量索引，支持按文件名、文件类型、文件 ID、知识库编码、元素类型、章节路径与标题做 `AND` / `OR` 元数据过滤；向量模型与物理集合维度在创建后锁定 |
| 外部知识库（`EXTERNAL`） | 原生对接 **RAGFlow、腾讯 ima、Dify** 外部知识源（`external_provider`、`external_config` 与加密 `external_secret`），无需搬迁既有文档即可按统一证据结构供 Agent 与 Workflow 检索 |
| 可见范围（`PROJECT` / `WORKSPACE` / `SHARED`） | 以知识库为单位隔离可见与写入范围：`PROJECT` 限定所属项目并支持同项目 Workflow `KNOWLEDGE_WRITE` 写入；`WORKSPACE` 在工作区内共享检索；`SHARED` 全局共享检索 |
| 节点检索覆盖 | Workflow `KNOWLEDGE_RETRIEVAL` 节点显式参数优先，其次取知识库设置，最后取服务默认值 |
| `REQUIRED` 证据策略 | 无命中是明确的业务结果，Workflow 走无证据分支、单步知识问答直接返回无依据说明，严禁模型无中生有猜测 |

### 设置修订与权限隔离

设置页与平台 AI 工具共用 `/api/knowledge/bases/{kbCode}/settings-context` 读取整份设置及修订，再通过 `settings-if-unchanged` 原子保存基本信息、可见范围与所属项目、重排模型引用及切分／检索参数（保存设置不自动重解析既有文件）：

- Control 校验当前与变更后资源的读取与写入范围（`SHARED` / `WORKSPACE` / `PROJECT`），在删除或变更范围前通过 Runtime 核实发布版及 Agent 仍固定的工作流版本。存在发布引用时阻止删除，范围变更不可使已有发布引用失去检索权限或使 `KNOWLEDGE_WRITE` 失去同项目写入条件，修改重排模型引用另需目标启用模型的读取权限与匹配类型；
- Knowledge 在短事务行锁内核对修订、行 ID、业务编码和不可复用的物理集合身份，并锁定 `embeddingModelInstanceId` 防止跨维度污染已有向量集合；
- 切片正文更新先写入候选向量，再核对文件代次、段落和旧向量并在同一事务中发布正文、标题、启用状态和向量引用，登记旧向量回收。并发修订冲突需重新读取。重新解析和手动重试替换任务须先核对预览再确认入库。

### 检索范围与验证口径

普通工作流使用 Runtime 签名传递的可信执行项目。当前内部身份使用默认工作区。工作区库和项目库都要求该工作区和可信项目，项目库还要求与所属项目一致。新建快捷问答工作流将服务端解析的库 ID 固定到检索节点，执行时在返回前复核。已有只含编码的工作流保留原配置，未自动补写 ID。SDK 授权检索继续走独立的固定绑定校验。

本地关键词候选优先匹配完整查询，再比较分词命中并按稳定顺序截取。向量召回会有限扩充候选以容纳停用和过滤项，仍可能漏掉候选池外的内容。混合权重按总和归一化，零权重通道不调用，两路不能同时关闭。召回下限与排序分分别计算。远端供应方独立检索和评分。

开启记录时，一次检索命中多段会写多条明细，无候选时按库记录未命中。问题文本超过 1024 个字符时截断留省略号。服务异常不按正常零命中计入。命中不等于模型采用证据，也不能直接换算为回答正确率。

管理端与平台 AI 的知识库目录、文件、切片、统计、命中分析和检索测试统一收口在 Control `/api/knowledge/**`，并经统一 `KnowledgeInternalAuthFilter` 签名的 `/internal/knowledge/console/**` 访问 Knowledge；Runtime 执行检索亦经 `WORKFLOW_KNOWLEDGE_RETRIEVAL` 服务 HMAC 访问 `/internal/knowledge/retrieval/query`。Java 业务代码经 `ReachAiResources.search(...)` 的项目签名调用仅限已授权的本地知识库，不开放外部知识源。

## 解析、索引与回收

文件先校验类型和大小，再经选定 Provider 解析。Docling 解析失败、部分输出或无可索引文本不会静默降级成另一套解析器（知识服务同时向 Runtime `DOCUMENT_EXTRACT` 节点提供无持久化的二进制 PDF / Office / 图片解析接口）。段落保留来源定位，重新解析完整成功后才替换原文件。

- 外部向量与对象写入前独立登记执行任务、物理集合和准确向量清单，发布事务复核任务、租约、文件代次与截止时间。
- 重新向量化生成新主键，发布新引用与登记旧主键回收在同一事务内完成，不按 `fileId` 猜测历史向量。
- 集合、文件和 S3/MinIO 工件退场保留持久化回收意图：按准确物理身份与对象 key 清理未完成分片、版本正文和删除标记，不扫描全桶，仍被已发布内容引用时自动退避。
- 未知远端写入持续复查，不因单次查询为空或固定等待时间认定迟到写入已结束。

具体实现从 [KnowledgeBaseLifecycleService](../services/reachai-knowledge-service/src/main/java/com/enterprise/ai/service/impl/KnowledgeBaseLifecycleService.java) 和 [DocumentIndexExecutionStore](../services/reachai-knowledge-service/src/main/java/com/enterprise/ai/pipeline/document/job/DocumentIndexExecutionStore.java) 进入。

## 个人记忆

Control 的个人记忆、双层分组（个人层 / 项目层）与 outbox 是长期唯一事实源；Knowledge 只提供可删除和重建的检索投影，召回后仍回读 canonical 记录核验当前所有者、有效状态和删除结果。

- 平台用户使用 `/api/me/memories/**`（平台登录会话），业务员工使用 `/api/embed/memories/**` 或员工个人页／员工 MCP（按已验证的业务系统身份域隔离，旧记录保留在 `LEGACY` 域不自动混用）。
- 经过双方会话验证码确认（或管理员登记核验依据代办）的跨业务系统关联账号，可在嵌入对话和员工 MCP 中共享读取有效关联账号的**个人层**记忆（项目层记忆永不跨系统召回），解除关联或账号失效立即停止跨系统读取。
- 合规跨域擦除由 Control 统一编排各数据域执行，遇到身份域冲突时保留目标并停止盲目自动重试，Legal Hold 与保留策略不可被缓存绕过。

## 业务索引

业务系统通过六语言 SDK 签名推送结构化业务对象摘要（`indexUpsert` / `indexBatch` / `indexDelete`，统一走受项目凭证保护的 `/api/knowledge-ingress/projects/{projectCode}/biz-index/{indexCode}/**`）。业务索引支持绑定所属项目（`projectCode`），并在已有同步记录后锁定向量模型以保证集合维度一致。**索引文本仅用于发现候选对象，绝不作为数据授权依据**：Runtime 消费前必须携带当前已验证员工身份回调业务系统的 `businessIndexResolver` 实时回源读取真实记录，由宿主校验租户与行级权限并返回授权作用域；回源失败、版本失效或无权访问时绝不以历史索引文本兜底。公共契约维护在 [ai-runtime-contract](../shared/ai-runtime-contract) 与各语言 SDK 的业务索引模块中。

## 模型

Model Gateway 以 `model_template`（发布目录与创建模板）、提供商账号（平台级受保护凭据，支持实时探测供应商模型列表与批量接入）和 `model_instance`（稳定运行实例 ID，区分全局与项目作用域）为核心。

- 官方目录同步先生成快照与候选，校验通过后再更新模板目录；抓取异常保留可解释状态，不用残缺数据覆盖有效目录。
- Chat、流式对话、Vision 多模态（`image_url`）、Embedding、Rerank、OCR、TTS 和 ASR 统一经过带请求体签名与防重放的 Model Gateway。Workflow 与 Agent 发布时固定模型实例引用，实例停用或缺失时明确报错；读取接口对密钥一律掩码，上游 HTTP 报错只返回安全诊断分类，不回显供应商原始错误正文。
- **Token 用量与费用核算**：Runtime 记录每次模型调用的 Prompt / Completion Token 及执行路由类型（模型推理、直达固定流程、普通对话），结合模型单价配置在「AI 使用情况 · 费用」按项目、助手与路由统计成本与推理/流程耗时对比；主动感知等后台归纳调用不计入业务对话费用。接口与实现详见 [Model 服务](../services/reachai-model-service/README.md)。
- Model 服务在 `model_invocation` 逐次记录实例、请求分组、来源、计量单位与估算费用，不保存请求正文和媒体文件。`model_project_limit` 保存项目限额。使用方法见[模型中心](developer/model-setup.md#用量与限额)。
- Control 使用 `reachai.media.directory` 保存 SDK 临时文件，默认目录为 `./data/project-media`，多副本需使用专用共享卷。15 分钟后拒绝读取，清理任务每五分钟回收过期文件。不要将该目录公开托管。
