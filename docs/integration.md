# 系统接入

接入要先决定两件事。业务动作通过什么接口执行，平台凭什么知道调用者是谁。原系统继续负责数据权限与事务。页面嵌入和员工自带 AI 工具可以独立选择，各自验证。

| 目标 | 前提与路径 | 验证结果 |
| --- | --- | --- |
| 从 ERP 调用受控业务方法 | 可改后端代码，接入 SDK，声明方法和身份要求 | 允许的账号查到自己的订单，无权账号被拒绝 |
| 接入无法改源码的系统 | 有可访问的 HTTP API 和合适的认证方式，走[接口接入](#没有-sdk-的系统) | 核对连接、真实调用身份和返回数据范围 |
| 在原系统里对话、读页面或填表 | 可接入前端及可信的后端换票服务，按需启用[页面感知和动作](#嵌入业务页面) | 分别验证登录、换票、页面授权、操作回执和业务结果 |
| 让员工用自己的 AI 办事 | 已发布可供员工使用的能力，配置用户映射与调用权限 | 用[员工个人连接](business/own-ai-tool.md)验证能力可见性、执行、审计和撤销 |

## 从注册到可调用

[接入项目](developer/connect-project.md)介绍如何用 AI 协作、手动配置或导入接口。使用 SDK 时，依次核对以下环节。签名、字段和跨语言测试向量见 [SDK 协议](contracts/sdk-protocol.md)。

1. **建立项目身份**。选择匹配的制品并校验。新项目使用一次性令牌首次注册，后续启动从受保护的后端存储读取凭据。凭据放在应用包之外，不能发给浏览器或模型。重启或注册中断时按对应 SDK 的恢复机制处理。
2. **验证双向可达**。心跳只证明实例能联系平台。还要确认平台能访问业务地址和 Context Path。代理保留签名、令牌和追踪请求头。代理 Embed API 时保留短期令牌的 Authorization 头。
3. **接纳来源契约**。从一个只读操作开始，声明稳定名称、输入、返回结构、副作用与业务身份要求。同步后检查目录和待确认变更，核对接纳结果。新增或修改声明需要重新同步并评审。
4. **绑定调用身份**。区分项目身份与员工身份。真实业务验证要覆盖有权和无权账号、租户隔离、退出及撤销。对照原系统数据、平台调用记录与 Trace，检查实际使用的版本和身份。

回调超时时核对平台到业务服务的网络。出现 401 或 403 时区分业务登录拦截、CSRF 和 SDK 签名拒绝。出现 404 或 405 时检查 Context Path、转发规则和 POST 方法。Starter 的平台注册地址应直接指向目标服务，不能依靠 HTTP 重定向。带项目签名的请求遇到重定向时会失败，避免将请求凭据发送到其他地址。Starter 接收的单次响应上限为 8 MiB。HTTP 错误只保留状态码，不记录上游错误正文。

## 选择 SDK

| 技术栈 | 接入要点 |
| --- | --- |
| Java / Spring | 启动模块引入 [Starter](../sdks/java/reachai-spring-boot2-starter/README.md)，业务模块使用 [Capability SDK](../sdks/java/reachai-capability-sdk/README.md)。在 Spring Bean 的公开方法上声明能力 |
| [C# / ASP.NET Core](../sdks/dotnet/README.md) | 用 Attribute 声明业务方法及返回结构，注册登录用户解析器与身份桥。HTTP API 可走 OpenAPI |
| [Python / FastAPI](../sdks/python/README.md) | 用装饰器声明方法，接入真实登录态解析和身份桥，多进程需协调注册及凭据 |
| [Node.js / Express](../sdks/node/README.md) | 显式注册方法和输入输出，核对签名回调防重放和允许嵌入的来源 |
| [PHP](../sdks/php/README.md) | 原生 PHP、Laravel 或 ThinkPHP 通过 Composer 集成。PHP-FPM 的首次注册和心跳由命令行定时或常驻执行，多实例共享 nonce 存储 |
| [Go](../sdks/go/README.md) | 在 `net/http` 挂载端点，实现身份桥，多实例核对防重放和会话撤销 |

### Java 系统

[Starter 配置](../sdks/java/reachai-spring-boot2-starter/src/main/java/com/enterprise/ai/reach/spring/ReachAiRegistryProperties.java)中，能力扫描默认 `ALL_CONTROLLERS`。没有显式设置 `syncOnStartup` 时，只有 `ANNOTATED_ONLY` 默认在启动时同步能力。扫描范围和可执行范围分开判断。

同一业务进程中的 `@ReachCapability` 名称必须唯一，包括省略 `name` 时使用的方法名。发现重名时 SDK 会拒绝同步与调用，修正声明后再重新同步，避免将一个名称绑定到错误的实现。

业务方法与 HTTP API 是两种契约，不能按是否走 HTTP 或 `source=sdk` 猜测类型。同一 Java 实现同时声明两种入口时保留各自来源和身份。响应 schema 保留实际业务包装，例如 `{success,data:{count}}` 的字段路径是 `data.count`。

## 没有 SDK 的系统

前提是系统已有可调用接口，且能提供符合业务要求的授权方式。不能修改源码并不会自动解决认证、员工身份或数据隔离问题。

- **导入来源**。新项目可上传 OpenAPI 文档（JSON 或 YAML，最大 5 MB）。已有项目可以导入 OpenAPI 3、Swagger 2.0、Postman 集合、脱敏后的 HAR，或从可访问的文档地址探测。也可粘贴经脱敏的 curl、手动配置、接入 Dify 应用或 n8n Webhook。编码工具可使用 `reachai_http_apis_upload`，单次最多 200 条。
- **核对连接**。选择静态 Bearer、请求头 API Key 或登录换令牌。内网目标由平台管理员明确配置允许访问的主机、端口和系统范围，导入和调用均受限制。检查 HTTP 200 中的业务错误码。自动换票遇到 401 时仅对符合条件的只读或幂等请求重登重试一次，写入结果未知时先回查。
- **选择调用身份**。使用「只有登录接口」认证源时，可按需选择优先或仅用员工本人。满足同站点和认证方式条件时使用员工的业务令牌，详见[身份与安全](security.md#平台登录)。共享凭据本身不能证明员工身份。
- **核对副作用**。检查接纳后的参数、响应与风险声明，尤其注意用 POST 实现的查询。先做[受控试调用](workflow.md#试调用与连接)。需向员工开放时，可编入已发布 Workflow，再按 [MCP 发布范围](protocols.md#mcp-开放)配置目录、权限和审批。

## 业务身份

Starter 验证调用签名与令牌，再通过 `ReachAiSecurityContextBridge` 还原业务用户、租户和角色。业务系统保留最终数据权限与事务校验。不能把平台账号、浏览器提交的用户 ID 或缺失身份自动映射成业务管理员。

业务方法即使不要求特定角色，只要依赖当前业务用户，也应声明 `businessIdentityRequired = true`。平台会拒绝无签名用户身份的调用以及控制台项目身份试调用。声明不能替代业务系统对用户、租户和数据权限的验证。

## 嵌入业务页面

以下以 Java Starter 为例，接入步骤见[嵌入指南](developer/embed-chat.md)。后端换票接口继续使用原系统登录验证与 CSRF 防护。

1. 业务后端实现 `ReachAiEmbedPrincipalResolver`，从当前登录态解析用户、租户和角色。Starter 提供 `POST /reachai/embed/token`。
2. 在 Agent 的嵌入配置中设置允许的项目、来源域名和令牌策略，核对 readiness。
3. 前端按平台生成的接入代码使用 `createEafChat()`。令牌由后端 broker 提供，不能在前端签发。
4. 在公共布局设置 `pageAwareness: true` 即可启用[页面与操作感知](developer/embed-chat.md#在全局布局启用页面感知)。执行页面动作另需用 `createEafPageBridge()` 注册允许的读取、筛选、导航和表单动作。业务数据写入仍走业务方法或 API。

Embed Token、会话、项目、用户与 Origin 必须一致。Starter 用项目凭据签名完整换票正文并防重放，Control、Capability 和 Starter 需要配套升级。仅签名项目标识的换票请求会被拒绝。`attributes.tenantId` 由业务后端从已验证登录态提供，缺省为 `default`。页面用 Embed Token 注册，浏览器不能指定可信身份。

### 页面上下文与单次分享

- SDK 默认关闭页面感知。开启后在本地记录最近 60 秒内最多 8 条带控件名称的操作，短暂提示最长保留 15 秒。检测到地址变化、暂停、清除上下文、会话替换或卸载后清理。助手自身和 `data-reachai-private` 区域排除在外。消息发送时才随普通对话请求提交 `pageObservation`，没有持续上报。页面概况包含标题、控件、提示等，文本仍可能含业务信息。
- 版本 1 的快照最多 8000 个 UTF-16 码元。仅在预览并选择单次分享后，用户主动发送的下一条消息可包含最多 8 条选中行、10 条可见行和 25 个表单值。重新读取与预览不一致、地址改变或预览超过 2 分钟时丢弃明细。流式协议回退可复用同一快照，重建会话时不重放明细。敏感字段和常见凭据会被过滤，业务方仍需核对脱敏范围。
- Control 只保留白名单字段，已绑定的页面说明按会话项目、页面键与路由核对。通过签名执行请求的独立字段 `embedPage` 传给 Runtime。页面信息只作当轮模型参考，不能授予身份、权限、页面动作或写操作确认。没有共享时不能把上一轮页面当成当前页面。

### 动作授权与结果

跨页面动作按 `NAVIGATE → TARGET_READY → PAGE_ACTION` 执行。需要确认时，跳转与目标动作分别确认，取消或超时即停止后续阶段。

Control 在动作入队时固定服务端页面及动作目录声明的摘要，并在跨页恢复、动作认领前复核。目录发生变更时需要重新发起请求。写入、不可逆以及 SDK 或扫描自动登记的动作至少需要确认，风险缺失或无法识别时拒绝执行。升级前已入队且缺少摘要的动作不能继续执行。摘要只证明目录声明未变，不能证明业务页面回调的实际行为。宿主负责审查回调及其可能触发的自动保存。

页面动作认领后的超时、执行异常或服务间连接中断可能发生在业务操作已开始之后。此时返回 `PAGE_BRIDGE_RESULT_UNCONFIRMED`，助手应先提示用户核对业务记录。本次运行不再发起新的执行工具调用，已经并发开始的调用仍需核对。认领前由 Control 确认的超时仍表示业务动作未开始。

### 何时可以跳转或续接

| 信号 | 成立条件 | 宿主要做的事 |
| --- | --- | --- |
| `page.action.result.delivered` | Control 已接收动作回执。`createEafChat({ onEvent })` 返回的事件数据含 `requestId`、`actionKey`、`status`、`userConfirmed` | 关联原请求并核对成功状态与必要确认。不能据此判断整轮完成、页面已加载或业务已写入 |
| `page.action.result.settled` | 同一嵌入会话、同一服务端轨迹的 Supervisor 已完成，事件另带 `traceId` | 需要整页跳转时复核请求、状态和确认，再跳往预先允许的同源地址。等待、失败、取消、缺失可信轨迹或旧服务端无关联信息时不能据此跳转 |
| `page.navigation.ready` | 多文档应用已启用 `documentNavigation` 和 `onNavigate`，同会话同轨迹的确认、回执和持久等待状态均已就绪 | 仅登记宿主允许的目标。收到匹配信号后跳转，目标页用新令牌建立 Bridge，调用 `resumePageNavigation` 续接原流程，目标动作按目录另行确认 |

目标页加载和业务结果单独验证。取消、票据过期、身份变化或续接结果不明时保留提示，不重发原提问。

普通同标签页面切换可显式启用 `pageTransfer: true`，在空闲时用 `preparePageTransfer()` 预取短期一次性票据，目标页调用 `resumePageTransfer()`。`page.transfer.invalidated` 表示新一轮开始或上下文已清空，应立即丢弃旧票据。票据可暂存于当前标签的 `sessionStorage`，不能保存 Embed Token。新标签可能复制会话存储，宿主应使用 `noopener` 并避免有意共享，服务端只允许一次领取。旧服务端或没有业务登录会话绑定的系统不能使用该能力。服务端在领取时重新核验身份、目标页、对话代次和运行状态，失败不能把旧消息拼接到新会话。后台休眠、网络中断、复制标签或超时可能使票据失效，宿主应提示并安全重试。运行中的操作及不确定结果不会自动重发。

SDK 对话主题隔离于宿主页面。参数与导出类型以 [eafChat.ts](../ai-admin-front/src/sdk/eafChat.ts)、[eafPageBridge.ts](../ai-admin-front/src/sdk/eafPageBridge.ts)及生成的类型声明为准。

## 员工工具与样例

员工个人连接、写审批和审计见[开放协议](protocols.md)。后端身份桥、页面改造与整体验证可对照[芋道 ERP 接入实战](developer/yudao-example.md)。环境检查与证据要求见[运维](operations.md)。
