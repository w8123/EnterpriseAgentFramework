# 管理业务数据索引与重建向量

1. 用 `reachai_business_indexes_list`、`reachai_business_index_get` 和 `reachai_business_index_stats` 核对项目、租户、来源、字段和同步进度。检索只用于找候选。不得把调试摘要交给员工，员工应通过业务系统按当前身份回源。
2. 业务后端可经 SDK 声明结构。新声明等待管理员选择向量模型并分别授权同步和搜索。结构冲突时先比对定义。若用户要求从平台新建，用 `reachai_business_index_create` 创建空索引，记录仍从业务系统提交。只传检索必需的字段，不把凭据、完整业务表或个人敏感内容写进索引。
3. 通过 `reachai_business_index_search` 先检查已知业务编号，再用自然语言和过滤条件验证候选。编号不命中时检查发布状态和关键词字段。自然语言命中差时检查语义字段是否包含名称、用途和常用表达。
4. 使用 `reachai_business_index_failures` 区分临时故障与结构不兼容。临时故障排除后，按用户指定的业务 ID 用 `reachai_business_index_retry` 重试。字段错误需更正定义或由源系统提交更高修订。重试返回零条时核对最新状态。
5. 用户明确要求时才用 `reachai_business_index_rebuild` 重建。重建会消耗模型额度，新版本就绪前仍使用已发布版本。结果未知先读统计，避免重复发起。
6. 修改或删除用 `reachai_business_index_request_change` 申请本人审核，修改仅传变化字段，说明读写权限和重建影响。删除不可恢复，编码保留。只有对同一申请完成审批后才能用 `reachai_business_index_execute_approved_change` 执行。
