# 业务系统 SDK 接入协议

本文描述 SDK 与 ReachAI 当前使用的语言无关 HTTP/JSON 接入协议。接口归属与认证入口见[公共路由](public-routes.md)；接入步骤与业务身份要求见[系统接入](../integration.md)。协议描述现有行为，不表示所有语言 SDK 已实现所有功能。

业务系统通过 Control 公共入口注册和同步能力；Capability 拥有项目、来源、业务方法及其接纳状态。Runtime 使用已接纳的业务方法和固定版本，能力投影再调用业务实例。宿主负责执行自身数据权限和事务校验。语言、类名或框架不改变项目和能力的业务身份。

## 版本兼容

[业务 SDK 版本记录](../developer/sdk-releases.md)使用 `protocol: 1` 标识当前接入协议，与[跨语言测试向量](../../shared/ai-runtime-contract/src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json)对应。这个数字用于分发清单，不新增握手、签名字段或调用权限。心跳的 `sdkVersion` 描述实际安装的包版本。

同一协议版本内保留现有字段、签名输入、错误语义和旧注册对象的指纹规则。增加可选字段时验证旧客户端与缺省值。需要破坏兼容性时，先确定协议迁移期、旧版回退方式和双方测试，再引入新版本。升级平台时，应在测试项目复验留存 SDK 的注册、心跳和只读调用。

## 生命周期和来源

| 方向 | 方法和路径 | 内容 |
| --- | --- | --- |
| 平台控制台 → ReachAI | `POST /api/platform/registry-enrollments` | 签发一次性接入令牌并创建待接入项目，或为已有待接入项目补发令牌 |
| 宿主 → ReachAI | `POST /api/registry/projects/register` | `projectCode`、`name`、`baseUrl` 等；首次使用 `X-ReachAI-Registry-Enrollment-Token`，后续使用项目签名 |
| 宿主 → ReachAI | `POST /api/registry/projects/{projectCode}/instances/heartbeat` | 实例 `instanceId`、`baseUrl`、`sdkVersion` 和 `metadata` |
| 宿主 → ReachAI | `POST /api/registry/projects/{projectCode}/instances/offline` | 请求体提供 `instanceId`，按项目签名 |
| 宿主 → ReachAI | `POST /api/registry/projects/{projectCode}/capabilities/sync` | `syncId`、`source`、`apply`、完整 `capabilities` 清单，可选 `httpApis` |
| ReachAI → 宿主 | `POST /reachai/registry/capabilities/sync` | 验证项目签名后扫描并同步；响应提供 `instanceId`、`capabilityCount`、`httpApiCount`、`registryResponse` |
| ReachAI → 宿主 | `POST /reachai/capabilities/{capabilityName}/invoke` | `X-ReachAI-Invocation-Token`，请求体为业务参数对象，成功响应是业务方法实际返回值 |
| ReachAI → 宿主 | `POST /reachai/capabilities/{capabilityName}/revisions/{implementationRevision}/invoke` | 业务规则修订绑定到调用令牌，宿主在执行前核对本地方法的修订 |
| 宿主浏览器 → 宿主 | `POST /reachai/embed/token` | 业务登录态解析与短期令牌 broker，浏览器只提交页面上下文 |
| 宿主 → ReachAI | `POST /api/embed/token/exchange`、`POST /api/embed/token/business-session/revoke` | 项目签名及正文签名；业务身份、会话绑定和退出撤销 |

签发请求必须提供 `projectCode`，可提供 `name`、`environment`、`owner`、`visibility`、`baseUrl`、`contextPath` 和 `sdkLanguage`。`sdkLanguage` 可选 `java`、`csharp`、`python`、`node`、`go` 或 `php`。控制台创建项目时传 `createOnly: true`，编码已存在时返回 409。补发时提交项目编码和 `projectId`，记录已更换或注册成功时返回 409。Control 通过 `POST /internal/capability/registry/enrollments` 委托 Capability 签发，平台 AI 连接经本人按项目编码审批后也使用同一签发入口。补发成功后，该项目此前未使用的接入令牌失效。签发响应中的令牌有效期为 72 小时，可成功使用一次。

