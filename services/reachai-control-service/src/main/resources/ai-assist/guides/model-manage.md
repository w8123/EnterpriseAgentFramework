# 配置模型与测试连接

1. 用 `reachai_models_list`、`reachai_model_get` 确认实例和所属项目，按需查看 `reachai_model_templates_list` 和 `reachai_model_catalog_status`。区分供应商目录、已配置实例和实际连通性。
2. `reachai_model_test` 会向已保存的实例发起真实请求并消耗调用额度。需要验证连接时才测试，报告具体实例和结果。不要把密钥放进对话、诊断材料或结果摘要。
3. 用 `reachai_model_request_change` 提交用户要求的配置变更。申请后报告待审核状态，待生效后再回读实际配置。
