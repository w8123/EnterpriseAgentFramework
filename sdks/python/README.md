# FastAPI 业务系统接入

`reachai-fastapi` 2.0.1 支持 Python 3.10–3.13、FastAPI >=0.115,<1、Pydantic >=2.8.2,<3。SDK 与 Java/C# 共用 [业务系统 SDK 接入协议](../../docs/contracts/sdk-protocol.md)，提供项目注册、心跳、签名同步、显式业务方法、调用身份、Embed Token 和业务数据索引接入。HTTP API 是独立资产，使用平台的 OpenAPI 导入，不将 FastAPI 接口伪装为 Spring 来源。

构建 `python -m build`，使用平台提供的 SHA-256 校验 wheel 后，执行 `python -m pip install <wheel文件路径>`。依赖版本受 `pyproject.toml` 约束；实际部署应使用企业批准的依赖源和锁定文件。

## 配置与业务能力

```python
import os
from fastapi import FastAPI, Request
from pydantic import BaseModel
from reachai_fastapi import (
    ReachAI, ReachAIOptions, EmbedPrincipal, EncryptedFileCredentialStore,
    current_invocation,
)

app = FastAPI()
options = ReachAIOptions(
    registry_url=os.environ['REACHAI_REGISTRY_URL'],
    project_code=os.environ['REACHAI_PROJECT_CODE'],
    base_url=os.environ['REACHAI_BASE_URL'],
    enrollment_token=os.environ.get('REACHAI_ENROLLMENT_TOKEN', ''),
    allowed_origins=(os.environ['REACHAI_BUSINESS_ORIGIN'],),
)
store = EncryptedFileCredentialStore(
    os.environ['REACHAI_CREDENTIAL_FILE'],
    os.environ['REACHAI_CREDENTIAL_KEY'],
)

# 必须替换为业务系统真实登录态和数据授权，不能信任浏览器提交的身份。
async def resolve_employee(request: Request, agent_id: str) -> EmbedPrincipal | None:
    raise NotImplementedError('从已经认证的业务登录态解析用户、租户与业务会话')

async def apply_business_identity(identity, call_next):
    raise NotImplementedError('恢复业务用户身份并执行真实业务授权')

reach = ReachAI(options, credential_store=store,
                principal_resolver=resolve_employee,
                security_bridge=apply_business_identity)

class OrderView(BaseModel):
    order_id: int
    status: str

@reach.capability(name='order.query', title='查询订单', side_effect='READ',
                  business_identity_required=True,
                  parameter_names={'order_id': 'orderId'})
async def query_order(order_id: int) -> OrderView:
    caller = current_invocation.get()
    # 在真实业务数据中校验 caller 的用户、租户与订单权限。
    raise NotImplementedError('调用已授权的业务服务')

reach.mount(app)
```

宿主自行从受保护环境或秘密管理服务读取配置。`project_code` 必须已经是平台规范的小写编码。首次注册必须提供一次性 token 和支持持久化的 `CredentialStore`；也可显式提供 `app_key`、`app_secret`，但不可与 token 混用。`EncryptedFileCredentialStore` 使用宿主提供的 Fernet 密钥加密并原子创建凭据文件；密钥必须独立存储，不能放在凭据文件旁或提交源码。目录必须限制运行账号访问，Windows 须由宿主配置 ACL。密钥丢失不能自动重用 token。

SDK 在发送首次注册前持久化 pending 标记；响应丢失、进程中断或凭据保存失败后，不自动重放一次性 token。应先核对平台结果并恢复凭据；只有确认平台没有消费 token 后，才由运维人员按自己的恢复流程处理标记。多 worker 不应同时使用一次性 token：应先由单个实例注册，再为其他 worker 提供同一受保护凭据。

只同步显式登记的能力；调用 `reach.mark_empty_inventory_complete()` 才表示已确认完整清单为空。启动会注册并定时心跳；平台触发 `/reachai/registry/capabilities/sync` 时进行完整同步。默认回调 nonce 防重放存储只覆盖单进程；多 worker/多副本应注入实现 `CallbackNonceStore.claim(project_code, nonce, expires_at_ms)` 的共享原子存储，并确保故障时拒绝请求。

能力的参数和返回值要求明确类型；支持标量、可空值、类型明确的列表和非递归 Pydantic DTO。未知字段、缺失必需值、动态字典和递归 DTO 不会被当作有效契约。`required_roles` 是区分大小写的字符串元组，角色能力必须同时声明 `business_identity_required=True`。业务用户仍需由宿主检查，SDK 的身份和角色检查不替代行权限、事务或业务规则。`current_invocation` 是请求作用域上下文，异步并发任务之间隔离；`claims` 包含已验证令牌的只读字段，宿主必须自行核实其业务含义。

### 工作台首次接入

尚未选择业务模块时使用 `reach.mount(app, onboarding=True)`。此模式保留注册、心跳、离线和嵌入换票，不挂载同步和调用路由。此时请保持能力清单未配置，不要声明空清单。确认模块后，先声明所选业务方法，再改用默认的 `reach.mount(app)` 并重启，随后由平台触发同步。

## 嵌入和退出

SDK 将注册时的实例标识和语言写入签名换票请求，供工作台关联同一实例的回调和真实对话。浏览器不能指定这两个字段。首次同步后新开会话，在工作台核对换票来源与已注册实例是否一致。

