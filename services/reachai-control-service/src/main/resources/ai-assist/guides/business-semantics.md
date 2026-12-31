# 提取项目业务语义

> 验证情况按平台操作契约说明。业务口径、页面位置和数据源接入情况需要逐项核对当前仓库与平台记录。

先核对仓库、项目「{{projectCode}}」和用户选定的模块。用 `reachai_read`，将 `tool` 设为 `reachai_project_semantics_get`，在 `arguments` 中按 `projectCode`、`module`、`page` 分页读取，或用 `qualifiedName` 核对单项。先读词典，沿用已有标识，保留人工锁和裁决。

由开发者的 AI 编程工具在接入和增量改造时分析本地前后端源码、可用的 PRD 和开发者补充提示。用源码核实参数类型、枚举和调用条件，用产品资料核实名称、别称和口径。开发者负责语义质量。平台接收结构化结果并校验契约，无需上传完整资料。

## 静态核对

先按所选范围列出每个页面展示项，再匹配新旧接口。使用接入包的 `scripts/semantic_inventory.py scan` 从本地文件提取候选名，用 `preview` 比较完整语义快照与已接纳的返回结构。动态组件、复用组件、前端转换与聚合规则需继续追踪。检查旧能力的响应字段是否遗漏；返回声明为字符串时核实真实结构，不能用字段注释代替取值验证。

1. **从页面反查调用链**。从实际菜单、路由、页面组件和筛选控件找到 API 请求封装，再追到 `Controller → Service → Mapper/SQL → VO/Enum/Dictionary`。用 `reachai_project_business_resources_get` 按项目和 `subjectType=PAGE` 分页核对页面。将已登记页面的 `qualifiedName` 写入 `pageLocations[].pageKey`，保留 `breadcrumb`、`cardTitle`、`operationGuide` 等页内信息。平台按标识解析最新名称和路由。未登记位置可填 `routePath` 或导航路径，不猜测页面标识。发现标识失效或路由冲突时先核对来源。纯后端项目可以省略页面信息。
2. **拦截伪只读 GET**。禁止仅凭 `GET` 或方法名判断只读。沿调用链检查 Service 辅助方法、SQL 和 RPC。只要任一分支执行 `insert`、`update`、`delete`、`executeUpdate`，或改变状态、发布消息、触发异步任务，就不得将该接口作为只读能力开放，严禁试调。
3. **用同一 Controller 的概览 VO 校准图表指标**。趋势、时序、排名、对比接口若返回 `ChartLineVO`、`SeriesVO` 等通用结构，从同一控制器的概览或卡片 VO 核对具名字段和口径。对照前端选项与后端枚举、分支，确认 `indexCode`、`metricType`、`type`、`dimension` 等参数的取值。项目共享的名称、别名、定义与编码统一登记在词典。用 `cards[].termKeys` 引用已有或同批上报的 `glossary.key`，每卡最多 200 个。参数的 `argHints[].termKey` 可继承该词条的对象型 `codeMapping`。仅接口专用的编码填入 `argHints[].codeMap`，它将覆盖该参数的词典映射。未收录的接口特有指标与俗称保留在 `coveredMetrics`。
4. **核对门户板块与真实数据源**。逐个查明板块、页签对应的后端服务和数据表。尚未接通后端数据源的板块仍要写入 `domains`，标记 `status: "UNCONNECTED"`，在 `summary` 说明缺口。禁止用其他板块的局部引用或相邻指标冒充该板块的权威数据。

## 业务对象与跨接口关联

1. 跨模块归并同一业务事物，在 `objects` 中登记稳定的 `key`（如 `product`、`warehouse`、`safety_event`）、名称、别名和有业务意义的 `identifiers`。每个标识写明 `key`、`name` 和用途。事件的内部主键 `id` 和业务编码 `eventNo` 分开登记。只在特定范围内用于查询的名称键（如 `quotaName`）标记 `lookupOnly: true`。不照搬全库表结构，不上传业务明细。
2. 从页面点击跳转、详情抽屉、下拉联动追踪上游响应到下游请求，再用 Controller、Service 和 Mapper/SQL 的查询条件核对。只有前后端证据一致时才在卡片或对应的 `usages` 上建立关联，附上可定位的 `evidence`。禁止按字段同名或类型相同推断。
   - 上游 `provides` 写响应 `path`（如 `data.list[].eventNo`）、`object`、`identifier`，用行内相对路径 `labelPath` 标明供用户辨认的名称。流水、附件等共用 `biz_type + biz_id` 的多态字段必须同时给出 `whenField` 和按实际类型填写的 `whenValue`，只在类型匹配时提取。
   - 下游 `accepts` 写契约参数 `parameter` 和完全相同的 `object`、`identifier`。数组入参标记 `multiple: true`。按标识查询用 `relation: "IDENTIFIER"`，依赖局部范围的关联用 `relation: "SCOPED_LINK"` 并说明范围。特定用法可覆盖同名参数的卡片声明，不能绑定该用法的固定参数。