项目列表和详情通过 `sdkRegistrationStatus` 表示 SDK 注册状态，`PENDING` 表示待接入，`REGISTERED` 表示已注册，状态和 `sdkLanguage` 都允许为空。SDK 首次注册消费有效令牌，并将对应待接入项目更新为 `REGISTERED`，项目标识保持一致。

首次注册的响应包含 `appKey`、`appSecret`，后续注册使用现有凭据签名。凭据需要受保护的持久存储。首次响应丢失或写入失败时，核实项目状态和凭据存储，并按凭据恢复流程处理。

业务方法清单是项目范围的完整来源快照，扫描失败或清单不完整时不能发送空清单冒充成功。能力稳定名在项目内唯一；每个项目、能力名和来源对应同一个业务方法，不因类或语言变化生成新身份。`metadata.assetType` 明确为 `BUSINESS_METHOD`，具体注册结构以 [RegistryContracts](../../services/reachai-capability-service/src/main/java/com/enterprise/ai/agent/registry/RegistryContracts.java) 和 [参数定义](../../services/reachai-capability-service/src/main/java/com/enterprise/ai/agent/capability/catalog/tool/definition/ToolDefinitionParameter.java)为准。能力声明包含读写影响、身份要求及输入参数，`apply` 不赋予 SDK 跳过接纳规则的权限。

当前 Capability 服务对同一项目、来源和内容的重复同步会复用已有快照；响应中的 `syncId` 可能是该快照的原始标识，而不是本次请求的标识。客户端须核验响应的项目、有效快照标识和接收数量，不能把两个标识相等当作成功的必要条件，也不能把旧快照标识当作本次请求的独立回执。

`httpApis` 省略表示本次同步不提供 HTTP API 清单；空数组表示已支持该来源且完整清单为空。当前该字段的来源实现为 Spring MVC，其他框架使用 OpenAPI 导入，不能直接伪报为 Spring 来源。业务方法和 HTTP API 是独立资产。

实例心跳可在 `metadata.methodRevisions` 提供完整的可执行版本路由，格式为方法编码到 `implementationRevision` 的 JSON 对象。例如 `{"order.quote":"policy-v2"}`。完整清单中缺失某个方法表示该宿主未提供它的版本路由，空对象表示没有版本路由。旧 SDK 或无法读取本地路由表的宿主省略该字段。控制台可按项目读取 `GET /api/registry/projects/{projectCode}/instances?onlineOnly=true`，由 Capability 以服务端心跳时间和管理状态过滤；项目编码、实例标识共同确定一条当前观测。

旧业务方法的完整注册对象和 metadata 参与指纹计算。兼容现有 Java 时不得统一重写旧声明、类型名或 metadata；新增运行时信息可随心跳放入实例 metadata。声明变化仍按来源变化、接纳和固定版本规则处理。

## Registry 签名

首次 enrollment 之后的 Registry 请求和平台触发的同步回调携带：`X-ReachAI-App-Key`、`X-ReachAI-Timestamp`、`X-ReachAI-Nonce`、`X-ReachAI-Signature`。`timestamp` 为 Unix 毫秒，`nonce` 为非空随机值；签名原文为三个 UTF-8 字段，以 LF（`\n`）连接：

```text
projectCode\ntimestamp\nnonce
```

使用项目 `appSecret` 的 UTF-8 字节计算 HMAC-SHA256，输出小写十六进制。当前 Registry 验证时间窗，但没有将请求方法、路径或正文绑定进此签名，也没有消费 nonce 来阻止重放。此兼容协议的边界必须保持清楚；引入新的防重放或正文签名方式需单独版本化并保持旧 Java 客户端兼容。

## 正文绑定的项目请求

项目资源直调、知识写入与 Embed 交换/撤销使用 `REACHAI_PROJECT_REQUEST_V1`。正文按实际发送的字节计算 SHA-256，转为小写十六进制；签名原文用 LF 连接以下 UTF-8 字段：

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