`principal_resolver(request, agent_id)` 必须从宿主验证过的 Cookie 或会话取得 `EmbedPrincipal`；`attributes['tenantId']`、用户、角色和业务会话都不能来自浏览器提交字段。将实际业务页面来源写入 `allowed_origins`；broker 必须收到匹配的 `Origin`。对 Cookie 认证宿主还应使用现有 CSRF 策略。

业务退出时调用 `await reach.revoke_business_session(session_id)`，并由宿主负责网络失败后的可靠处理；只有服务端确认后才表示 ReachAI 撤销完成。浏览器只请求本系统 `/reachai/embed/token` 并得到短期 Token，不能接触项目密钥。前端对话组件与页面动作桥按[嵌入指南](../../docs/developer/embed-chat.md)接入。

## 业务数据索引

安装当前 wheel 后，在仓库根目录运行 `python sdks/python/examples/business_index.py`。示例用内存数据演示分页、提交后事件与按员工过滤，注册的只读能力 `orders.search(query)` 可供 Agent 和 Workflow 复用。查看[示例代码](examples/business_index.py)和[带签名的权限测试](tests/test_index_example.py)。实际接入时替换示例平台、业务库、身份桥和事务事件表。

独立异步 `ReachAiClient` 和 FastAPI 的 `ReachAI` 都提供 `business_index`。

```python
index = reach.business_index("orders")
await index.upsert({"bizId": "O-1", "revision": 1, "fields": {"name": "采购订单"}})
rows = await index.search_visible(
    {"query": "采购", "topK": 5},
    lambda ids: repository.load_visible_by_id(current_user, ids),
)
await index.delete("O-1", 2)
```

回调可同步或异步，按字符串 ID 返回当前用户可见的数据字典。使用 `await index.batch_upsert(records)` 写入一页，`await index.status(*ids)` 查询同步进度。通过 `IndexWriteError.receipt` 检查失败项。候选查询、初始化、事件与结构声明见[统一约定](../README.md#业务数据索引)。

在需要员工身份的只读业务方法内调用 `search_visible`，通过回调从业务库读取当前员工可见的记录。将该方法授权给目标 Agent 或用作 Workflow 节点。

## 模型资源、工作流驱动与本地单测

统一客户端 `ReachAiClient`（组合 `ReachAiResources` 与 `ReachWorkflowClient`）使用同一套项目精确正文签名：

- **项目资源调用（`/api/project-resources/{projectCode}/...`）**：支持 `generate`、`generate_json`、多轮 `chat`（支持 `ToolDefinition.from_callable(...)` / `from_pydantic(...)`、`image_urls` 多模态图片与 `ChatOptions(fallback_aliases=...)` 容灾降级）、强类型 `chat_structured(..., PydanticModel)`（服务端 JSON Schema 校验 + 自动自愈重试）、SSE `stream_chat`（`content.delta` / `reasoning.delta` / `tool_call.delta` / `usage`）、`embed` / `embed_one`、`rerank`、`search_knowledge` 以及版本化提示词库 `get_prompt` / `render_prompt`。
- **工作流驱动、资产定义与 CI 评测/埋点**：支持 `run`（含 `interrupt_before` / `interrupt_after` 动态断点）、`stream`（含 `message.delta`、`node.reasoning.delta` 与 `node.progress` 自定义进度事件，以及 `WorkflowRunOptions(conversation_id=...)`）、`start`、`await_completion`、`list_checkpoints` / `get_checkpoint` / `update_state` / `recover`、`submit_feedback` / `list_feedback`、`append_client_spans`、`signal`/`approve`/`reject`、`cancel`、`list_by_business_key`、`get_trace`、`run_batch` 与 `verify_webhook_signature`；提供 `ReachGraph.workflow(...)`（含 `cyclic_edge`、`state_reducer`、`dynamic_parallel`、`sub_workflow(..., allow_pause=True)`、`review_edit`）与 `ReachAgent.define(...)`（含 `handoff` 同项目移交与 `middleware` 脱敏/护栏/角色工具收敛），以及 `ReachEvalRunner`（数据集与轨迹断言 + 自动上报 `CI_EVAL` 反馈）与 `ReachTracer` / `@reach_traceable`。
- **进程内单测运行器（`LocalGraphRunner`）**：默认对平台治理节点 fail-closed；原生支持受控循环、状态归约、`DYNAMIC_MAP`、动态断点与 `fork_and_replay` 本地时间旅行，在 `pytest` 中可显式开启 `enable_interactive_testing=True`（本地测试 `REVIEW_EDIT` / `HUMAN_APPROVAL` 挂起与 `await runner.resume(...)`）、`allow_python_code=True`、`tool_aware_llm_bridge` 及 `mock_http` / `mock_mcp` / `sub_workflows`。

本地检索桥按库调用 `knowledge_bridge(knowledge_base_code, query, top_k, similarity_threshold)`。第四个参数未指定时为 `None`。宿主应将显式阈值传给检索服务，包括 `0`。

## 验证

在项目根目录安装 `.[test]` 后执行 `python -m pytest`。共享协议向量、无效签名和过期令牌、并发身份、注册结果不确定、主体解析和业务数据索引作用域均有测试。单元测试和测试夹具不代替独立业务系统、平台联调与目标环境验收。