3. 列表或概览已有统计时，在 `fieldSemantics` 标明统计对象 `object`、粒度 `granularity` 和口径 `note`。例如 `eventsCorrection.rectifying` 表示每个事件的整改中措施数，核实并注明关联总数为 0 表示无关联记录，不能推断为全部完成。口径和粒度足以回答时可省去明细查询。

## 指标、分析视角与时间口径

从所选模块的报表、筛选条件和图表系列追到后端响应、查询与聚合逻辑。对照 PRD 和开发者补充说明核对分子、分母、单位、时间和统计对象。沿用同一套词典、业务对象和语义卡。以下片段仅示范格式。

```json
{
  "glossary": [
    {"key":"shipped","term":"发货量","category":"METRIC","definition":"当月实际发出的商品件数","unit":"件","measureKind":"FLOW","changeMode":"RELATIVE_PERCENT","polarity":"HIGHER_BETTER","objectKeys":["product"],"targetTermKey":"plan","evidence":["docs/shipping.md#monthly-plan"]},
    {"key":"plan","term":"计划发货量","category":"METRIC","unit":"件","measureKind":"FLOW","objectKeys":["product"]}
  ],
  "objects": [
    {"key":"product","name":"商品","identifiers":[{"key":"id","name":"商品编号"}],"perspectives":[{"key":"delivery","name":"交付","aliases":["履约"],"metricKeys":["shipped","plan"]}]}
  ],
  "cards": [
    {"qualifiedName":"shop:shipments","assetKind":"BUSINESS_METHOD","evidence":["src/ShippingReport.java","src/Delivery.vue"],
     "fieldSemantics":[
       {"path":"data.items[].quantity","termKey":"shipped","object":"product","unit":"件","timeGrain":"MONTH","timeScope":"PERIOD","timePath":"month","scopePath":"productId","labelPath":"productName"},
       {"path":"data.items[].planned","termKey":"plan","object":"product","unit":"件","timeGrain":"MONTH","timeScope":"PERIOD","timePath":"month","scopePath":"productId","labelPath":"productName"}
     ]}
  ]
}
```

1. 在 `glossary` 给 `METRIC` 记录原始单位、定义和适用对象 `objectKeys`。核实后再填度量类型 `measureKind`（流量 FLOW、存量 STOCK、比率 RATIO）、变化方式 `changeMode`（百分点 PERCENTAGE_POINT、相对百分比 RELATIVE_PERCENT、绝对差 ABSOLUTE）和方向 `polarity`（HIGHER_BETTER、LOWER_BETTER、NEUTRAL）。不得把前端格式化后的百分比单位套在原始小数上。仅在明确目标来源、适用范围和可比性后，给实际指标添加指向另一 METRIC 的 `targetTermKey` 和关联依据 `evidence`。不得假设目标为 100%、上期数或行业均值。
2. 根据报表或业务文档中已核实的分析视角，在 `objects[].perspectives` 记录稳定 `key`、`name`、`aliases` 和相关的 `metricKeys`。在业务方法或 HTTP API 已接纳的只读卡片上，用 `fieldSemantics[].termKey` 绑定含义固定的数值字段。每个字段或所在卡片须有依据。字段含义随编码变化时，在用法与口径说明中记录限制，禁止推断动态编码并强行绑定。
   对照页面选项、后端分组、筛选和响应标识逐字段核实统计范围。有明确业务对象时必须写 `fieldSemantics[].object`，包括请求已限定单个对象而响应只有一个汇总值的情况。总体、全网汇总可以省略。词典 `objectKeys` 只限定适用范围，即使只有一项也不得据此推断对象。上例按商品分行统计，同一接口的全店发货量应单独核实。
3. 逐字段核对 `timeGrain`（DAY、MONTH、QUARTER、YEAR）和 `timeScope`（当期 PERIOD、累计 CUMULATIVE、期末 END、滚动 ROLLING）。尽量提供同一结果行内的 `timePath`，或契约中确实限定该期的非敏感标量入参 `timeArg`，如 `body.yearMonth`。同时提供时两者应指向同一期间。用同一行中的 `scopePath` 标明实体编号，`labelPath` 标明展示名。仅当同一条业务记录中明确登记了异动原因文本时才填 `reasonPath`，如 `review.reason`，禁止从同期趋势或其他记录推测。行内路径都相对数值字段所在对象，不跨行，不含数组。缺乏口径或范围依据时只写已核实的信息，不将累计、存量或比率跨期相加。
4. 先回读已有词条、对象和卡片。变更视角或字段时分别提交该对象完整的 `perspectives` 或该卡完整的 `fieldSemantics`，保留仍有效的项。变更目标关联时提交新依据，确认解除时传 `targetTermKey: null`。契约变化时一并核对并重报卡片已有的 `accepts`、`provides` 和指标字段，明确清空的数组传 `[]`。平台固定 `ioContractHash`，不要复制旧摘要。

