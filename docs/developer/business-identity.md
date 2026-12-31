# 业务身份桥：让 AI 以员工本人身份办事

> 适合：开发者。读完你会明白 ReachAI 怎么把「谁在问」传到业务系统，并能写出业务系统这一侧的两段代码。

## 为什么需要它

员工张三在助手里问「我负责的客户有哪些」，业务系统要按张三的权限查，而不是按某个管理员账号查。ReachAI 自己不知道张三在业务系统里能看什么，所以要由业务系统告诉它「当前是谁」，再在执行时把这个人还原回来。

这件事分成两段，各由一个接口负责：

```text
员工在业务页面打开助手
   │  ① 身份解析：业务后端从登录态里取出「张三，角色 sales」
   ▼
ReachAI 签发短期令牌，AI 开始干活
   │  ② 身份桥：调用业务方法时，令牌里的张三被还原成业务系统的登录用户
   ▼
业务方法按张三的数据权限执行
```

员工在自己的 Codex 里用 MCP 时，第 ① 步换成「员工在业务系统里生成个人连接」，第 ② 步完全一样。

## 三条铁律

1. **身份只能来自业务系统服务端已验证的登录态。** 不能用浏览器请求里传来的用户 ID、角色、租户。
2. **身份缺失就拒绝。** 不能把「没有身份」默认当成管理员或某个公共账号。
3. **业务系统保留最终的数据权限和事务校验。** ReachAI 传身份，不替你判断张三能不能看某条订单。

## 第 1 段：身份解析（嵌入助手时需要）

Java 实现 `ReachAiEmbedPrincipalResolver`。Starter 提供 `POST /reachai/embed/token`，业务页面上的助手调这个接口换令牌，Starter 会调用你的解析器：

```java
@Component
public class MyEmbedPrincipalResolver implements ReachAiEmbedPrincipalResolver {

    @Override
    public ReachAiEmbedPrincipal resolve(String agentId) {
        LoginUser user = SecurityUtils.getLoginUser();   // 业务系统自己的登录态
        if (user == null) {
            return null;                                 // 未登录，Starter 返回 401
        }
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("tenantId", "default");
        return new ReachAiEmbedPrincipal(
            String.valueOf(user.getId()),    // 业务系统里的用户 ID
            String.valueOf(user.getId()),    // 全局用户 ID，没有统一身份时同上
            user.getNickname(),              // 显示名
            user.getRoleCodes(),             // 角色编码，用于 ReachAI 的「调用权限」
            attributes);
    }
}
```

当前 Embed 换令牌接口只接受平台租户 `default`，也可以省略 `attributes.tenantId`。传入项目编码或业务自己的租户编号会返回 403。业务系统有多个租户时，请使用跨租户唯一的外部用户标识，调用时在业务后端按可信映射恢复所属租户并检查数据权限。不能把所有业务用户直接映射到同一个业务租户。

返回的角色编码会用在管理人员配置的 [调用权限](../manager/permissions.md) 里，比如「只有 sales 角色能让 AI 新建客户」。

