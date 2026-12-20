## 变更说明

<!-- 简述本次 PR 解决的问题、改动范围及核心实现。 -->

## 关联 Issue

<!-- 如适用，填写 Closes #<issue编号> -->

## 验证方式

<!-- 列出已运行的构建、测试、检查脚本或真机验证结果，并说明未验证的环境/业务条件。 -->

- [ ] 重要新功能已加入自动化测试，缺陷修复已提供回归测试或说明验证限制
- [ ] 后端对应 Maven 模块测试或编译通过（如涉及）
- [ ] 前端测试与 `npm run build` 通过（如涉及）
- [ ] 仓库架构 / 文档 / SQL 检查通过（`node scripts/verify-architecture.mjs`、`node scripts/docs/check-documentation.mjs`、`git diff --check`）

## 边界与安全自检

- [ ] 遵守服务与表所有权边界，未跨服务直接访问对方表/Mapper
- [ ] SQL 变更已同步更新 `sql/initV2.sql` 及升级脚本说明（如涉及）
- [ ] 文档、SDK 制品、内置 Skill 版本与本次改动保持一致（如涉及）
- [ ] 变更中不包含真实密钥、令牌、个人机器路径或敏感业务数据
