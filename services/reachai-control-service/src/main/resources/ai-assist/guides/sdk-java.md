# Java（Spring Boot 2.7 / 3）后端接入

> Spring Boot 2.7 已在芋道 ERP 验证。Boot 3 已验证独立消费样例，真实业务接入仍须验收。

## 适用范围

Spring Boot 2.7.x 或 3.x，Java 8+（Boot 3 需要 Java 17+）。已有旧项目的兼容测试仅覆盖 Java 8、Boot 2.1.7.RELEASE、Spring MVC 5.1.9.RELEASE 和 Jackson 2.9.9 的组合。已有同版本号的制品可能不含兼容修复，接入时核验实际制品摘要，并用该制品运行兼容性样例和业务登录测试。

## 准备

1. 调用 `reachai_onboarding_resources` 获取 `sdkArtifacts` 和 `skillPackageUrl`，选择 Java 制品。确认业务服务能访问平台根地址 `{{reachaiUrl}}`。首次接入项目「{{projectCode}}」时，用 `reachai_onboarding_enrollment_request` 申请，按平台审批规则回读本人批准结果，再由原连接用 `reachai_onboarding_enrollment_execute` 获取一次性令牌。已有项目凭据可直接用于签名注册。
2. 通过受保护的环境变量、密钥管理器或 SDK 凭据存储提供密钥。禁止将明文凭据写入业务代码、应用配置、日志或浏览器。
3. ReachAI 的制品地址不是 Maven / NuGet / npm / pip / Go 模块仓库，按清单里的 `downloadUrl` 下载并校验 `integritySha256`，不要猜仓库地址。

## 一个项目接入多个微服务

同一门户的 `common`、`hr`、`quality`、`safety` 等独立 Spring Boot 服务若共用嵌入助手、MCP 入口和业务语义词典，使用同一个 `reachai.project.code`（`projectCode`）。

- 只有首个服务使用一次性 `enrollment-token`。其他服务通过受保护的环境变量或凭据存储读取同一项目的 `appKey` 和 `appSecret`。
- 每个服务设置唯一且稳定的 `reachai.project.service-code`，如 `quality-service`。去除首尾空白并转小写后须匹配 `[a-z0-9][a-z0-9._-]{0,63}`。同一服务的副本共用该编码，实例 ID 各不相同。单服务留空或省略，沿用协议 v1 原有行为。
- 分别配置 ReachAI 可达的 `reachai.project.base-url` 和 `reachai.project.context-path`。共用网关时，各服务的回调路径须指向各自的 Starter。业务方法和 `STARTER_MVC` 清单按服务同步，`@ReachCapability` 方法名仍须全项目唯一。

## 系统基础接入

以下示例针对新项目。已有集成请保留现有配置和声明，不替换业务清单，不触发同步。

1. 按清单 `sdkArtifacts` 安装 `reachai-capability-sdk` 和 `reachai-spring-boot2-starter`（reachai-onboarding Skill 的安装脚本会校验 JAR 和 POM 的摘要后 `mvn install:install-file`）。
2. 每个可运行的 Spring Boot 启动模块引入 Starter。

```xml
<dependency>
  <groupId>com.enterprise.ai</groupId>
  <artifactId>reachai-spring-boot2-starter</artifactId>
  <version>${reachai.sdk.version}</version>
</dependency>
```

3. `application.yml` 写非敏感配置，密钥用环境变量（完整模板见 reachai-onboarding Skill 的 `templates/application-reachai.yml`）：

```yaml
reachai:
  registry:
    url: ${REACHAI_REGISTRY_URL}           # 连接 ReachAI 的平台根地址
    enrollment-token: ${REACHAI_REGISTRY_ENROLLMENT_TOKEN:}
    credential-store-path: ${REACHAI_REGISTRY_CREDENTIAL_STORE_PATH:}
    app-key: ${REACHAI_REGISTRY_APP_KEY:}
    app-secret: ${REACHAI_REGISTRY_APP_SECRET:}
  project:
    code: "{{projectCode}}"
    name: 业务系统名称
    service-code: ${REACHAI_PROJECT_SERVICE_CODE:}   # 单服务留空，多服务按服务配置
    base-url: ${REACHAI_PROJECT_BASE_URL}
    context-path: ${REACHAI_PROJECT_CONTEXT_PATH:}
    environment: ${REACHAI_PROJECT_ENV:dev}
  capability:
    scan-mode: ANNOTATED_ONLY
    sync-on-startup: false
```

