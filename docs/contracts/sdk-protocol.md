# 业务系统 SDK 接入协议

本文描述 SDK 与 ReachAI 当前使用的语言无关 HTTP/JSON 接入协议。接口归属与认证入口见[公共路由](public-routes.md)；接入步骤与业务身份要求见[系统接入](../integration.md)。协议描述现有行为，不表示所有语言 SDK 已实现所有功能。

业务系统通过 Control 公共入口注册和同步能力；Capability 拥有项目、来源、业务方法及其接纳状态。Runtime 使用已接纳的业务方法和固定版本，能力投影再调用业务实例。宿主负责执行自身数据权限和事务校验。语言、类名或框架不改变项目和能力的业务身份。

## 版本兼容

[业务 SDK 版本记录](../developer/sdk-releases.md)使用 `protocol: 1` 标识当前接入协议，与[跨语言测试向量](../../shared/ai-runtime-contract/src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json)对应。这个数字用于分发清单，不新增握手、签名字段或调用权限。心跳的 `sdkVersion` 描述实际安装的包版本。六种 SDK 均在心跳中显式上报 `metadata.sdkLanguage`。接入向导只统计与所选语言匹配的在线实例，缺失或无法解析的语言不能证明接入。

平台与 SDK 按同一份协议校验字段、签名输入、错误语义和注册对象的指纹。变更时同步更新分发包与跨语言测试向量，在测试项目复验当前 SDK 的注册、心跳和只读调用。

## 生命周期和来源

| 方向 | 方法和路径 | 内容 |
| --- | --- | --- |
| 平台控制台 → ReachAI | `POST /api/platform/registry-enrollments` | 签发一次性接入令牌并创建待接入项目，或为已有待接入项目补发令牌 |
| 宿主 → ReachAI | `POST /api/registry/projects/register` | `projectCode`、`name`、`baseUrl` 等，多微服务时带 `metadata.serviceCode`。首次使用 `X-ReachAI-Registry-Enrollment-Token`，后续使用项目签名 |
| 宿主 → ReachAI | `POST /api/registry/projects/{projectCode}/instances/heartbeat` | 实例 `instanceId`、`baseUrl`、`sdkVersion` 和 `metadata`。多微服务时带 `metadata.serviceCode`、`metadata.contextPath` |
| 宿主 → ReachAI | `POST /api/registry/projects/{projectCode}/instances/offline` | 请求体提供 `instanceId`，按项目签名 |
| 宿主 → ReachAI | `POST /api/registry/projects/{projectCode}/capabilities/sync` | `syncId`、`source`、完整 `capabilities` 清单，可选 `httpApis` 和顶层 `serviceCode` |
| ReachAI → 宿主 | `POST /reachai/registry/capabilities/sync` | 验证项目签名后扫描并同步；响应提供 `instanceId`、`capabilityCount`、`httpApiCount`、`registryResponse` |
| ReachAI → 宿主 | `POST /reachai/capabilities/{capabilityName}/invoke` | `X-ReachAI-Invocation-Token`，请求体为业务参数对象，成功响应是业务方法实际返回值 |
| ReachAI → 宿主 | `POST /reachai/capabilities/{capabilityName}/revisions/{implementationRevision}/invoke` | 业务规则修订绑定到调用令牌，宿主在执行前核对本地方法的修订 |
| 宿主浏览器 → 宿主 | `POST /reachai/embed/token` | 业务登录态解析与短期令牌 broker，浏览器只提交页面上下文 |
| 宿主 → ReachAI | `POST /api/embed/token/exchange`、`POST /api/embed/token/business-session/revoke` | 项目签名及正文签名；业务身份、会话绑定和退出撤销 |

