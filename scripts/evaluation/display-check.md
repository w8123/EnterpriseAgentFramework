# 只读问数与展示项验收

使用 Python 3.10 或更高版本，从仓库根目录运行。脚本只读本地 UTF-8 JSON，向标准输出写入结果。它不会登录、取数、上传、改变授权或替输入文件证明真实性。原始证据留在业务方的受控环境内。

## 对照同一批展示项

```shell
python -B scripts/evaluation/display_check.py observations.json --inventory overview.json
```

1. 在项目的业务语义中读取完整概览。若用分页工具，将同一项目和修订的所有展示项合并，保留 `projectId`、`projectCode`、`revision`、`displayCoverage.total` 和 `displayItems`。缺口也要保留。
2. 按一个环境、项目、修订、助手版本、测试身份、模块及批次导出当前可调用的完整只读清单。使用专用测试身份分别验证普通权限、受限和撤权情形。隔离演练用 `FIXTURE`。只有真实身份下对照实际调用与业务系统后才用 `LIVE`。
3. 在同一数据快照上独立采集页面和调用回执。先按已确认的口径规范化期间、时区、对象、筛选、聚合、单位、精度和数值。对各组内容使用同一测试批次的保密随机密钥生成 HMAC-SHA256 摘要，保留 64 位小写十六进制。密钥和原始内容留在本地，避免直接对小范围数值做可枚举的散列。
4. 检查脚本向标准输出打印的 JSON 对照摘要，在本地复核可执行数、已验证数、页面登记、映射和分母。该输出仅作离线验收记录，不上传平台，也不能据此认定当前实时权限。

### 输入字段

- `observations.json` 是一个对象。顶层及 `grants`、`checks` 的每条记录须重复相同的 `projectCode`、`projectId`、`revision`、`assistant`、`agentVersion`、`environment`、`subject`、`scope`、`batch`、`mode`。三个数字字段用整数。身份使用 `anon-*` 假名。模块用模块标识，全项目用 `all`，未归属用 `~unassigned`。没有批次用空字符串。
- 顶层 `completeGrants` 必须为 true。两类记录均需 `displayKey`、`qualifiedName`、`path`、`contractHash`、`basisHash` 与绑定一致，有用法时还需 `usageKey`。保留原始回执对应的契约指纹，不得用今天的关系替换旧证据。
- `grants` 每项最多一条。仅 `allowed`、`readOnly`、`sourceReady` 均为 true 且单一直接映射仍有效时计入可执行。映射必须有业务词条、来源修订和依据，不能带公式。未获授权的展示项仍留在分母。
- `checks` 每个展示项的每个 `scenario` 一条，记录 `purpose`、`sourceRevision`、`status`、`complete`、`readOnly`、`realRead`、独立的 `trace` 和 `pageEvidence` 引用。只有 SUCCESS、完整、只读，且 LIVE 为真实调用时才可能计入。嵌套的 `page` 和 `receipt` 各含 `conditionsDigest`、`snapshotDigest`、`valueDigest`、`unit`。所有已采集场景均匹配才计入已验证。测试负责人还需核对计划场景均已采集，遗漏的场景无法从文件推断。

## 对比两轮同条件问题

```shell
python -B scripts/evaluation/display_check.py after.json
python -B scripts/evaluation/display_check.py after.json --before before.json
python -B -X utf8 -m unittest discover -s scripts/evaluation -p "test_display_check.py"
```

每轮一个数组。固定问题集、模型、工具配置、测试身份、已发布版本、授权清单、时钟和业务快照，只调整待验证因素。LIVE 要用 `runScopeDigest` 记录这些固定条件的摘要。授权变化单独成组。以下为格式示意。

```json
[
  {"case":"amount-01","mode":"FIXTURE","expected":"ANSWER","outcome":"ANSWER","source":"sales.amount","candidates":["sales.amount"],"checked":true,"elapsedMs":20,"calls":1},
  {"case":"amount-02","mode":"FIXTURE","expected":"CLARIFY","outcome":"CLARIFY","checked":true,"elapsedMs":10,"calls":0}
]
```

`expected` 和 `outcome` 使用 ANSWER、CLARIFY、ABSTAIN、DENIED、EMPTY，当次执行失败的 outcome 用 ERROR。仅在对照者检查来源、参数、字段、单位、数值或应当追问与拒答的依据后才置 `checked=true`。可回答问题的 `source` 是预期授权来源，`candidates` 按命中顺序记录。费用统一币种，缺少 `calls`、`tokens` 或 `cost` 时该项汇总留空。不能用候选命中率代替回答正确率。

首次启用前先在隔离项目保存基线和旧语义快照。按模块预览、回读，在有限范围复测后再扩展。若出现错误口径、越权、跨身份泄露或意外写入，立即停用相关路径并核对原始证据。恢复语义前以最新修订重新预览，已撤销的授权保持撤销。