想让员工退出登录后助手令牌立刻失效，可以再传第六、七个参数：业务登录会话的不可逆标识和过期时间，并在退出时调用撤销接口。见 [在业务页面嵌入助手](embed-chat.md#第-3-步退出登录时)。

## 第 2 段：身份桥（调用业务方法时需要）

Java 实现 `ReachAiSecurityContextBridge`。平台每次调用业务方法，Starter 验签后把身份放在 `context` 里交给你，你建立登录上下文、执行、再恢复原状：

```java
@Component
public class MySecurityBridge implements ReachAiSecurityContextBridge {

    @Override
    public Object runWith(ReachAiInvocationContext context, Invocation invocation) throws Exception {
        String userId = context.getExternalUserId();
        if (userId == null || !"default".equals(context.getTenantId())) {
            throw new AccessDeniedException("需要有效的业务用户身份");
        }
        User user = userService.getEnabledUserByExternalId(userId);
        if (user == null) {
            throw new AccessDeniedException("当前身份无法映射到可用用户");
        }
        SecurityContext old = SecurityContextHolder.getContext();
        try {
            SecurityContextHolder.setContext(buildContextFor(user));  // 建立业务系统的登录上下文
            return invocation.proceed();                              // 执行业务方法
        } finally {
            SecurityContextHolder.setContext(old);                    // 一定要恢复
        }
    }
}
```

`context` 里还有 `getCapabilityName()`、`getAgentId()`、`getTraceId()`，建议写进日志，出问题时能和 ReachAI 运行中心对上。

完整的真实例子见芋道补丁里的 `YudaoReachAiSecurityBridge` 和 `YudaoReachAiEmbedPrincipalResolver`：[芋道 ERP 接入实战](yudao-example.md)。

其他语言的 SDK 里，这两段分别叫 `PrincipalResolver` 和 `SecurityBridge`，意思一样，见 [其他语言 SDK](other-sdks.md)。

## 放行 /reachai 路径

平台回调和业务方法调用只对实际启用的服务端路由放行宿主登录拦截，仍须由 Starter 验证签名或调用令牌。

浏览器调用 `POST /reachai/embed/token` 换票必须保留宿主登录校验，由 `ReachAiEmbedPrincipalResolver` 读取当前已验证的用户。不要整体放行 `/reachai/**`。

## 记得声明 businessIdentityRequired

业务方法里只要用到了「当前用户」，就在声明里加 `businessIdentityRequired = true`。平台看到这个标记，会直接拒绝没有员工身份的调用，比如：

- Workflow Studio 里的「只读试运行」（用的是项目测试身份）；
- Agent 调试页（用的是你的平台账号）；
- 自动化选择了服务账号，或员工委托的原授权人、原员工账号已失效。执行身份不会自动切换。

这些地方调不通是**预期行为**，不是 bug。自动化仅在人员目录能核实版本授权人拥有当前项目中唯一有效的员工账号时，才会使用该员工身份。旧版运行时用户映射不再授予执行权限，升级时请按[执行身份说明](../manager/automations.md#自动化用谁的身份办事)核对归属。这类方法要在业务页面的助手里、或员工自己的 AI 工具里，用真实员工账号验证。

## 怎么验证

### 把三种身份写进 Java CI

把 [SignedCapabilityFixture.java](../../sdks/java/reachai-spring-boot2-starter/src/test/java/com/enterprise/ai/reach/spring/testsupport/SignedCapabilityFixture.java) 复制到业务项目的 `src/test/java/com/enterprise/ai/reach/spring/testsupport/`。它用每次测试生成的项目凭据签发回调，经过 Starter 验签并执行测试 Spring 容器中的业务方法和身份桥。准备两个角色相同的有效测试账号，给其中一人创建一条测试订单，在 JUnit 中调用同一个业务方法。

```java
SignedCapabilityFixture callbacks = new SignedCapabilityFixture(context, "order-service");
Map<String, Object> order = Collections.<String, Object>singletonMap("orderNo", ownerOrderNo);
List<String> roles = Collections.singletonList("mall-user");
Object owned = callbacks.invoke("order.status", "v2",
        ReachAiInvocationClaims.builder().externalUserId(ownerId).roles(roles), order);
assertEquals(ownerOrderNo, ((OrderStatus) owned).getOrderNo());

ResponseEntity<?> other = (ResponseEntity<?>) callbacks.invoke("order.status", "v2",
        ReachAiInvocationClaims.builder().externalUserId(otherId).roles(roles), order);
assertEquals(422, other.getStatusCodeValue());
assertEquals("CAPABILITY_BUSINESS_REFUSED", ((Map<?, ?>) other.getBody()).get("code"));

ResponseEntity<?> app = (ResponseEntity<?>) callbacks.invoke("order.status", "v2",
        ReachAiInvocationClaims.builder().roles(roles), order);
assertEquals(403, app.getStatusCodeValue());
assertEquals("CAPABILITY_BUSINESS_IDENTITY_REQUIRED", ((Map<?, ?>) app.getBody()).get("code"));
```

把方法名、实现修订、角色和 `OrderStatus` 换成自己的实现。示例的查询方法声明 `businessIdentityRequired = true`，并用 `ReachBusinessRefusal` 表达无法查看订单。若业务还有租户范围，在测试身份中设置相应租户。保留真实的数据归属判断，只为数据访问提供测试库或固定记录。将这些用例随 `mvn test` 运行。可参考 [完整的 JUnit 示例](../../sdks/java/reachai-spring-boot2-starter/src/test/java/com/enterprise/ai/reach/spring/testsupport/CurrentUserReadContractTest.java)。

### 在业务页面验收

1. 用两个权限不同的业务账号，在业务页面的助手里问同一个问题，结果应该不同，并且和各自在业务系统页面上看到的一致。
2. 退出登录后，助手应该提示重新登录，不能继续查。
3. 去 ReachAI「运行中心」打开这次运行，能看到调用的业务方法和执行身份。

## 遇到问题

**调用返回「需要有效的业务用户身份」。** 说明调用没有带员工身份，看是不是在 Studio 试运行或 Agent 调试里测的。换到业务页面助手里测。

**业务方法里拿到的当前用户是空的。** 身份桥里建立的上下文和业务代码读取的上下文不是同一个（比如多租户框架有自己的 ThreadLocal）。参考芋道补丁，同时设置租户上下文。

**业务系统返回 HTTP 200，但里面是 403 业务码。** 有些系统（比如芋道）用统一包装返回错误。ReachAI 会识别常见包装里的业务码并判为失败；你自己的包装格式不同时，在方法里直接抛异常更稳妥。

## 下一步

- [核对业务能力](capabilities.md)
- [身份与安全（参考）](../security.md)