签发请求必须提供 `projectCode`，可提供 `name`、`environment`、`owner`、`visibility`、`baseUrl`、`contextPath` 和 `sdkLanguage`。`sdkLanguage` 可选 `java`、`csharp`、`python`、`node`、`go` 或 `php`。控制台创建项目时传 `createOnly: true`，编码已存在时返回 409。补发时提交项目编码和 `projectId`，记录已更换或注册成功时返回 409。Control 通过 `POST /internal/capability/registry/enrollments` 委托 Capability 签发，平台 AI 连接经本人按项目编码审批后也使用同一签发入口。补发成功后，该项目此前未使用的接入令牌失效。签发响应中的令牌有效期为 72 小时，可成功使用一次。

项目列表和详情通过 `sdkRegistrationStatus` 表示 SDK 注册状态，`PENDING` 表示待接入，`REGISTERED` 表示已注册，状态和 `sdkLanguage` 都允许为空。令牌必须绑定具体项目 ID。SDK 首次注册只消费项目编码和 ID 都匹配的有效令牌。找不到对应待接入项目时拒绝注册，不能通过注册接口新建项目。成功后将对应待接入项目更新为 `REGISTERED`，项目标识保持一致。

首次注册的响应包含 `appKey`、`appSecret`，后续注册使用现有凭据签名。凭据需要受保护的持久存储。首次响应丢失或写入失败时，核实项目状态和凭据存储，并按凭据恢复流程处理。

### 单项目多微服务（协议 v1）

同一门户的 `common`、`hr`、`quality`、`safety` 等独立服务可共用一个 `projectCode`、嵌入助手、MCP 入口和项目业务语义词典。所有 Java Starter 使用相同的 `reachai.project.code`。仅首个服务消费一次性 `enrollment-token`，其余服务从受保护的环境变量或凭据存储取得同一项目的 `appKey`、`appSecret`，签名注册。

每个服务设置唯一、稳定的 `reachai.project.service-code`，如 `quality-service`。去除首尾空白并转小写后须匹配 `[a-z0-9][a-z0-9._-]{0,63}`。同一服务的副本共用 `serviceCode`，各自使用不同的 `instanceId`。单服务省略或留空该配置，按单服务模式同步。

- **注册与心跳**。子服务向已注册项目提交 `metadata.serviceCode` 时，平台仍校验项目签名。项目保留非空 `name`，已有 `baseUrl` 时连同原 `contextPath` 一并保留。多服务项目还保留已有的负责人和可见性。每个服务分别配置 ReachAI 可达的 `reachai.project.base-url` 和 `reachai.project.context-path`，通过心跳报告实例地址和路径。
- **环境**。同一项目使用同一个 `environment`，去除首尾空白并转成小写。待接入项目未指定环境时，首次注册可确定环境。此后即使实例全部下线也不能改环境或切换服务模式。另一环境使用独立项目。
- **方法调用**。分区项目只选已接纳修订所绑定服务的在线实例。方法声明了 `implementationRevision` 时，实例心跳中的 `methodRevisions` 还须包含该方法的相同修订。没有匹配实例时返回不可用。业务方法未提供 `contextPath` 时在接收声明时继承项目路径，空串表示根路径，人工接纳沿用快照里已确定的路径。
- **来源分区**。Capability 按 `serviceCode` 判断快照重复、替代待处理候选、识别业务方法缺失或删除，并核对 `STARTER_MVC` 清单。`httpApis[].sourceKey` 使用 `mvc@<serviceCode>:` 前缀。一个服务的同步不会删除其他服务的业务方法或 HTTP API，也不会使其来源失去确认。
- **平台回调**。平台为每个不同的 `serviceCode` 选择心跳最新的在线实例，按实例 `baseUrl` 和 `metadata.contextPath` 拼接 `POST /reachai/registry/capabilities/sync` 的目标地址。路径字段缺省时沿用项目路径，空串表示根路径。平台逐个核验回执中的项目、实例及业务方法和 HTTP API 数量。多目标结果在 `businessResponse.services` 保留明细，并汇总 `serviceCount`、`capabilityCount`、`httpApiCount`。单目标响应结构不变。

### 来源清单与指纹

