# Python（FastAPI）后端接入

> 验证情况：按 SDK 契约编写，尚未在真实项目验证。

## 适用范围

Python 3.10–3.13，FastAPI 0.115 至 1.0 之前，Pydantic 2。

工作台首次接入时，可先用 `reach.mount(app, onboarding=True)` 注册服务并验证嵌入。此时不声明业务能力或空清单，SDK 不挂载同步与调用路由。保留已有项目的正常挂载和声明。

## 准备

1. 调用 `reachai_onboarding_resources` 获取所有语言的 `sdkArtifacts` 和 `skillPackageUrl`，选择当前语言制品。注册地址使用 AI 所连接的 ReachAI 平台根地址 `{{reachaiUrl}}`，从业务服务确认该地址可达。首次接入先确认项目编码「{{projectCode}}」，用 `reachai_onboarding_enrollment_request` 申请，按平台审批规则回读本人批准结果，再由原连接用 `reachai_onboarding_enrollment_execute` 获取一次性令牌。注册成功后项目出现在工作台。
2. 所有密钥（Enrollment Token、AppKey / AppSecret、凭据加密密钥）只放环境变量或密钥管理器，不写进代码、配置文件、日志和浏览器。
3. ReachAI 的制品地址不是 Maven / NuGet / npm / pip / Go 模块仓库，按清单里的 `downloadUrl` 下载并校验 `integritySha256`，不要猜仓库地址。

## 系统基础接入

以下示例针对新项目。已有集成请保留现有配置和声明，不替换业务清单，不触发同步。

1. 从 `sdkArtifacts` 选择 Python 制品，下载 `reachai-fastapi` wheel 并校验 SHA-256，在项目虚拟环境里 `python -m pip install <已校验的wheel>`。
2. 初始化并挂载：

```python
import os
from reachai_fastapi import ReachAI, ReachAIOptions, EncryptedFileCredentialStore

store = EncryptedFileCredentialStore("/var/lib/myapp/reachai.cred", os.environ["REACHAI_CREDENTIAL_KEY"])
reach = ReachAI(
    ReachAIOptions(
        registry_url=os.environ["REACHAI_REGISTRY_URL"],     # 连接 ReachAI 的平台根地址
        project_code="{{projectCode}}",
        base_url=os.environ["REACHAI_BUSINESS_BASE_URL"],      # ReachAI 能访问到
        enrollment_token=os.environ.get("REACHAI_ENROLLMENT_TOKEN"),
        allowed_origins=("https://erp.example.com",),
    ),
    credential_store=store,
    principal_resolver=resolve_principal,    # 从业务登录态返回 EmbedPrincipal
    security_bridge=security_bridge,         # 调用前恢复业务身份
)

reach.mount(app, onboarding=True)
```

3. 首次注册用 `REACHAI_ENROLLMENT_TOKEN`，配置应用包外的加密凭据存储路径和安全提供的 `REACHAI_CREDENTIAL_KEY`。详细说明见 reachai-onboarding Skill 的 `references/python-sdk-access.md`。

## 自检

- [ ] 业务系统启动日志里能看到注册成功，ReachAI 项目详情里实例在线。
- [ ] 需要对话时，按嵌入指引核对真实业务登录、换票、消息和退出。
- [ ] 让 AI 调用 `reachai_doctor`（projectCode="{{projectCode}}"），「业务系统 SDK 实例」为 PASS。

## 业务资源接入（仅限另行委托）

确认业务范围后，声明真实方法并恢复默认挂载。按实际契约实现下列示例的函数体，重启服务后再同步。

```python
@reach.capability(name="order.query", side_effect="READ", business_identity_required=True)
async def query_orders(keyword: str) -> list[dict]:
    ...

reach.mount(app)
```

按 `business-resources` 指南核对完整来源清单和授权，在「业务资源管理 → 业务能力」同步 SDK，确认契约和改动影响。单独验收所选资源。

- [ ] 用一个只读业务方法试调用成功，结果和业务系统页面上一致。
- [ ] 换一个权限更低的账号，看不到 / 调不了没有权限的数据。

## 常见问题

- **注册失败 401 / 403**：注册凭据不对或已用过；一次性 Enrollment Token 只能用一次，注册结果不确定时不要自动重用。
- **ReachAI 调不到业务系统**：`BaseUrl` 必须是 ReachAI 服务器能访问到的地址，经网关时转发 `/reachai/**` 并保留签名请求头。
- **能力没出现**：首次启动只注册和心跳，不会自动同步；需要接入业务资源时再到「业务资源管理」核对和同步。
- **普通 HTTP 接口**：不是 SDK 能力的接口用 HTTP API 导入（OpenAPI / curl），不要伪装成 SDK 能力。
