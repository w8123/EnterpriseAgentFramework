# 六种语言的能力声明写法

只给本轮对话中经开发者确认的方法加声明。能力名在项目内唯一；`title`、`description`、参数说明用中文。

## Java（Spring Boot，`reachai-capability-sdk`）

```java
import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel;

@ReachCapability(
        name = "erpReceivablePage",
        title = "查询应收款",
        description = "按客户和日期分页查询应收款",
        sideEffect = ReachSideEffectLevel.READ,
        businessIdentityRequired = true,
        implementationRevision = "receivable-rule-v1")
public PageResult<ReceivableRespVO> getReceivablePage(
        @ReachParam(name = "customerName", description = "客户名称", required = false) String customerName) {
    ...
}
```

- `@ReachCapability` 只放在方法上；`@ReachParam` 放在参数或 DTO 字段上。返回专用 DTO，只映射经授权的输出字段，在业务端排除敏感数据。
- `sideEffect` 默认是 WRITE，查询方法一定要显式写 `READ`。
- 声明所在模块需要依赖 `reachai-capability-sdk`（接入时一般已加）。
- 同一方法签名的业务规则会变化时，设置 `implementationRevision`。修改规则时同步更新该值，重新同步、评审接纳契约，并重新发布引用它的 Workflow。滚动部署期间，Starter 会拒绝与已固定修订不匹配的调用。
- 依赖当前员工、租户或数据范围的方法声明 `businessIdentityRequired = true`。云端调用时，由 Starter 验证签名，再由 `ReachAiSecurityContextBridge` 按受验证的身份建立业务登录上下文，调用后恢复原上下文。方法沿用原有角色和逐行权限检查；订单号等业务参数由 DTO 传递。
- 开发者要组合已选方法时，可在 Workflow Bean 使用 `.step("receivables", service::getReceivablePage)`。引用 Spring Bean 上带 `@ReachCapability` 的单入参、有返回值方法。多个业务字段可归入 DTO；现有多参数方法可用 `capability(节点编码, 已接纳的能力限定名).input(参数名, 表达式)` 逐项映射。JVM 本地执行只支持直接只读方法链，由宿主按当前员工授权。

## C#（ASP.NET Core，`ReachAI.AspNetCore`）

```csharp
[ReachCapability("erp.receivable.page", Title = "查询应收款", Description = "按客户和日期分页查询应收款",
    SideEffect = ReachSideEffect.Read, BusinessIdentityRequired = true)]
public Task<PageResult<ReceivableVo>> PageAsync(
    [ReachParam("customerName", Description = "客户名称", Required = false)] string? customerName)
```

- 所在类需要已通过 `AddCapabilitiesFrom<T>()` 注册；新类要补上这一行。
- `ReachSideEffect` 取值 `Read`、`Write`、`IdempotentWrite`、`Irreversible`。

## Python（FastAPI，`reachai_fastapi`）

```python
@reach.capability(name="erp.receivable.page", title="查询应收款", description="按客户和日期分页查询应收款",
                  side_effect="READ", business_identity_required=True)
async def page_receivables(customer_name: str | None = None):
    ...
```

- 必须在 `reach.mount(app)` 之前注册。

## Node.js（Express，`@reachai/node-sdk`）

```js
reach.capability({
  name: 'erp.receivable.page', title: '查询应收款', sideEffect: 'READ', businessIdentityRequired: true,
  inputSchema: { type: 'object', properties: { customerName: { type: 'string', description: '客户名称' } } },
  outputSchema: { type: 'object', properties: { total: { type: 'integer' } }, required: ['total'] },
  handler: async ({ customerName }) => receivableService.page({ customerName }),
})
```

- 输入、输出都要明确的 JSON Schema，不支持 `$ref`、递归和任意字典。
- handler 里用 `currentInvocation()` 拿到已验证身份，业务服务仍要校验数据权限。

## Go（net/http，`reachai`）

```go
err := client.RegisterCapability(reachai.Capability{
    Name: "erp.receivable.page", Title: "查询应收款", SideEffect: "READ", BusinessIdentityRequired: true,
    InputSchema: input, OutputSchema: output,
    Handler: func(ctx context.Context, args map[string]any) (any, error) { return svc.PageReceivables(ctx, args) },
})
```

## PHP（原生 PHP / Laravel / ThinkPHP，`reachai/php-sdk`）

```php
$reach->capability('erp.receivable.page', [$receivableService, 'page'], [
    'title' => '查询应收款', 'description' => '按客户和日期分页查询应收款',
    'sideEffect' => 'READ', 'businessIdentityRequired' => true,
    'parameters' => ['customerName' => ['type' => 'string', 'description' => '客户名称', 'required' => false]],
    'returns' => ['type' => 'object', 'properties' => ['total' => ['type' => 'integer', 'required' => true]]],
]);
```

- Laravel / ThinkPHP 写在实现 `ReachAI\CapabilityProvider` 的类里，并把类名加进 `config/reachai.php` 的 `capabilities`；原生 PHP 写在返回 `$reach` 的 `reachai.php` 里。
- 只有 `int`/`float`/`string`/`bool` 参数可以省略 `parameters`；数组、对象参数和结构化返回值必须显式声明。
- 业务方法里用 `ReachAI::currentInvocation()` 拿到已验证身份，业务服务仍要校验数据权限。

## 共同规则

- 读操作 `READ`；会改数据 `WRITE`；不可撤回 `IRREVERSIBLE`。
- 需要知道当前员工的操作设 `businessIdentityRequired`，不要在能力里写死用户或绕过业务权限。
- Java Starter 的 `ANNOTATED_ONLY` 模式默认在注册后同步声明。手动同步时按本包的 `triggerSdkSync` 流程操作，核对平台实际收到的契约。
