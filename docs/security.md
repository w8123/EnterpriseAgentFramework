# 身份与安全

## 威胁模型与安全保证

平台保护企业身份、凭据、项目数据、业务写入和运行制品。浏览器、模型输出、导入文件、外部服务和待执行代码可能携带恶意内容。信任基础包括受控的宿主后端、正确配置的身份源、独立保管的密钥及部署方管理的主机。下表说明每次跨越信任边界时由谁作决定，以及如何验证拒绝路径。

| 威胁与边界 | 控制措施及其作用 | 可复查的证据 |
| --- | --- | --- |
| 浏览器冒用另一站点或员工的嵌入令牌 | 由业务后端建立员工身份，平台同时匹配令牌与来源，单独放行跨域请求不能替代身份验证 | [来源绑定测试](../services/reachai-control-service/src/test/java/com/enterprise/ai/control/platform/PlatformEmbedTokenOriginFilterTest.java) |
| 外部调用方伪造、修改或重放内部请求 | 接收服务验证调用身份、请求内容和时效，持久化 nonce 使同一请求不能重复获得授权 | [签名与重放测试](../services/reachai-runtime-service/src/test/java/com/enterprise/ai/runtime/internalauth/InternalServiceAuthFilterTest.java) |
| 有效项目凭据越权修改另一项目的索引 | 服务以已验证的项目身份限制目标作用域，拒绝路径中额外指定的其他项目 | [项目隔离测试](../services/reachai-knowledge-service/src/test/java/com/enterprise/ai/bizindex/service/BizIndexProjectScopeTest.java) |
| 模型建议触发越权写入或替换执行内容 | 在服务端核对写入权限与审批，受管任务使用运营方固定的来源、修订和命令，拒绝未知执行策略 | [写入授权测试](../services/reachai-knowledge-service/src/test/java/com/enterprise/ai/workflowwrite/KnowledgeWorkflowWriteAuthorizationTest.java)及[执行策略测试](../services/reachai-runtime-service/src/test/java/com/enterprise/ai/runtime/managed/ManagedSandboxPolicyRegistryTest.java) |
| 恶意市场地址将下载请求转到内部网络 | 对解析地址进行准入检查，实际连接绑定已核对的地址，减少重新解析带来的目标变化 | [市场传输测试](../services/reachai-control-service/src/test/java/com/enterprise/ai/control/skillmarket/SkillMarketHttpTransportTest.java) |
| 下载时替换源码或混入其他标签的文件 | 使用者需核对发布者工作流身份、摘要、标签与提交号，异常时应停止安装 | [源码验签](release-source.md)及[拒绝路径测试](../scripts/test_release_source.py) |

这些边界在自动化测试中通过夹具核对。生产部署仍需配置 HTTPS、密钥轮换、网络隔离、备份和审计。平台不能补偿已经被控制的宿主后端、失窃的管理员权限或业务系统缺失的对象级授权。模型输出可能出错，审批不能证明业务判断正确。独立进程也不能代替容器隔离。对外开放前按[部署准入](operations.md)验证真实环境的拒绝条件。

## 凭证域

| 主体 | 身份证明 | 边界 |
| --- | --- | --- |
| 平台管理用户 | Control 登录会话；浏览器传输为 HttpOnly Cookie + 非只读 `X-ReachAI-CSRF` | 平台权限码与 `GLOBAL` / `PROJECT` 作用域 |
| 业务系统应用 | Enrollment 后的项目凭据、精确请求体 HMAC、时间窗和持久化 nonce | 项目注册、心跳、能力同步、回调及项目签名 Workflow / 资源调用 |
| 业务终端用户 | 业务后端从已认证登录态换取的短期 Embed / 调用身份（绑定业务会话与 `Origin`） | 真实租户、外部用户编号与业务角色；业务系统退出可联动撤销 |
| 员工 AI 工具 | 绑定员工与允许系统的个人连接密钥（服务端仅存摘要） | 实时校验员工状态、来源账号有效性、业务角色、MCP 服务范围与写操作审批 |
| 平台用户 AI 工具 | 平台账号在个人中心创建的独立连接密钥 | 创建时角色权限与当前实时权限的交集、资源范围、修订校验与本人审核 |
| AI Coding 客户端 | 项目 `X-ReachAI-AiCoding-Key` 或经平台 MCP 一次性领取码绑定的任务身份 | 项目级资产 API 与任务级交付协议分别鉴权。控制台按当前登录会话签发[领取码](contracts/public-routes.md)，任务通过平台 MCP 绑定连接 |
| MCP / A2A 客户端 | 各自协议凭证与受治理 Principal | 固定发布修订、工具 scope、信任策略与传输审计 |
| Workflow 对外 API 调用方 | 单个 Workflow 的总开关 + 命名 API Key（服务端仅存 SHA-256 摘要，支持过期时间与单 Key 每分钟滑动窗口限流） | 以 `WORKFLOW_EXTERNAL_API` 非人工身份仅访问该 `workflowId` 已发布版本与隔离文件，拒绝人工审批与页面动作节点 |
| 内部服务 | 受签名的服务身份、执行信封、精确请求体 HMAC 与防重放 nonce 表 | 调用方、目标资源、真实操作者与时间窗校验，容量或密钥缺失时失败关闭 |

