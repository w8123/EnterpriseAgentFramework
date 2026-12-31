# Node.js（Express）后端接入

> 验证情况：按 SDK 契约编写，尚未在真实项目验证。

## 适用范围

Node.js 20+，Express 4.18–5.x。

## 准备

1. 调用 `reachai_onboarding_resources` 获取所有语言的 `sdkArtifacts` 和 `skillPackageUrl`，选择当前语言制品。注册地址使用 AI 所连接的 ReachAI 平台根地址 `{{reachaiUrl}}`，从业务服务确认该地址可达。首次接入先确认项目编码「{{projectCode}}」，用 `reachai_onboarding_enrollment_request` 申请，按平台审批规则回读本人批准结果，再由原连接用 `reachai_onboarding_enrollment_execute` 获取一次性令牌。注册成功后项目出现在工作台。
2. 所有密钥（Enrollment Token、AppKey / AppSecret、凭据加密密钥）只放环境变量或密钥管理器，不写进代码、配置文件、日志和浏览器。
3. ReachAI 的制品地址不是 Maven / NuGet / npm / pip / Go 模块仓库，按清单里的 `downloadUrl` 下载并校验 `integritySha256`，不要猜仓库地址。

## 系统基础接入

以下示例针对新项目。已有集成请保留现有配置和声明，不替换业务清单，不触发同步。

1. 从 `sdkArtifacts` 选择 Node 制品，下载 `@reachai/node-sdk` 的 tgz 并校验 SHA-256，`npm install <已校验的tgz> express`。
2. 配置 `ReachAI`、`EncryptedFileCredentialStore`、`principalResolver`、`securityBridge`。SDK 2.x 挂载前须核实完整清单。仅限已确认尚无任何能力的新项目，可先调用 `reach.markEmptyInventoryComplete()`。已有来源或清单不明确时不得标记为空，先核对实际声明。再挂路由。

```js
app.use(createReachRouter(reach))
app.listen(port, async () => { await reach.start() })
process.on('SIGTERM', async () => { await reach.stop() })
```

3. 注册地址用连接 ReachAI 的平台根地址、项目编码 `{{projectCode}}`；首次注册由业务代码读取 `REACHAI_ENROLLMENT_TOKEN` 并传给 `enrollmentToken`，配置应用包外的 `EncryptedFileCredentialStore`；凭据加密密钥是 32 字节随机值的标准 Base64，通过安全环境提供。
4. 多 worker 部署要共享受保护的凭据和原子 nonce 存储（默认 nonce 存储只覆盖单进程）。
5. 详细说明见 reachai-onboarding Skill 的 `references/node-sdk-access.md`。

## 自检

- [ ] 业务系统启动日志里能看到注册成功，ReachAI 项目详情里实例在线。
- [ ] 需要对话时，按嵌入指引核对真实业务登录、换票、消息和退出。
- [ ] 让 AI 调用 `reachai_doctor`（projectCode="{{projectCode}}"），「业务系统 SDK 实例」为 PASS。

## 业务资源接入（仅限另行委托）

用 `reach.capability(...)` 声明能力及输入输出 JSON Schema，再挂路由。撤去新项目空清单标记。

按 `business-resources` 指南核对完整来源清单和授权，在「业务资源管理 → 业务能力」同步 SDK，确认契约和改动影响。单独验收所选资源。

- [ ] 用一个只读业务方法试调用成功，结果和业务系统页面上一致。
- [ ] 换一个权限更低的账号，看不到 / 调不了没有权限的数据。

## 常见问题

- **注册失败 401 / 403**：注册凭据不对或已用过；一次性 Enrollment Token 只能用一次，注册结果不确定时不要自动重用。
- **ReachAI 调不到业务系统**：`BaseUrl` 必须是 ReachAI 服务器能访问到的地址，经网关时转发 `/reachai/**` 并保留签名请求头。
- **能力没出现**：首次启动只注册和心跳，不会自动同步；需要接入业务资源时再到「业务资源管理」核对和同步。
- **普通 HTTP 接口**：不是 SDK 能力的接口用 HTTP API 导入（OpenAPI / curl），不要伪装成 SDK 能力。