首次成功的注册、心跳或签名来源同步在同一项目行锁下确定服务模式。后续注册、心跳和清单须保持该模式，实例不能改属其他服务。诊断只做预览，不确定服务模式。未配置分区时，业务方法清单覆盖整个项目。启用分区后，每次提交本服务的完整清单。扫描失败或清单不完整时不能发送空清单冒充成功。`@ReachCapability` 的稳定名在整个 `projectCode` 内唯一，不同 `serviceCode` 声明同名的活跃业务方法会被拒绝。`serviceCode` 不写入业务方法的 `metadata`，不改变方法指纹。

`metadata.assetType` 明确为 `BUSINESS_METHOD`，具体注册结构以 [RegistryContracts](../../services/reachai-capability-service/src/main/java/com/enterprise/ai/agent/registry/RegistryContracts.java) 和 [参数定义](../../services/reachai-capability-service/src/main/java/com/enterprise/ai/agent/capability/catalog/tool/definition/ToolDefinitionParameter.java)为准。能力声明包含读写影响、身份要求及输入参数。能力同步遵循项目接纳规则，Agent 登记直接写草稿。只有 Workflow 登记支持 `apply=false` 预览。

`syncId` 在项目内唯一。同号重试必须与首次的环境、分区、规范化内容和接收模式一致，返回原回执（含当时的 `applied` 和 HTTP 统计），不刷新来源、快照或报告次数。新号上报时，只有相同分区和模式的最新快照内容相同且未回滚才复用，刷新来源和报告，返回原快照编码及 `applied=0`。客户端校验项目、有效快照编码和接收数量，不能要求返回编码与请求号相同。Java Starter 还核对项目 ID 为正整数、`httpApis.supported` 为真，以及 HTTP API 接收数和观察数，包括显式空清单。手动同步或回调收到不合格回执时报告失败，启动同步按成功心跳次数退避重试。

`httpApis` 省略表示本次不提供清单，保留该范围内的旧绑定并标为未确认。`httpApis: []` 表示清单完整且为空，移除该范围内的旧绑定。多微服务项目应为每个服务配置分区，未分区的 `STARTER_MVC` 同步仍按项目清单处理。其他框架使用 OpenAPI 导入，不能伪报为 Spring MVC 来源。业务方法和 HTTP API 是独立资产。

实例心跳可在 `metadata.methodRevisions` 提供完整的可执行版本路由，格式为方法编码到 `implementationRevision` 的 JSON 对象。例如 `{"order.quote":"policy-v2"}`。完整清单中缺失某个方法表示该宿主未提供它的版本路由，空对象表示没有版本路由。未上报版本路由清单或无法读取本地路由表时省略该字段。控制台可按项目读取 `GET /api/registry/projects/{projectCode}/instances?onlineOnly=true`，由 Capability 以服务端心跳时间和管理状态过滤；项目编码、实例标识共同确定一条当前观测。

业务方法的完整注册对象和 metadata 参与指纹计算。实例的语言、版本和运行时信息随心跳上报，避免改写业务方法声明或类型名。声明变化仍按来源变化、接纳和固定版本规则处理。

Java SDK 将业务方法的 `LocalDate`、`LocalTime`、`LocalDateTime`、`OffsetDateTime`、`OffsetTime`、`ZonedDateTime` 和 `Instant` 声明为 `string`，值采用对应类型的 ISO 8601 文本。数组和具备明确元素类型的集合声明为 `array`，`itemsType` 为 `string`。这些规则也适用于 DTO 的 `@ReachParam` 字段。已登记的 `object` 不自动改写。重新同步时按[Java 接入说明](../developer/java-starter.md)核对受影响的方法和引用。

## Registry 签名

首次 enrollment 之后的 Registry 请求和平台触发的同步回调携带：`X-ReachAI-App-Key`、`X-ReachAI-Timestamp`、`X-ReachAI-Nonce`、`X-ReachAI-Signature`。`timestamp` 为 Unix 毫秒，`nonce` 为非空随机值；签名原文为三个 UTF-8 字段，以 LF（`\n`）连接：