### 模型资源直调

SDK 1.1.0 继续使用上述项目签名。所有操作均为 JSON POST，前缀为 `/api/project-resources/{projectCode}/model/`。保持旧版对话、向量和重排协议。下表的结果为成功响应信封中的 `data`。

| 操作 | 请求 | 结果 |
| --- | --- | --- |
| `capabilities` | `{}` 或传 `alias` | 数组，每项含 `alias`、`modelType`、`capabilities`、`tests`。仅含项目已获授权且启用的实例 |
| `files` | `alias`、`mimeType`、`data`（纯 Base64） | `fileRef` 和以秒为单位的 `expiresIn` |
| `media` | `alias`、`operation`。OCR 和 ASR 传 `fileRef` 或 `data` 加 `mimeType`。TTS 传 `text`，可选 `voice`、`speed`、`format` | OCR 和 ASR 至少返回 `text`，TTS 返回 `mimeType`、`data` |

`operation` 必须与模型类型一致。可选的 `fallbackAliases` 按项目授权解析。临时文件只在同一项目和目标实例有效，普通 `chat` 与 `chat/stream` 的用户消息允许使用图片句柄。文件上限和调用示例见[业务接入手册](../developer/java-resources.md#调用文字识别和语音服务)。

## 调用身份与响应

平台将业务参数作为 JSON 对象发送到已接纳的能力调用地址，并携带 `X-ReachAI-Invocation-Token`。当前令牌为 HS256 JWT；claims 包含 `projectCode`、`appKey`、`capabilityName`、业务租户和员工身份、角色、Agent / session / trace 等；`iat`、`exp` 为 Unix 秒。接入端校验签名、有效期、项目、能力与项目凭据标识，再在请求作用域还原业务身份并执行宿主授权。当前 token 未绑定参数正文，`jti` 未用于单次执行保证；超时不应自动重发非幂等操作。

已签名的 SDK 只读业务方法可用 HTTP 422 返回 `{"success":false,"code":"CAPABILITY_BUSINESS_REFUSED","publicMessage":"无法查询这笔订单，请核对订单号。"}`。响应包含这三个字段，公开提示使用最多 240 个 UTF-16 代码单元的单行纯文本。Capability 按已接纳的来源、只读声明与 SDK 回调地址识别该响应，记录不可重试的业务拒绝。缺少业务身份、普通异常和网络故障沿用各自的错误分类。单一查询的助手可把公开提示作为最终回复，节点记录保留业务拒绝和追踪号。

成功响应保留业务方法实际返回值及其原有包装，不能固定增加另一层 `data`。宿主应保证 SDK 调用失败返回非 2xx；Java 实现将执行异常返回 `CAPABILITY_EXECUTION_FAILED`，防止宿主全局异常处理器将失败包装成 HTTP 200。未通过调用身份校验不得进入业务方法。

Embed broker 的业务用户必须来自宿主已验证登录态；`principal.attributes.tenantId` 由宿主提供，页面上下文不能替代可信身份。交换请求字段为 `projectCode`、`agentId`、`pageKey`、`pageInstanceId`、`route`、`origin`、`principal`、`businessSessionId` 和 `businessSessionExpiresAt`。业务会话 ID 应是不复用的高熵不透明值，到期时间为 Unix 秒；当请求提供会话绑定或到期时间时，应分别核对响应的 `businessSessionBound`、`businessSessionExpiryApplied`。业务退出后以项目身份调用撤销接口；失败应按业务策略重试直到收到确认。

## 跨语言测试向量

[共享测试向量](../../shared/ai-runtime-contract/src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json)只包含公开的测试密钥，覆盖 Registry 签名、含中文和空正文的项目请求签名、业务调用 JWT。`body` 字段经 UTF-8 编码后的原始字节是计算依据；`signature`、`bodySha256` 和 `token` 是期望结果。

SDK 应读取同一文件验证这些向量，并测试正文变更、错误项目或能力、过期令牌，以及应用密钥不匹配。Java 侧测试为 [ReachAiSharedProtocolVectorsTest](../../sdks/java/reachai-capability-sdk/src/test/java/com/enterprise/ai/reach/sdk/auth/ReachAiSharedProtocolVectorsTest.java)。这些向量验证协议计算，不代替实际服务、业务权限和端到端验收。


## Java 声明的 Workflow

Workflow 的启动登记沿用 `POST /api/registry/projects/{projectCode}/agent-graphs/sync`。每个定义携带稳定 `code`、名称、描述和 GraphSpec，可提交 `outputSchema` 和正整数 `sourceRevision`。项目认证后，将业务方法引用的本地名称解析为 `项目编码:方法编码`。应用相同声明返回 `UNCHANGED`，保留现有草稿修订。有来源修订的草稿只接受同修订相同内容或更高修订。旧 SDK 的无修订声明可继续更新尚未设置来源修订的草稿。启动登记只写草稿，发布照常校验依赖并固定契约。

Java 显式定义 `ReachWorkflow.define(...)` 的来源修订默认为 `1`。修改节点、名称、输入输出契约或资源绑定时，应同时提高 `.revision(...)`。已使用来源修订的 Workflow 遇到较小修订、缺失修订或同一修订不同内容会返回 HTTP 409。

在 `.model(...)` 和 `.retrieve(...)` 中填写项目已获授权的模型或知识库别名。Control 在验证项目签名后解析引用。旧 SDK 和原生 GraphSpec 可以继续传模型实例 ID 或知识库编码，项目必须持有该目标的授权。知识检索固定知识库 ID，Knowledge 在执行时复核知识库编码、项目、工作区、可读策略和状态。删除后使用相同编码重建知识库，需要重新授权并提高修订登记。SDK 项目的知识授权只支持检索，含 `KNOWLEDGE_WRITE` 节点的启动登记会返回 HTTP 403。纯业务方法 Workflow 可以省略模型。

资源节点执行前，Runtime 使用登记时的项目、别名和固定目标重新检查当前授权。撤销或改绑别名后，旧发布和审批恢复在目标节点停止。LLM 分类、混合分类和模型提参同样固定模型。历史 SDK 流程如果缺少可复核的资源绑定，需要重新登记并发布，挂起的旧快照按原绑定检查。Studio 调试代码来源 Workflow 使用登记的图和默认模型。

宿主可选用 `POST /api/registry/projects/{projectCode}/workflow-run-events` 上报 JVM 运行。请求使用项目精确正文签名，字段为 `runId`（宿主生成的 UUID）、`workflowCode`、`sourceRevision`、`stepId`（运行根事件为空）、`state`（`STARTED`、`COMPLETED`、`FAILED`）和 `timestampMs`。开始事件要求当前项目中已登记相同正整数修订的业务方法链。后续事件使用本次开始时保存的节点清单，重复事件保持已有状态。平台返回按项目和定义隔离的 `traceId`，运行记录以 `JVM_HOST` 标明宿主来源。该入口只接收运行元数据，员工身份、请求参数和返回值由业务系统管理。

平台执行记录的 `workflowVersionId` 对应发布时固定的 GraphSpec 和业务调用契约。`sourceRevision` 对应项目登记的 Java 定义，声明摘要覆盖图、名称、输入输出与绑定。只改 Java 方法内部实现、保留相同声明时，摘要可能保持原值。JVM 宿主上报的修订与登记值核对，运行记录保留项目声明的修订，平台发布版本 ID 留空。需要追溯实际 JAR 的业务应在宿主部署日志中将运行 UUID 与构建编号关联。

在金额或资格规则方法上声明 `@ReachCapability(name = "refund.quote", implementationRevision = "policy-v2")` 可以固定业务规则。Java 方法引用自动记录该修订，平台发布时核对已接纳的方法修订。宿主在版本回调 URL 和签名令牌中核对方法与修订，再与本地注解比较。修订不符返回 HTTP 409；旧版 Starter 缺少版本路由时请求失败。普通方法可省略该属性，沿用原回调 URL。规则变化需要开发者更新实现修订并提高 Workflow 来源修订。滚动发布多实例在线时，平台优先按实例心跳 `metadata.methodRevisions` 路由至匹配 `pinnedImplementationRevision` 的实例；所有在线实例均无该修订或执行侧校验不一致时返回 `CAPABILITY_REVISION_MISMATCH`。若两个部署在同一个修订名下放入不同实现，平台只能核对它们共同声明的修订。

同一业务方法编码当前只接纳一个有效契约。把 `refund.quote` 从 v1 接纳为 v2 后，固定旧契约的运行会在平台检查时停止，即使业务网关还能访问 v1。若需要两代规则在审批期间并存，可保留原方法与路由，再以新编码 `refund.quote-v2` 登记新实现，让新版 Workflow 引用它。旧运行办结后，再下线旧方法。

## Java 声明的 Agent

启用 Registry 后，Spring Starter 默认收集 `ReachAgent` Bean（`reachai.agent.sync-on-startup` 可关闭），在项目注册后向 `POST /api/registry/projects/{projectCode}/agents/sync` 发送 `agents` 数组。签名绑定 HTTP 方法、项目、路径和精确正文摘要。每个声明含 `code`、正整数 `revision`、`name`、`description`、`instructions`、模型别名 `model`、同项目 SDK Workflow 的 `workflows` 编码数组和 `skills` 映射（键为 `publisher/name`，值为精确版本）。

Control 从项目模型授权中解析别名并检查有效 LLM。Skill 优先解析本项目包，再查共享或公开包，重名歧义会拒绝登记。绑定须通过原有 Skill 发布、作用域和摘要校验。Runtime 按项目与稳定编码复用 Agent，较小修订返回 `STALE`，同修订同内容返回 `UNCHANGED`，同修订的不同内容返回 409。新修订写入草稿，列表与详情返回 `definitionAuthority=SDK`、`sourceCode`、`sourceRevision`、`sourceDigest`。图与助手可同时登记；发布助手时，先发布其引用的 Workflow，平台按同项目来源解析并固定实际版本。删除一个 Bean 不删除平台资产。项目离线时暂存待登记定义。Starter 为每个 Agent Bean 分别提交签名请求。传输故障和临时服务错误按 1、2、4、8、16 个成功心跳退避，随后间隔保持 16 个。缺少模型或只读执行器授权、模型实例不可用时，上限缩短为 2 个成功心跳。完成的 Agent 退出队列。修订冲突或无效声明需修改代码后重新部署。Control 按项目与编码保留最近修订的状态，较旧的已验签声明可返回 SUPERSEDED。工作台只读核对模型现状，补授权后的重试仍由业务实例签名提交。

项目验签通过后，Agent 模型问题可通过响应头 `X-ReachAI-Registry-Error` 和 JSON 的 `code` 识别。HTTP 403 的 `SDK_AGENT_MODEL_GRANT_REQUIRED` 表示缺少该项目的模型别名授权。HTTP 409 的 `SDK_AGENT_MODEL_UNAVAILABLE` 表示授权目标不可用，检查它是否为启用的项目内或全局 LLM。HTTP 503 的 `SDK_AGENT_MODEL_CATALOG_UNAVAILABLE` 表示 Control 无法读取模型目录，平台管理员可检查模型服务和服务间鉴权，Starter 会继续退避重试。Starter 只记录固定提示，旧服务没有该响应头时只记录状态码。

可选 `managedExecutor` 填项目执行器别名。管理员在 Control 的 `reachai.project-resources.projects.<项目编码>.executors.<别名>` 授予 `ANALYZE_READONLY`，Runtime 还需启用托管执行并允许该项目和沙箱配置。SDK 只能声明该引用；运行沿用受管 Codex 委派、显式发起、已有审批及租约控制。每次运行最多委派一次，最长 900 秒，审批等待上限 300 秒。
