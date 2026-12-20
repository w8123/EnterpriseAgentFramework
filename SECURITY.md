# Security Policy / 安全政策

ReachAI 重视企业业务系统接入、身份传递、执行审批与软件供应链安全。如果您发现安全漏洞或潜在风险，请按本政策通过私有渠道负责任地向我们披露。

## 支持范围（Supported Versions）

| 分支 / 版本 | 安全更新支持 | 说明 |
| --- | --- | --- |
| `main`（开源仓库主分支） | ✅ 支持 | 持续接收安全修复与依赖升级 |
| 历史未打标提交 | ❌ 不支持 | 请升级至 `main` 最新提交 |

已发布版本的源码、签名与来源证明见[源码发布与验签](docs/release-source.md)。签名可用于核对历史制品。安全修复以主分支和发布说明为准，升级前请查阅[备份与升级步骤](docs/admin/operations.md)。

## 如何报告安全漏洞（Reporting a Vulnerability）

**请勿**通过公开的 GitHub Issue、Pull Request 或社区群直接披露尚未修复的安全漏洞。

请通过以下任一私有渠道提交报告：

1. **GitHub 私有漏洞报告（首选）**：
   前往 [GitHub Security Advisories](https://github.com/w8123/EnterpriseAgentFramework/security/advisories/new) 提交加密的私有漏洞报告。
2. **安全联系邮箱**：
   发送邮件至 `w8123@qq.com`，邮件标题建议注明 `[ReachAI Security]`。

为便于快速定位与验证，请在报告中尽量包含：

- 受影响的模块、服务、SDK 或部署方式（如 Control / Runtime / Knowledge / Model / Capability / 具体语言 SDK / 嵌入助手）；
- 漏洞类型与潜在影响范围（如越权、身份伪造、SSRF、注入、凭据泄露等）；
- 最小可复现步骤、请求示例或概念验证（PoC），以及脱敏后的日志片段；
- 如有修复建议或缓解措施，欢迎一并提供。

## 响应与协调披露周期（Response Timeline）

- **确认收到**：我们会在 **48 小时** 内回复并确认是否受理；
- **评估与计划**：确认复现后 **7 个自然日** 内告知影响评估与预计修复方案；
- **修复与披露**：修复验证完成后，我们会与报告方协商披露时间，并通过 GitHub Security Advisory 发布修复说明与升级建议（遵循负责任披露原则）。

## 安全架构与部署基线

ReachAI 在应用与运行时层面已建立多层安全边界，详细规则与当前验收状态请查阅：

- [身份与安全](docs/security.md)：凭证域隔离、登录限流与 CSRF、RBAC 权限码与作用域、ACL/写操作人工审批、内部 HMAC 防重放、出站 SSRF 防护与托管执行隔离；
- [当前边界](docs/status.md)：各项能力的当前实现范围、已知限制与目标环境验收要求；
- [运维与部署准入](docs/operations.md) / [安装 ReachAI](docs/admin/install.md)：生产部署前的凭据与账号加固要求。

对外部署前，请务必确认：

- 修改默认引导管理员密码（`REACHAI_BOOTSTRAP_ADMIN_PASSWORD`），并在正式环境按需关闭本地体验认证（`REACHAI_LOCAL_AUTH_ENABLED=false`）或接入企业身份源；
- 妥善保管并随数据库一起备份首次启动生成的密钥文件（`.reachai/secrets.properties`），严禁将明文凭据写入代码仓库、日志或工单；
- 涉及业务系统写操作、提交或审批的能力，应保持服务端 ACL 与写操作审批开启，真实业务系统自身保留最终鉴权与事务边界。