```text
projectCode\ntimestamp\nnonce
```

使用项目 `appSecret` 的 UTF-8 字节计算 HMAC-SHA256，输出小写十六进制。当前 Registry 验证时间窗，但没有将请求方法、路径或正文绑定进此签名，也没有消费 nonce 来阻止重放。此兼容协议的边界必须保持清楚；引入新的防重放或正文签名方式需单独版本化并保持旧 Java 客户端兼容。

## 正文绑定的项目请求

项目资源直调、知识写入、业务数据索引与 Embed 交换/撤销使用 `REACHAI_PROJECT_REQUEST_V1`。正文按实际发送的字节计算 SHA-256，转为小写十六进制；签名原文用 LF 连接以下 UTF-8 字段：

```text
REACHAI_PROJECT_REQUEST_V1
METHOD
/absolute/path
projectCode
appKey
timestamp
nonce
bodySha256
```

`METHOD` 转为大写；路径必须以 `/` 开始，不允许 query、fragment、`..` 或 CR/LF。其余字段去除首尾空白且不得包含 CR/LF。使用 `appSecret` 计算 HMAC-SHA256，输出小写十六进制。签名前只序列化一次，并原样发送签过的 UTF-8 字节，不依赖两种语言产生相同 JSON 字段顺序。

直接的正文签名请求携带 `X-ReachAI-App-Key`、`X-ReachAI-Timestamp`、`X-ReachAI-Nonce`、`X-ReachAI-Body-SHA256`、`X-ReachAI-Signature`。Embed 交换与撤销同时携带上述 Registry 签名头，并将正文签名放在 `X-ReachAI-Body-Signature`；两种签名共用 timestamp 和 nonce。正文验签服务按项目记录 nonce 防重放。详细实现见 [正文签名器](../../sdks/java/reachai-capability-sdk/src/main/java/com/enterprise/ai/reach/sdk/auth/ReachAiProjectRequestSigner.java) 与 [Embed 客户端](../../sdks/java/reachai-spring-boot2-starter/src/main/java/com/enterprise/ai/reach/spring/ReachAiEmbedTokenClient.java)。

### 业务数据索引

下表均使用 `POST /api/knowledge-ingress/projects/{projectCode}/biz-index/{indexCode}/{operation}`，签名覆盖完整路径与正文。项目编码与受验证的项目凭据绑定。索引编码须以英文字母开头，仅含字母、数字和下划线，长度 2 至 63。请求中不得传递项目数字 ID、控制台租户、模型、授权开关或内部集合名。拒绝重复的 JSON 键。成功响应使用 `{code: 200, data: ...}`。

控制台手工创建索引时，来源系统取项目编码。SDK 对此索引调用 `declare` 时，`sourceSystem` 应填写相同编码。由 SDK 首次声明的索引沿用声明的来源，激活和编辑均不能更换来源。

| operation | 请求体 | data |
| --- | --- | --- |
| `declare` | `indexName`、`sourceSystem`、序列化为 JSON 字符串的 `fieldSchema`，可选 `textTemplate` | `indexCode` 和声明状态 `PENDING / ACTIVE / CONFLICT` |
| `upsert` | `bizId`、正整数 `revision`、完整 `fields`，可选 `sourceVersion`、`bizType`、`ownerUserId`、`ownerOrgId` | 写入回执 |
| `batch` | `items` 数组，每项同 upsert，最多 500 条 | 写入回执 |
| `delete` | `bizId` 和 `revision` | 写入回执 |
| `status` | `bizIds` 数组，最多 100 个 | `items` 包含 ID、修订、状态与可选的失败原因 |
| `search` | `query` 和 `similarBizId` 二选一，可传 `mode`、`topK`、`conditions`、`scoreThreshold` | `costMs` 和 `results`，每项仅含 `bizId`、`score`、`sourceVersion` |

