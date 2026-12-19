# 管理业务索引与重建向量

1. 用 `reachai_business_indexes_list`、`reachai_business_index_get` 和 `reachai_business_index_stats` 核对索引定义与实际记录。检索异常时先区分数据未推送、定义不匹配和向量待重建。
2. `reachai_business_index_create` 创建空索引，业务记录仍需业务系统推送。`reachai_business_index_rebuild` 会按当前定义重建向量。只在用户要求对应操作时执行，结果不明先查列表或统计。
3. 修改或删除用 `reachai_business_index_request_change` 申请审核。修改仅传变化字段并说明对检索的影响。删除会移除全部记录且无法恢复，必须确认目标和删除意图。
