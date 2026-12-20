---
name: reachai-capability-retrofit
description: Retrofit a business system connected to ReachAI and record structured AI transformation ledgers. Scan the codebase, confirm scope directly with the developer in conversation, declare SDK capabilities (Java, C#, Python, Node.js, Go or PHP) or curate OpenAPI contracts, run local tests, and report the transformation plan, excluded boundaries and capabilities via reachai_retrofit_record. Use when asked to open business capabilities to ReachAI, evaluate an AI retrofit plan, or update a ReachAI AI transformation record.
---

# ReachAI 智能化改造与 AI 改造记录

## 你在做什么

开发者直接在本对话（WorkBuddy、Codex、Claude Code、Cursor、TRAE 等）中向你提出业务系统的智能化改造诉求，例如“把查询应收款、新建销售退货单开放给 ReachAI”或“先帮我盘点财务模块有哪些接口适合开放，出一份改造评估方案存到平台”。

不需要任何网页前置派单或一次性领取码：**本对话就是唯一改造主场**；你在完成方案盘点或代码改造后，通过平台 MCP 工具 `reachai_retrofit_record` 向 ReachAI 汇报并沉淀一条结构化的 **「AI 改造记录」**，供团队审阅方案、核对实时契约状态并衔接上线。

所有写进代码和 ReachAI 的标题、方案摘要、说明均使用清晰的简体中文；能力 `name`、路径、枚举等技术标识保持英文原样。绝不在汇报内容、命令或备注中包含任何密钥、访问令牌或带凭据的地址。

## 平台工具

通过开发者已授权的 ReachAI 平台 MCP 连接操作：

- `reachai_retrofit_records`（只读）：读取项目的历史 AI 改造记录（或按 `recordCode` 读取单条详情及平台实时能力对账结果）。开始新一轮改造前建议先读一次，了解项目已开放过什么、之前明确排除过哪些高危操作。
- `reachai_retrofit_record`（汇报 / 更新）：新建或按 `recordCode` 更新本人提交的改造记录。
  - `stage="PLANNED"`：仅保存只读盘点评估方案（不动业务代码），供团队评审；后续实施代码后可传入同一 `recordCode` 升级为 `IMPLEMENTED`。
  - `stage="IMPLEMENTED"`：已完成代码声明或 OpenAPI 梳理后汇报完整方案、涉及能力、排除边界、修改文件与本地测试结果；SDK 项目在业务服务已重启在线时可设 `triggerSdkSync=true` 顺带触发签名 SDK 同步并拿到实时对账结果。

## 标准工作流

### 1. 先读上下文与盘点仓库（只读）

- 确认目标项目 `projectCode`（不确定时先调用 `reachai_projects_list` 查询），调用 `reachai_retrofit_records` 查看历史改造与排除边界。
- 扫描业务仓库，识别技术栈与已有能力声明（已开放的不要重复改造）。
- 按业务目标筛选候选操作：优先 Service 层（具备完整事务、租户与数据权限），其次 Controller 层。
- **严守不开放红线**（并将评估后刻意排除的邻近高危项整理进 `excludedItems`，写明不开放原因）：
  - 登录/注册/改密/令牌签发、系统配置、定时任务、框架内部接口；
  - 缺乏单据状态机保护的物理删除、批量删除、调账清库、无权限过滤的全量敏感数据导出。
- 准确判定读写与副作用级别（`sideEffect`）：
  - 只查不改标 `READ`；
  - 新增、修改业务数据标 `WRITE`；
  - 删除、作废、付款、发货、过账等不可撤回操作必须标 `IRREVERSIBLE`（拿不准时标高一级，绝不降级漏标）。

### 2. 在对话里直接与开发者确认范围

- 如果开发者明确要求“先只出一份评估方案记到平台上”，直接调用 `reachai_retrofit_record`（`stage="PLANNED"`）存档并告知 `recordCode`。
- 如果开发者希望直接完成代码改造：在当前对话中简明列出拟开放的能力（中文名、对应方法、只读/写/不可逆、是否要求员工本人身份）及拟排除的高危项，请开发者在对话里确认（开发者已经明确指定具体方法且无歧义时可直接实施）。**不要要求开发者去网页打勾。**

### 3. 实施改造与本地验证

- **SDK 代码声明项目（`mode="SDK_DECLARATION"`）**：
  - 按 `references/declarations.md` 中对应语言（Java / C# / Python / Node.js / Go / PHP）的规范添加能力声明与参数中文业务说明。
  - 写操作及涉及个人/部门数据权限的查询，务必设置 `businessIdentityRequired = true`，沿用原业务系统的真实员工身份与行级权限。
  - 只添加能力声明与必要的 DTO 字段说明元数据，不擅自改动原有业务逻辑、事务边界、权限校验或数据库表结构。
  - 运行最小必要的编译与单元测试；如实记录测试命令和结果（未运行则填 `NOT_RUN`，绝不编造 `PASS`）。
- **零代码 / 非 SDK 项目（`mode="OPENAPI_IMPORT"`）**：
  - 按确认的接口生成规范的 OpenAPI 3 文档（如 `docs/reachai/openapi.yaml`，仅含确认开放的接口，补全中文 `summary`/`description`，写操作标注 `x-reachai-side-effect: WRITE` 或 `IRREVERSIBLE`），引导开发者导入或通过平台 HTTP API 工具登记。

### 4. 向平台汇报 AI 改造记录并对账

- 调用 `reachai_retrofit_record` 提交：
  - `title`、`objective`、`stage`、`mode`、`clientTool`（如 `WorkBuddy`、`Codex`、`Claude Code`、`Cursor`、`TRAE`）；
  - `planSummary`：清晰说明本次改造方案、选型理由、员工身份与权限透传方式、写操作审批边界；
  - `capabilities[]`：逐项填写 `name`（SDK 声明名或 HTTP API `keySlug`）、`kind`、`title`、`description`、`sideEffect`、`businessIdentityRequired`、`sourceFile`、`symbol`、`httpMethod`、`path`、`designNote`、`risk`；
  - `excludedItems[]`：明确记录评估后不开放的高危或暂缓接口及原因；
  - `changedFiles[]`、`gitBranch`、`gitCommit`、`tests[]`；
  - 若开发者已用新代码重启业务服务，可传 `triggerSdkSync=true` 触发签名同步。
- **同一需求多轮补充**：开发者在同一轮对话里要求追加或微调时，务必传入上一次返回的 `recordCode`（及 `expectedRevision`）更新原记录，不要重复新建多条碎片记录。
- 检查工具返回的实时对账字段：
  - 若 `record.hasRiskDowngrade=true`（例如汇报写的是 `WRITE`，但实际代码漏标注解同步成了 `READ`），立即修正代码中的 `sideEffect` 声明并重新同步更新！

### 5. 收尾回复开发者

简明告知开发者：
1. 本次改造摘要（修改了哪些文件、开放了哪几项能力及读写级别、排除了哪些风险项、本地测试情况）；
2. ReachAI 改造记录编号（`recordCode`）与当前平台实时对账状态（`待同步` / `待核对` / `待开放` / `已上线`）；
3. 下一步只需打开项目详情的 **「AI 改造记录」** 页面，即可审阅方案、一键核对接纳新能力并发布到员工 AI 工具（MCP 服务）或编排 Workflow。