写入回执包含 `received`、`accepted`、`unchanged`、`failed` 和逐项 `items`。逐项状态为 `ACCEPTED`、`UNCHANGED`、`STALE` 或 `FAILED`。旧修订计入失败。宿主只在整页成功时推进断点。声明格式、示例与状态处理见[SDK 约定](../../sdks/README.md#业务数据索引)。

`mode` 支持 `EXACT`、`KEYWORD`、`VECTOR` 和 `HYBRID`。文本默认混合搜索，相似检索默认向量搜索并排除参照对象。返回数量为 1 至 50，默认 10。分数阈值为 0 至 1。最多 16 个条件按 AND 组合，每项为 `{field, op, value}`，字段须声明可过滤。支持 `EQ` 和 `IN`，数值和日期还支持 `GT / GTE / LT / LTE`。日期使用 `YYYY-MM-DD`，数值和布尔值保持 JSON 类型，`IN` 接受 1 至 100 个值。项目凭据只能取得候选，员工读取必须经过[业务回源](../developer/business-data-index.md)。

### 模型资源直调

SDK 使用上述项目签名。所有操作均为 JSON POST，前缀为 `/api/project-resources/{projectCode}/model/`。对话使用 `chat` 或 `chat/stream`，向量使用 `embed`，重排使用 `rerank`。下表的结果为成功响应信封中的 `data`。

| 操作 | 请求 | 结果 |
| --- | --- | --- |
| `capabilities` | `{}` 或传 `alias` | 数组，每项含 `alias`、`modelType`、`capabilities`、`tests`。仅含项目已获授权且启用的实例 |
| `files` | `alias`、`mimeType`、`data`（纯 Base64） | `fileRef` 和以秒为单位的 `expiresIn` |
| `media` | `alias`、`operation`。OCR 和 ASR 传 `fileRef` 或 `data` 加 `mimeType`。TTS 传 `text`，可选 `voice`、`speed`、`format` | OCR 和 ASR 至少返回 `text`，TTS 返回 `mimeType`、`data` |

`operation` 必须与模型类型一致。模型能力列表、文件、直调及可选的 `fallbackAliases` 只使用 `direct` 授权。知识检索和实体存储的向量模型直调也只使用 `direct`。两种用途独立，见 [SDK 资源授权](../developer/java-resources.md#让管理员给项目授权)。临时文件只在同一项目和目标实例有效，普通 `chat` 与 `chat/stream` 的用户消息允许使用图片句柄。文件上限和调用示例见[业务接入手册](../developer/java-resources.md#调用文字识别和语音服务)。

## 调用身份与响应

平台将业务参数作为 JSON 对象发送到已接纳的能力调用地址，并携带 `X-ReachAI-Invocation-Token`。当前令牌为 HS256 JWT；claims 包含 `projectCode`、`appKey`、`capabilityName`、业务租户和员工身份、角色、Agent / session / trace 等；`iat`、`exp` 为 Unix 秒。接入端校验签名、有效期、项目、能力与项目凭据标识，再在请求作用域还原业务身份并执行宿主授权。当前 token 未绑定参数正文，`jti` 未用于单次执行保证；超时不应自动重发非幂等操作。

已签名的 SDK 只读业务方法可用 HTTP 422 返回 `{"success":false,"code":"CAPABILITY_BUSINESS_REFUSED","publicMessage":"无法查询这笔订单，请核对订单号。"}`。响应包含这三个字段，公开提示使用最多 240 个 UTF-16 代码单元的单行纯文本。Capability 按已接纳的来源、只读声明与 SDK 回调地址识别该响应，记录不可重试的业务拒绝。缺少业务身份、普通异常和网络故障沿用各自的错误分类。单一查询的助手可把公开提示作为最终回复，节点记录保留业务拒绝和追踪号。

成功响应保留业务方法实际返回值及其原有包装，不能固定增加另一层 `data`。宿主应保证 SDK 调用失败返回非 2xx；Java 实现将执行异常返回 `CAPABILITY_EXECUTION_FAILED`，防止宿主全局异常处理器将失败包装成 HTTP 200。未通过调用身份校验不得进入业务方法。

Java Starter 在业务方法调用前遇到参数类型不匹配时返回 HTTP 400，`errorType` 为 `INVALID_PARAMETER`。响应只提供已声明的参数或字段名，不回显传入值。

业务方法或身份桥直接抛出 Spring Security 的 `AccessDeniedException` 或其子类时，回调端点返回 HTTP 403 和 `CAPABILITY_ACCESS_DENIED`。响应使用固定提示，不包含异常原文、权限表达式或业务参数。其他异常仍按执行失败或业务拒绝处理。宿主无需为此增加 Spring Security 依赖。

Embed broker 的业务用户必须来自宿主已验证登录态；`principal.attributes.tenantId` 只能省略或填写 `default`，其他值会被拒绝。宿主须在项目内用唯一外部身份还原业务租户，不能用页面上下文替代可信身份。交换请求字段为 `projectCode`、`agentId`、`pageKey`、`pageInstanceId`、`route`、`origin`、`principal`、`businessSessionId` 和 `businessSessionExpiresAt`。业务会话 ID 应是不复用的高熵不透明值，到期时间为 Unix 秒；当请求提供会话绑定或到期时间时，应分别核对响应的 `businessSessionBound`、`businessSessionExpiryApplied`。业务退出后以项目身份调用撤销接口；失败应按业务策略重试直到收到确认。

## 跨语言测试向量

[共享测试向量](../../shared/ai-runtime-contract/src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json)只包含公开的测试密钥，覆盖 Registry 签名、含中文和空正文的项目请求签名、业务调用 JWT。`body` 字段经 UTF-8 编码后的原始字节是计算依据；`signature`、`bodySha256` 和 `token` 是期望结果。

SDK 应读取同一文件验证这些向量，并测试正文变更、错误项目或能力、过期令牌，以及应用密钥不匹配。Java 侧测试为 [ReachAiSharedProtocolVectorsTest](../../sdks/java/reachai-capability-sdk/src/test/java/com/enterprise/ai/reach/sdk/auth/ReachAiSharedProtocolVectorsTest.java)。这些向量验证协议计算，不代替实际服务、业务权限和端到端验收。


## Java 声明的 Workflow

Workflow 的启动登记沿用 `POST /api/registry/projects/{projectCode}/agent-graphs/sync`。每个定义携带稳定 `code`、名称、描述和 GraphSpec，必须提交正整数 `sourceRevision`，可提交 `outputSchema`。项目认证后，将业务方法引用的本地名称解析为 `项目编码:方法编码`。应用相同声明返回 `UNCHANGED`，保留现有草稿修订。已登记的草稿只接受同修订相同内容或更高修订。启动登记只写草稿，发布照常校验依赖并固定契约。

Java 显式定义 `ReachWorkflow.define(...)` 的来源修订默认为 `1`。修改节点、名称、输入输出契约或资源绑定时，应同时提高 `.revision(...)`。已使用来源修订的 Workflow 遇到较小修订、缺失修订或同一修订不同内容会返回 HTTP 409。

SDK 图的 `modelInstanceId`、`knowledgeBaseCodes`、`queryRewriteModelInstanceId` 在登记请求中填写别名。开启 `queryRewriteEnabled` 时必须指定改写模型或顶层默认对话模型。Control 在检索节点上同时固定库和改写模型，Runtime 使用前复核两者的代码定义授权。客户端不能提交平台生成的 `sdkResourceAccess` 和 `sdkKnowledgeBindings`。

在 `.model(...)` 和 `.retrieve(...)` 中填写项目已获授权的模型或知识库别名。Control 在验证项目签名后解析引用。登记时只接受具有 `definitions` 权限的别名，不能用实例 ID 或知识库编码反查别名。知识检索固定知识库 ID，Knowledge 在执行时复核知识库编码、项目、工作区、可读策略和状态。删除后使用相同编码重建知识库，需要重新授权并提高修订登记。SDK 项目的知识授权只支持检索，含 `KNOWLEDGE_WRITE` 节点的启动登记会返回 HTTP 403。纯业务方法 Workflow 可以省略模型。

资源节点执行前，Runtime 使用登记时的项目、别名和固定目标重新检查当前授权。撤销或改绑别名后，旧发布和审批恢复在目标节点停止。LLM 分类、混合分类和模型提参同样固定模型。历史 SDK 流程如果缺少可复核的资源绑定，需要重新登记并发布，挂起的旧快照按原绑定检查。Studio 调试代码来源 Workflow 使用登记的图和默认模型。

宿主可选用 `POST /api/registry/projects/{projectCode}/workflow-run-events` 上报 JVM 运行。请求使用项目精确正文签名，字段为 `runId`（宿主生成的 UUID）、`workflowCode`、`sourceRevision`、`stepId`（运行根事件为空）、`state`（`STARTED`、`COMPLETED`、`FAILED`）和 `timestampMs`。开始事件要求当前项目中已登记相同正整数修订的业务方法链。后续事件使用本次开始时保存的节点清单，重复事件保持已有状态。平台返回按项目和定义隔离的 `traceId`，运行记录以 `JVM_HOST` 标明宿主来源。该入口只接收运行元数据，员工身份、请求参数和返回值由业务系统管理。

平台执行记录的 `workflowVersionId` 对应发布时固定的 GraphSpec 和业务调用契约。`sourceRevision` 对应项目登记的 Java 定义，声明摘要覆盖图、名称、输入输出与绑定。只改 Java 方法内部实现、保留相同声明时，摘要可能保持原值。JVM 宿主上报的修订与登记值核对，运行记录保留项目声明的修订，平台发布版本 ID 留空。需要追溯实际 JAR 的业务应在宿主部署日志中将运行 UUID 与构建编号关联。

在金额或资格规则方法上声明 `@ReachCapability(name = "refund.quote", implementationRevision = "policy-v2")` 可以固定业务规则。Java 方法引用自动记录该修订，平台发布时核对已接纳的方法修订。宿主在版本回调 URL 和签名令牌中核对方法与修订，再与本地注解比较。修订不符返回 HTTP 409；宿主缺少版本路由时请求失败。普通方法可省略该属性，沿用原回调 URL。规则变化需要开发者更新实现修订并提高 Workflow 来源修订。滚动发布多实例在线时，平台优先按实例心跳 `metadata.methodRevisions` 路由至匹配 `pinnedImplementationRevision` 的实例；所有在线实例均无该修订或执行侧校验不一致时返回 `CAPABILITY_REVISION_MISMATCH`。若两个部署在同一个修订名下放入不同实现，平台只能核对它们共同声明的修订。

同一业务方法编码当前只接纳一个有效契约。把 `refund.quote` 从 v1 接纳为 v2 后，固定旧契约的运行会在平台检查时停止，即使业务网关还能访问 v1。若需要两代规则在审批期间并存，可保留原方法与路由，再以新编码 `refund.quote-v2` 登记新实现，让新版 Workflow 引用它。旧运行办结后，再下线旧方法。

## Java 声明的 Agent

启用 Registry 后，Spring Starter 默认收集 `ReachAgent` Bean（`reachai.agent.sync-on-startup` 可关闭），在项目注册后向 `POST /api/registry/projects/{projectCode}/agents/sync` 发送 `agents` 数组。签名绑定 HTTP 方法、项目、路径和精确正文摘要。每个声明含 `code`、正整数 `revision`、`name`、`description`、`instructions`、模型别名 `model`、同项目 SDK Workflow 的 `workflows` 编码数组和 `skills` 映射（键为 `publisher/name`，值为精确版本）。

每个 Agent 可追加下列依赖字段。Java 见[代码示例](../developer/java-definitions.md#让代码-agent-使用关联项目和-api-市场)。Python 可将这些字段合入 `agent.to_dict()` 后交给 `sync_agents([definition])`，Node.js 可合入 `agent.toJSON()` 后将定义对象交给 `syncAgents([definition])`。字段随完整请求签名，变更须提高 `revision`，未提供或为空时保留旧摘要。

| 字段 | 约定 |
| --- | --- |
| `businessDiscovery` | 指定 `sourceVersion: 2`。`ownerEnabled` 默认关闭，显式开启时可用 `scope` 缩小所属项目范围。所属项目取自已验证的请求。存在业务来源时平台采用 `PROJECT_CAPABILITIES`。 |
| `businessDiscovery.systems[]` | 每项仅含 `projectId`、`projectCode` 和只读 `scope`。范围中 `projectCode` 与目标一致，`follow` 为 `READ`，可用 `mode: "CUSTOM"` 配合 `include` 指定查询键，或选择 `mode: "ALL"`。发布固定的 `pins` 由平台生成。 |
| `businessDiscovery.writeRequests[]` | 每项仅含 `projectId`、`projectCode`、`sourceKind` 和 `sourceRef`。支持 `CAPABILITY`、`HTTP_API`。目标项目按候选版本单独授权，调用方不可提交授权、确认或审批结果。 |
| `marketTools[]` | 每项仅含 `connectionId`、`connectionRevision`、`operationId` 和 `sourceRevision`。连接授权和固定参数由平台校验。单独声明市场连接时保留 `ALLOW_LIST`。 |

Control 从项目的 `definitions` 模型授权中解析别名并检查有效 LLM。Skill 优先解析本项目包，再查共享或公开包，重名歧义会拒绝登记。绑定须通过原有 Skill 发布、作用域和摘要校验。Runtime 按项目与稳定编码复用 Agent，较小修订返回 `STALE`，同修订同内容返回 `UNCHANGED`，同修订的不同内容返回 409。新修订写入草稿，列表与详情返回 `definitionAuthority=SDK`、`sourceCode`、`sourceRevision`、`sourceDigest`。图与助手可同时登记；发布助手时，先发布其引用的 Workflow，平台按同项目来源解析并固定实际版本。删除一个 Bean 不删除平台资产。项目离线时暂存待登记定义。Starter 为每个 Agent Bean 分别提交签名请求。传输故障和临时服务错误按 1、2、4、8、16 个成功心跳退避，随后间隔保持 16 个。缺少模型或只读执行器授权、模型实例不可用时，上限缩短为 2 个成功心跳。完成的 Agent 退出队列。修订冲突或无效声明需修改代码后重新部署。Control 按项目与编码保留最近修订的状态，较旧的已验签声明可返回 SUPERSEDED。工作台只读核对模型现状，补授权后的重试仍由业务实例签名提交。

项目验签通过后，Agent 模型问题可通过响应头 `X-ReachAI-Registry-Error` 和 JSON 的 `code` 识别。HTTP 403 的 `SDK_AGENT_MODEL_GRANT_REQUIRED` 表示缺少该项目的模型别名授权。HTTP 409 的 `SDK_AGENT_MODEL_UNAVAILABLE` 表示授权目标不可用，检查它是否为启用的项目内或全局 LLM。HTTP 503 的 `SDK_AGENT_MODEL_CATALOG_UNAVAILABLE` 表示 Control 无法读取模型目录，平台管理员可检查模型服务和服务间鉴权，Starter 会继续退避重试。Starter 只记录固定提示，旧服务没有该响应头时只记录状态码。

可选 `managedExecutor` 填项目执行器别名。管理员在 Control 的 `reachai.project-resources.projects.<项目编码>.executors.<别名>` 授予 `ANALYZE_READONLY`，Runtime 还需启用托管执行并允许该项目和沙箱配置。SDK 只能声明该引用；运行沿用受管 Codex 委派、显式发起、已有审批及租约控制。每次运行最多委派一次，最长 900 秒，审批等待上限 300 秒。