九类凭证严格隔离，不可跨域混用；浏览器请求体、URL 参数、模型输出或协议 metadata 均不能提升或伪造可信身份。明文密钥不进入日志、Trace、代码仓库、审批载荷或任务产物。

A2A 入站 API Key 只接受带 `{a2a-sha256-v1}` 标识的凭据。Control 对完整密钥按用途作 SHA-256 预哈希，再用 BCrypt 校验。无法验证的凭据需重新签发。出站凭据按各自协议管理。

## 平台登录

本地密码只接受 BCrypt 散列。无有效散列的账号无法使用本地密码登录，需要管理员重置。业务系统认证源受独立配置约束。

同一 Origin 的窗口与标签页共享服务端会话 Cookie，前端启动先请求 `/api/platform/auth/me` 恢复身份；JavaScript 不读取或落盘会话凭据，非只读 Cookie 请求由 [PlatformConsoleAuthInterceptor](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/identity/PlatformConsoleAuthInterceptor.java) 强制核验 `X-ReachAI-CSRF`。

```text
初始化 → /me
  有效会话 → 当前会话未确认欢迎提示则先确认 → 进入对应角色工作台
  明确失效 → 登录页
  网络故障 / 超时 / 服务不可用 → 不可用提示与重试（不当作退出登录）
```

### 业务系统认证源与员工本人业务令牌

除平台本地账号与标准 OAuth / OIDC 认证源外，「运行与治理 → 身份与权限 → 认证源 → 用业务系统账号登录」支持「**只有登录接口**」模式，让无法改造 SSO 的存量系统零代码接入员工登录：

- **零改动登录核验与防爆破限流**：员工在 ReachAI 登录页输入业务系统账号密码，Control 调用业务系统既有登录接口核验（支持 JSON 或表单模板、`{{username}}` / `{{password}}` / `{{password_md5}}` 及可选用户信息接口），密码不落盘、不记日志；可配置首次登录自动赋予的「默认角色」。按账号与连接来源分别限流（10 分钟内失败 5 次锁定，正在验证中的请求同样占用配额，计数容量不足时拒绝新增验证）。来源仅取容器 `remoteAddr`，业务代码不信任客户端自报的 `X-Forwarded-For` / `X-Real-IP`（反代环境须在入口代理解析并配置容器可信代理范围）。
- **用员工自己的业务令牌调用接口**：认证源支持配置「调用身份」策略——`共用凭据`（默认）、`优先员工本人`、`只用员工本人`。员工经该认证源（OAuth 或只有登录接口）登录后，业务系统签发的令牌使用 AES-GCM（AAD 绑定租户/项目/用户/认证源）加密持久化至 `control_employee_business_token`（最长 7 天，支持多 Control 实例共享，员工退出登录立即跨实例撤销）。当员工通过个人 AI 工具、嵌入式助手（`EMBED_SESSION`）或本人名义的自动化调用**同站点**且采用 Bearer / 请求头 API Key 鉴权的业务 HTTP API 时，Runtime 每次调用前实时向 Control 查询最新策略与员工令牌（不缓存授权答复）：业务系统返回 401 时立即吊销该令牌并要求重登，**写操作绝不静默降级回共用凭据重放**。
- **企业微信 / 飞书移动端网页免登与首次绑定**：「认证源配置」支持登记企业微信自建应用（`CorpID` / `AgentId` / 加密 `Secret` 及可选 `WW_verify_*.txt` 可信域名校验文件）与飞书网页应用（`App ID` / 加密 `App Secret`）。在手机企微或飞书内打开时走带 HttpOnly `state` Cookie 保护的静默 OAuth2：优先精确匹配 `control_platform_user`（`wecom_user_id` / `feishu_user_id`，`utf8mb4_bin` 区分大小写）签发管理端/个人工作台会话，其次匹配 `control_business_user` 签发员工个人页短期票据；未绑定或免登失败自动回退到手机端账号密码登录页（`im_skip=1` 防死循环），已通过企微/飞书核验但尚未绑定的会话由服务端签发一次性 10 分钟 HttpOnly `reachai_im_bind` 票据，首次账密或业务 SSO 登录成功且双方均未占用时自动绑定（绝不信任浏览器提交的企微/飞书 ID），管理员亦可随时在「账号与权限」与「业务用户目录」手动填写或清空解绑。手机端仅开放普通用户与管理者高频视图（对话办事、工作流应用、待办审批、使用情况、运营概览与记忆），开发者接入编排与系统配置路由在手机端统一拦截提示前往电脑端操作。

