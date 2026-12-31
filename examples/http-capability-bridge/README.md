# 用 FastAPI 接入已有 HTTP 接口

这个示例把经审核的 HTTP 清单登记为 ReachAI 业务方法。应用决定哪些只读方法可以执行，负责校验员工身份、调用业务系统，并只返回员工有权查看的结果。

## 接入

安装 [ReachAI FastAPI SDK](../../sdks/python/README.md)。在挂载 SDK 之前调用 `register`。以下示例假设宿主已配置 FastAPI 应用 `app`、SDK 配置 `options`、权限检查 `can_read` 和按员工获取业务会话的 `business_session`。

```python
from reachai_fastapi import ReachAI, current_invocation
from catalog_bridge import register

routes = [{
    "name": "orders.total", "label": "查询订单数", "description": "按门店查询订单总数",
    "matched": True, "eligible": True, "effect": "READ", "transport": "json",
    "verb": "GET", "path": "/shops/{shopId}/orders/total",
    "params": [{"name": "shopId", "in": "path", "type": "integer", "required": True}],
}]

async def authorize(identity, execute):
    if identity.capability_name not in allowed or not await can_read(identity):
        raise PermissionError()
    return await execute()

async def transport(route, path, query, body):
    async with business_session(current_invocation.get()) as client:
        response = await client.request(route["verb"], path, params=query, json=body,
                                        follow_redirects=False, timeout=10)
        response.raise_for_status()
        return str(response.json()["total"])

sdk = ReachAI(options, security_bridge=authorize)
allowed = register(sdk, routes, {"orders.total"}, transport)
sdk.mount(app)
```

`business_session` 应使用固定的业务服务地址，按已验证的租户和员工注入认证信息。由业务系统校验门店等数据权限。避免共享员工 Cookie 或转发调用方提供的认证头。

- 清单和授权名单由宿主维护。只允许匹配成功、可用、明确标为 `READ` 的 JSON GET 或 POST。只读性质需要审核，HTTP 动词本身无法证明。未知或不支持的授权会导致注册失败。
- 路径变量必须为必填字符串或整数，取值限字母、数字、下划线和连字符。查询参数支持标量和标量数组。POST 最多有一个请求体，可用 `fields` 描述嵌套对象。标量为 `string`、`integer`、`number`、`boolean`，数组用 `items` 声明标量类型。
- 未授权的方法仅登记。给助手授予 `allowed` 范围内的最少方法。新增或修改接口后重新审核清单和授权名单，重建 SDK 实例并同步目录。

## 让已核对的结果保留字段类型

原有清单默认仍声明为字符串。按员工权限投影并检查业务成功状态后，若宿主可直接返回对象或数组，在该操作声明下列结构。只有宿主明确返回 JSON 字符串时才额外设置 `resultEncoding="json-string"`。

```python
route["resultSchema"] = {
    "type": "object", "required": ["total"],
    "properties": {"total": {"type": "integer", "description": "订单总数"}}
}
# transport 返回 {"total": 0} 等原生对象，不再调用 str(total)
```

支持固定属性对象和数组，叶子为数字、整数、布尔值或字符串。必填字段不能为空，可选字段可缺省或为 null。拒绝额外字段、重复 JSON 键、非有限数、动态结构和未支持的约束。先在宿主拒绝失败、摘要及不完整结果，不能删除截断标志后冒充完整数据。返回上限为 6 层、10,000 个节点，字符串字段最多 4,096 字符，JSON 文本至多 2 MiB。

经审核的 `title` 和 `description` 随返回字段上报，用于按完整字段路径补齐语义。每项最多 400 个可打印字符，只能填写可公开的说明。不要携带响应样例、个人信息或凭据。修改返回结构后按执行契约变更处理，重新审核、核对关联并显式发布。仅增加字段说明不会扩大授权。

## 接入核对

只保留原方法。对暂未开放的条目，可在清单中填写 `reviewReason`，例如“待审核，需确认下游是否更新业务状态”。这段文字会进入方法说明，最多 260 个可打印字符。不要写入凭据、源码、员工数据或内部诊断日志。修改后重新同步和核对变更，只有通过审核并进入授权范围的方法才可执行。

开发者可以在隔离测试中使用 `test_contract_preview.py` 校验输入格式。`register_previews` 只接受 `OfflinePreviewSDK` 测试实例，拒绝向业务项目的 SDK 注册测试方法。测试实例使用合成身份，阻止向注册中心发出请求。测试通过不能证明业务规则允许提交。验证写入前应核对原业务权限、确认和审批要求。本示例只提供真实读取。

未匹配运行服务的声明会标明 `matched=false`。结构不完整的输入和附件只提供简短说明，不要提交文件、路径、凭据或个人数据。可选的 `observer` 能看到输入值，仅用于可控的合成测试。

## 可选的树形响应投影

当上游返回对象列表时，宿主可在 `transport` 内按审核过的策略提取字段，再把结果序列化为字符串。

```python
import json
from response_projection import project_tree

policy = {"fields": ["code", "name", "rate", "count", "total"],
          "children": "children", "maxDepth": 3, "maxNodes": 500}
result = json.dumps(project_tree(response.json(), policy), ensure_ascii=False, allow_nan=False)
```

根节点计为第一层，所有分支共享节点上限。子列表可以缺省、为空或为 `null`。每层都丢弃未选择的字段。选中字段只能为有限数值、字符串、布尔值或 `null`。字符串最多 4096 个字符，整数最多 256 位二进制。

策略最多允许 16 层、10000 个节点和 128 个字段。字段名由英文字母开头，仅含英文字母、数字、连字符和下划线，最多 128 个字符。大小写重复、与子列表同名或保留名称均被拒绝。策略或输入不合法时抛出 `ValueError`，调用方应终止此次响应。未配置树形策略时，继续使用宿主原有的结果投影。

## 离线验证

在已安装 SDK 依赖的环境里，从仓库根目录运行以下 PowerShell 命令。测试使用本地 SDK 源码、合成身份和进程内模拟传输，无需启动服务。

```powershell
$env:PYTHONPATH = (Resolve-Path sdks/python/src).Path
python -m unittest discover -s examples/http-capability-bridge -v
```
