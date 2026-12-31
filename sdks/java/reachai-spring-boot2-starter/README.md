# Spring Boot Starter

Java 8 兼容的业务系统自动装配接入模块，同时包含 Spring Boot 2 的 `spring.factories` 与 Spring Boot 3 的 `AutoConfiguration.imports` 元数据。提供项目与实例注册、心跳、能力发现与签名同步回调、业务调用验签、代码定义 Agent/Workflow 启动登记、自动装配客户端、嵌入对话令牌换取与主动感知采集。已有旧版 Spring 项目请先核对[兼容测试范围](../../../docs/developer/java-starter.md#开始前你需要)。

```xml
<dependency>
  <groupId>com.enterprise.ai</groupId>
  <artifactId>reachai-spring-boot2-starter</artifactId>
  <version>2.0.1</version>
</dependency>
```

只声明注解或模型/工作流定义的子模块可仅依赖 [Capability SDK](../reachai-capability-sdk/README.md)。实际接入版本与安装命令取自平台项目接入工作台清单，与具体宿主框架版本的兼容性通过目标项目构建验证。

## 核心装配能力

- **项目注册、心跳与受保护凭据**：配置 `reachai.registry.url`、首次一次性 `enrollment-token`、`credential-store-path` 及 `reachai.project.*`（示例见 [系统接入](../../../docs/integration.md)）。首次注册成功后将长期项目凭据原子写入应用包外的受保护存储，不持久化一次性 Enrollment Token；注册结果未知或落盘失败时不自动重放一次性令牌，由操作人先核对平台项目状态后恢复。多副本部署须为并发实例区分 `reachai.project.instance-id` 并共享受保护项目凭据；同一业务门户下多个后端微服务共用同一 `reachai.project.code` 时，为各服务分别设置唯一的 `reachai.project.service-code` 及各自可达的 `base-url`、`context-path`。
- **业务方法与 Spring MVC 接口发现**：按 `reachai.capability.scan-mode` 与 `scan-packages` 扫描 `@ReachCapability` 公开方法（可选发现 Spring MVC HTTP 接口及完整入出参结构），经签名回调同步至 Capability 服务供评审接纳。
- **代码定义登记与平台客户端自动装配**：自动发现容器中的 `ReachWorkflow`、`ReachAgentGraph` 与 `ReachAgent` Bean 并在启动后按修订同步至平台草稿；同时自动装配项目签名的 `ReachWorkflowClient`、`ReachAiResources` 与 `ReachAiAgentGraphClient`（用于上报 [JVM 本地只读运行器](../reachai-workflow-jvm/README.md) 事件），详见 [Java 定义 Agent 和 Workflow](../../../docs/developer/java-definitions.md)。
- **业务身份桥与嵌入会话联动**：
  - `ReachAiSecurityContextBridge`：在执行业务方法前将平台已验签的调用身份还原为业务系统的登录用户、租户与角色；
  - `ReachAiEmbedPrincipalResolver`：从宿主服务端已认证会话解析员工身份，配合 `POST /reachai/embed/token` 签发绑定 `Origin` 与业务会话的短期 Embed Token；业务用户退出登录时通过客户端调用会话撤销接口并保障失败重试；
  - `bizindex` 业务数据索引：通过 `ReachAiClient` 同步记录和检索候选，在业务方法中按员工权限读取最新数据。
- **员工操作主动感知（可选）**：开启 `reachai.activity.enabled=true` 后，异步脱敏上报已登录员工的浏览器接口路径模板、搜索词与业务失败原因（手机号/邮箱/长数字打码，平台收到员工标识后按隐名设置采用项目隔离 HMAC，不发送请求与响应正文），供管理人员在「AI 使用情况 · 员工操作」归纳常用流程并在页面助手推送快捷操作（平台关闭采集后自动停报）。

业务系统的登录拦截器只放行由 Starter 验签保护的 `/reachai/**` 回调与调用路径（`/reachai/embed/token` 仍须经过宿主业务登录与 CSRF 校验），不削弱原业务系统的数据权限与事务边界。安全规则见 [身份与安全](../../../docs/security.md)。

## 业务数据索引

注入 `ReachAiClient` 后调用 `client.businessIndex("orders")`，也可注入 `ReachAiBusinessIndexClient` 后调用 `indexClient.index("orders")`。两条入口共享[Java 8 索引客户端](../reachai-capability-sdk/README.md#业务数据索引)与项目签名传输。业务代码显式调用 `declare(OrderIndexRow.class)` 提交声明，启动时不会自动覆盖平台配置。