## 平台角色与业务权限

| 工作台 / 角色 | 主要职责 |
| --- | --- |
| `DEVELOPER`（开发人员） | 按授权项目接入业务系统、维护业务方法与 HTTP API，编排和发布 Agent / Workflow / Skill / 知识库，配置 MCP 与 A2A |
| `MANAGER`（管理人员） | 上线运营智能体、在「消息与待办」处理写操作审批、查看员工 AI 使用情况与主动感知洞察、配置评测与自动化、管理业务用户与调用权限 |
| `PLATFORM_ADMIN`（平台管理员） | 管理平台全局配置、账号与角色、认证源、内网出站白名单与平台级模型目录 |
| `我的`（全员个人工作台） | 所有交互登录用户均可进入 `/me`、`/me/work`、`/me/conversations` 与 `/me/apps`。每个来源独立核验归属和权限。旧审批链接转入消息与待办 |

角色只是权限码集合模板；切换工作台仅改变侧栏导航与概览视图，后端始终按 [PlatformPermissions](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/identity/PlatformPermissions.java) 与 [PlatformConsolePermissionPolicy](../services/reachai-control-service/src/main/java/com/enterprise/ai/control/identity/PlatformConsolePermissionPolicy.java) 校验精确权限码与项目/全局作用域，并维持“保留最后一个有效全局管理员”不变量。平台管理权限与业务终端用户的 Tool ACL 完全分离：管理端试调用使用项目测试身份，员工调用使用真实业务身份，互不冒充。

## 执行保护

- **默认拒绝的 Tool ACL**：只有明确匹配 `ALLOW` 才放行，`DENY` 始终优先；未知、查询失败或缺少风险契约一律拒绝。
- **副作用分级与固定风险下限**：`READ` 可自动执行；`PAGE_ACTION` 校验明确页面意图、会话归属与服务端目录摘要；`WRITE` 按入口、项目策略和当前步骤直接办理、由本人确认或提交审批（确认或审批绑定真实目标、输入、固定版本与身份）；`IRREVERSIBLE` 默认拒绝。非幂等写操作绝不因超时或断流自动重发（包括 HTTP API「登录换令牌」仅对只读/幂等请求在 401 时重登重试一次）。
- **出站 SSRF 防护与内网热白名单**：所有外部 HTTP API、接口文档导入、Webhook 回调与外部 MCP 调用均校验解析后的目标 IP，默认拦截回环、私网、链路本地、云元数据地址与 ReachAI 自身服务端口。企业内网业务系统由平台管理员在「接口鉴权 · 内网地址白名单」（`runtime_http_egress_host`，支持限定端口与所属业务系统，5 秒内热生效）显式放行，出站连接池按 `(host, pinnedIp)` 绑定固定 IP 防止 DNS Rebinding；云元数据与平台自身端口始终禁止放行。
- **不可信输入隔离**：Skill 包文本、知识库切片、页面上下文、外部 API 响应与远端 Agent 返回均视为待处理数据，不赋予系统指令、数据库或凭据访问权。

## 托管执行隔离

Managed Executor 的 Workspace、Worker 与 Runtime 控制面物理分离。生产准入要求非 root 运行、只读根文件系统、Linux capabilities 裁剪、seccomp、CPU/内存与 wall-time 硬上限、受控出站白名单、短期作用域凭据 Broker、Artifact 留存上限与跨租户隔离；Worker 容器不持有平台主密钥、数据库密码或集群管理权限。部署准入与攻防验收条件见 [运维](operations.md)。