上报后检查 `metricObjectChecks`。按 `qualifiedName`、`path`、`termKey` 回读对应字段。遇到 `FILLED`，复核同一行的 `scopePath` 与卡片无条件 `provides` 对应的对象。结果为数组时，行指数组元素，无数组时从响应根取相对路径。遇到 `VERIFY_OBJECT`，核对实体编号、条件分支和用法是否冲突。遇到 `VERIFY_SCOPE`，核实是否限定具体对象。只在证据明确时补报完整字段数组，合法的全局统计无需修改。`truncated=true` 时核对本批全部字段。证据不足时报告缺口，不重复上传相同内容，不要求用户逐项配置。

## 一个接口的不同用法

按真实页面选项或调用分支提取 `cards[].usages`，不为问法复制接口或枚举所有参数组合。下面是同一订单查询接口的两种用法，值仅作格式示例。

```json
{
  "qualifiedName": "shop:orders",
  "assetKind": "BUSINESS_METHOD",
  "summary": "按月查订单",
  "usages": [
    {"key":"open","title":"待处理订单","aliases":["待办订单"],"fixedArgs":{"status":0},"requiredArgs":["month"],"evidence":[{"path":"src/orders.ts","symbol":"listOpen"}]},
    {"key":"closed","title":"已完成订单","fixedArgs":{"status":2},"requiredArgs":["month"],"evidence":[{"path":"src/orders.ts","symbol":"listClosed"}]}
  ]
}
```

每个用法有稳定 `key`、业务 `title` 和 1–8 条 `evidence`。用 `description` 说明适用范围。只在 `fixedArgs` 中填该用法确定的选择条件，按原类型保留数字、布尔值和字符串。还需根据上下文或询问确认的参数填入 `requiredArgs`，两者不能重复。禁止把用户身份、示例记录 ID 或当前日期写成固定条件。名称取自已接纳的调用契约。缺少依据时上报缺口。

每张卡最多 64 个用法。按 key 合并，同 key 提交完整用法。省略或空数组保留旧用法。明确停用后先读该卡的 `revision`，提交 `revision` 和 `removeUsageKeys`，不可同时更新相同 key。契约变化后重新核实受影响的用法再上报，`contractHash` 由平台计算。不要复制旧哈希。

## 授权上报与回读

另用 `reachai_project_semantics_get` 传 `displayInventory=true` 分页读取项目展示项。不同项目、修订或不完整的分页不得拼接。用 `reachai_write_draft`，将 `tool` 设为 `reachai_project_semantics_upsert`，在 `arguments` 中提交 `projectCode` 和一个模块的变化项。先传 `preview=true` 和当前 `expectedRevision`，核对差异、锁和分歧后按授权以相同修订关闭预览提交。写入直接生效，每批至多 150 张卡和 150 个展示项。预览失败不能跳过预览直接写入。

- `displayItems` 按页面、稳定组件、用途和口径保留唯一项，先列未映射、模拟、静态、待核、冲突和计算项。直接取值的 `MAPPED` 项附 `sourceRevision`、`termKey`、`evidence`，在 `bindings` 中指向同一只读能力的具体 `qualifiedName`、`path`、可选 `usageKey` 和参数来源。不能根据同页共现或字段同名推断。非直接换算、缺少可验证的结构化契约时保留缺口。删除只能提交明确的 `{ "key":"obsolete", "deleted":true }` 和项目修订号。读取 `skippedLockedDisplayItems`，分开汇报已映射、已获授权、真实回执已对值。

- `domains` 填写 `key`、`name`、`status`。用 `pageKeys` 引用最多 64 个登记页面，未登记位置另填 `pageRoutes`。核实数据源已接通后才标为 `CONNECTED`。`glossary` 用 `key`、`term`、`aliases`、`category`、`codeMapping`、`definition` 记录术语与编码。
- `cards` 仅绑定已有 `qualifiedName` 与 `assetKind`。除上述指标、参数和页面位置外，填写 `domainKey`、`summary`、`fieldSemantics` 的单位和计算口径、`caveats` 的分页或截断边界。`evidence` 仅记录相对路径、符号和行号，禁止上传凭据、业务明细和源码全文。
- 仅在证据冲突时提交 `OPEN` 的 `disputes`。给出稳定 `id`、`module`、`title`、通俗的 `question`、`evidence` 和至少两个含 `key`、`label`、`effect` 的选项。前后端传参、标识含义或指标口径冲突时，在 `qualifiedNames` 列出受影响能力。平台在人工裁决前暂停这些能力的对象和指标字段绑定。

每批后或结果未知时先回读，核对 `skippedLockedCards`、词条引用、登记页面标识和已裁决项，续传只补缺项。分歧的裁决、词条定义替换和能力注意事项联动由维护人员在管理端预览确认。汇报覆盖范围、未接入板块和待确认问题。不要更改业务代码、发布状态或权限。