首次注册时设置 `REACHAI_REGISTRY_ENROLLMENT_TOKEN`，将 `REACHAI_REGISTRY_CREDENTIAL_STORE_PATH` 指向应用包外的受保护持久路径。确认凭据已写入后移除令牌，重启时复用凭据。

4. 启动后核对注册和心跳。新接入时保持 `reachai.capability.sync-on-startup: false`，无需声明业务方法。
5. 实现 `ReachAiEmbedPrincipalResolver`（从当前登录态返回用户、租户、角色）和 `ReachAiSecurityContextBridge`（调用业务方法前恢复业务身份）。不要信任浏览器传来的用户 ID。
6. 嵌入对话时，退出登录调用 `ReachAiEmbedTokenClient.revokeBusinessSession(...)`，并处理失败重试。
7. 详细注解和配置项见 reachai-onboarding Skill 的 `references/java-sdk-access.md`、`java-sdk-api-reference.md`。

## 自检

- [ ] 业务系统启动日志里能看到注册成功，ReachAI 项目详情里实例在线。
- [ ] 需要对话时，按嵌入指引核对真实业务登录、换票、消息和退出。
- [ ] 让 AI 调用 `reachai_doctor`（projectCode="{{projectCode}}"），「业务系统 SDK 实例」为 PASS。

## 业务资源接入（仅限另行委托）

声明 `@ReachCapability` 的业务模块引入 `reachai-capability-sdk`。若系统已有成规模的存量 Spring MVC 只读 Controller 接口，优先使用零侵入扫描：`reachai.capability.scan-mode: ALL_CONTROLLERS`，把已核实无写副作用的 POST 查询路径（如 `/api/**/query*`、`/api/**/list*`）显式填入 `reachai.capability.read-only-post-path-patterns`（默认空，未匹配的非 GET/HEAD 接口均按写操作受控拦截），保持 `reachai.capability.bridge-mvc-invocation-token: true` 由 Starter 自动校验绑定路由的 `X-ReachAI-Invocation-Token` 并桥接 `ReachAiSecurityContextBridge`（若业务系统有前置 Spring Security / Shiro / Sa-Token 过滤器拦截 Controller，仅对通过 `ReachCapabilityInvocationVerifier.verifyHttpApi` 验签的调用放行或桥接身份，严禁匿名放开）；核对来源、契约和授权后方可接纳。开放给员工另行审核。仅对无 HTTP 路由的内部 Service 方法或需聚合裁剪的新能力补充 `@ReachCapability` 与 `@ReachParam`。

按 `business-resources` 指南核对完整来源清单和授权，在「业务资源管理 → 业务能力」同步 SDK，确认契约和改动影响。单独验收所选资源。

- [ ] 用一个只读业务方法试调用成功，结果和业务系统页面上一致。
- [ ] 换一个权限更低的账号，看不到 / 调不了没有权限的数据。

## 常见问题

- **注册失败 401 / 403**：注册凭据不对或已用过；一次性 Enrollment Token 只能用一次，注册结果不确定时不要自动重用。
- **ReachAI 调不到业务系统**：`BaseUrl` 必须是 ReachAI 服务器能访问到的地址，经网关时转发 `/reachai/**` 并保留签名请求头。
- **能力没出现**：`ANNOTATED_ONLY` 模式默认在注册后同步注解方法。新项目示例已关闭启动同步。需要接入业务资源时再到「业务资源管理」核对和同步。
- **普通 HTTP 接口**可通过 OpenAPI 或 curl 导入。需要零侵入接入存量 Spring MVC 时使用 `ALL_CONTROLLERS`，未标注的接口进入 `STARTER_MVC` HTTP API 清单；经治理接纳（支持按项目批量接纳只读接口）与绑定业务语义后可直接发布到 MCP / Agent，运行时自动按 `mvc@<serviceCode>:` 路由到对应在线服务实例并验签调用。
