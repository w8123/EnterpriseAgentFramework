# Java 接入：Spring Boot Starter

> 适合：Java 开发者。读完你会在 Spring Boot 业务系统里引入 Starter，用注解声明一个业务方法，并在 ReachAI 里看到它。

## 做完你会得到什么

业务系统启动后自动注册到 ReachAI，你用 `@ReachCapability` 标出来的方法会出现在「业务能力」里，AI 可以在员工允许的范围内调用它。

## 开始前你需要

- 已经在 ReachAI 建好项目，拿到项目编码和接入令牌，见 [接入第一个业务系统](connect-project.md)。
- Spring Boot 2.7 可使用 Java 8，Spring Boot 3.x 使用 Java 17 及以上。Starter 同时带有 Boot 2 和 Boot 3 的自动配置。
  - Spring Boot、Spring MVC、YAML 解析器和日志实现由业务项目管理。Starter 通过 SLF4J 记录日志。使用 HTTP 回调或嵌入令牌接口时，启动模块需要提供 Spring MVC，例如引入项目自身版本的 `spring-boot-starter-web`。
  - 升级 Starter 不会升级业务项目的框架。请按项目的支持渠道安装 Spring Boot 安全补丁，尤其是仍在使用 2.7 的系统。
  - Spring Boot 2.7 已在芋道 ERP 验证。Boot 3 已验证独立消费样例，真实业务接入仍须验收。
  - 旧框架兼容测试覆盖 Java 8、Spring Boot 2.1.7.RELEASE、Spring MVC 5.1.9.RELEASE 和 Jackson 2.9.9 这一组合。兼容修复已在隔离样例中验证，不能由此推断其他 2.7 以下版本可用。已有同版本号的包可能不含修复，先按[消费项目验证步骤](../development.md#验证)用实际下载的制品运行 `--boot21`，再核对业务系统自己的登录链和数据权限。不要为接入而降级宿主依赖。

## 第 1 步：引入依赖

安装前查看[版本、依赖和升级说明](sdk-releases.md)。以下示例使用 2.0.1，接入时以安装页的版本为准。核心 SDK、Starter 和可选运行器应使用同一版本。

在业务系统的启动模块引入 Starter。

```xml
<dependency>
  <groupId>com.enterprise.ai</groupId>
  <artifactId>reachai-spring-boot2-starter</artifactId>
  <version>2.0.1</version>
</dependency>
```

写注解的业务模块（比如 `order-module`）另外引入 Capability SDK：

```xml
<dependency>
  <groupId>com.enterprise.ai</groupId>
  <artifactId>reachai-capability-sdk</artifactId>
  <version>2.0.1</version>
</dependency>
```

> 实际版本和下载地址以项目接入工作台给出的为准。Starter 还没有发布到 Maven 中央仓库，工作台提供下载和安装到本地仓库的命令。安装器支持 Windows、macOS、Linux，需要 Node.js 18 或以上、JDK 和 Maven，并会先核对 JAR 与 POM 的 SHA-256。先安装 Capability SDK，再安装 Starter。

## 第 2 步：写配置

在 `application.yaml` 里加：

```yaml
reachai:
  registry:
    url: http://reachai.example.com          # ReachAI 地址
    enrollment-token: ${REACHAI_REGISTRY_ENROLLMENT_TOKEN}   # 第一次的接入令牌
    credential-store-path: /opt/order/data/reachai-credentials.properties  # 长期凭据保存位置
  project:
    code: order-service                        # 项目编码，和平台上一致
    name: 订单系统
    environment: test                        # 与平台项目环境一致
    base-url: http://192.168.1.20:8080         # 业务系统后端地址，ReachAI 回调用
  capability:
    scan-mode: ANNOTATED_ONLY                  # 只扫描带 @ReachCapability 的方法
    scan-packages:
      - com.company.order                      # 扫描范围，越小越好
```

令牌不要写死在配置文件里提交到 Git，用环境变量传进去。

如果多个后端服务共用一个项目，在第一次启动前就给每个服务设置固定的 `reachai.project.service-code`。所有副本使用一致的项目环境，同一服务的副本各自使用不同实例编号。首次接入后不能切换单服务和多服务模式。详见[单项目多微服务](../contracts/sdk-protocol.md#单项目多微服务协议-v1)。

第一次启动注册成功后，Starter 把长期凭据写进 `credential-store-path` 指定的文件，之后就不再需要令牌。凭据文件放在应用包外面（容器部署时放在持久卷里），只让运行业务系统的账号能读。

## 第 3 步：声明业务方法

在 Spring Bean 的方法上加 `@ReachCapability`：

```java
@Service
public class OrderQueryService {

    @ReachCapability(
        name = "order.query",
        title = "查询订单",
        description = "按订单号查询当前用户可见的订单，返回状态、金额和下单时间",
        sideEffect = ReachSideEffectLevel.READ,
        businessIdentityRequired = true)
    public OrderView query(@ReachParam(name = "orderId", required = true, description = "订单号") String orderId) {
        return loadAuthorizedOrder(orderId);
    }
}
```

几个要点：

| 属性 | 怎么填 |
| --- | --- |
| `name` | 全局唯一。同一个系统里重名，SDK 会拒绝同步 |
| `title` / `description` | 写给 AI 看的。说清楚能查什么、怎么过滤、返回什么，AI 才知道什么时候该用它 |
| `sideEffect` | `READ` 只读；`WRITE` 会改数据，须按使用入口及授权策略核对直接办理、确认和审批；`IRREVERSIBLE` 做了收不回（默认不让 AI 调） |
| `businessIdentityRequired` | 方法里要用到「当前登录用户」就设成 `true`。平台会拒绝没有员工身份的调用 |

参数和返回值要用明确的类型（DTO、基本类型、List），SDK 据此生成输入输出结构。返回值是统一包装（比如 `CommonResult<T>`）时，AI 看到的字段路径会带上包装层，例如 `data.list`。

Java SDK 可直接传入 [Java 日期和时间参数](../contracts/sdk-protocol.md)。例如，查询区间 `@ReachParam LocalDateTime[] interval` 的值可写成 `["2026-04-01T00:00:00","2026-04-30T23:59:59"]`。区间是否包含端点由业务方法决定。需要保留时区偏移时使用 `OffsetDateTime`，例如 `2026-04-01T08:00:00+08:00`。集合请注明元素类型，如 `List<LocalDate>`。

已有项目请同时升级 SDK 和 Starter，确认 `jackson-datatype-jsr310` 与项目的 Jackson 版本一致。重新构建并同步后，检查受影响的参数是否从对象变为字符串、数组元素类型是否正确，再接纳变更并重新发布相关流程或应用。

> 先开放几个只读查询，跑通了再开放写操作。

只读查询遇到可以解释给用户的拒绝时，可以抛出 `com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal`。例如订单不存在和会员无权查看都可使用同一句提示，避免透露其他会员是否有这笔订单。

```java
throw new ReachBusinessRefusal("无法查询这笔订单，请核对订单号。");
```

使用固定的简短纯文本，避免拼接入参、会员信息或底层异常。由签名回调执行时，运行记录会显示 `CAPABILITY_BUSINESS_REFUSED`。如果整轮请求只调用这一个只读流程，且此前只经过输入节点，嵌入助手会原样显示业务提示。已经执行其他操作的流程继续显示整轮处理结果。

## 第 4 步：接身份桥

声明了 `businessIdentityRequired = true` 的方法，需要你实现 `ReachAiSecurityContextBridge`，把平台传来的员工身份还原成业务系统的登录用户。这一步决定了 AI 能看到哪些数据，单独一篇讲：[业务身份桥](business-identity.md)。

按[业务身份桥](business-identity.md#放行-reachai-路径)区分平台签名回调和浏览器换票。换票须验证宿主登录。

## 第 5 步：启动并核对

启动业务系统，日志里会看到注册和同步成功的信息。然后回 ReachAI：

1. 在[项目详情](connect-project.md#检查运行状态)核对项目注册和业务服务心跳。多实例部署时，点 **实例心跳** 查看各实例的状态和版本。`ANNOTATED_ONLY` 模式在注册成功后后台上报本次部署的完整方法契约。平台根据接纳策略处理新增、变更和移除。
2. 在「业务能力」核对 `order.query`。要验证平台能反向连接业务服务，在「业务资源管理 → 业务能力」点「同步 SDK」，检查签名回调的结果。详见[核对业务能力](capabilities.md)。

如需运维人员选择同步时机，设置 `reachai.capability.sync-on-startup=false`。扫描所有 Controller 的项目默认手动同步，也可以显式设置为 `true`。关闭 Bean 扫描时，启动任务会跳过能力清单上报。

使用 `ALL_CONTROLLERS` 扫描时，Spring MVC 接口和带注解的业务方法分别登记。扫描器读取宿主的 Jackson 转换器，用 JavaBean 的可写属性识别查询参数，包括标量列表和按下标绑定的对象列表。能识别对象列表的字段，不代表执行器已经支持按下标发送它们。核对接口时要检查调用限制和实际副作用，尤其是使用 GET 修改数据的旧接口。

同一项目部署多个实例时，平台按最近上报心跳的在线实例执行扫描，优先使用该实例的回调地址，实例未提供时使用项目地址。切换回调地址后，可在「业务能力」重新同步以验证当前目标。历史记录可以证明相同地址曾经接通。

业务方法接入后，可用 [Java 显式定义 Agent 和 Workflow](java-definitions.md) 编排这些方法，也可在普通业务代码中[使用模型和知识检索](java-resources.md)。

## 可选：记录员工操作

想让管理人员在「AI 使用情况 · 员工操作」里看到员工在系统里的高频操作、热门搜索和常出错的步骤，并让 AI 推荐快捷操作，在配置里加：

```yaml
reachai:
  activity:
    enabled: true
```

- 只记已登录员工从浏览器发来的请求（带 Referer 或 Origin）。员工身份依次取 `ReachAiCurrentUserProvider`、已实现的 `ReachAiEmbedPrincipalResolver`、容器登录用户；都取不到就不记。
- 记的是「请求方法 + 接口路径模板」，名字取 `@Operation(summary)` / `@ApiOperation`；GET 参数 `keyword`、`name`、`q` 等当搜索词（`search-parameters` 可改）；所在页面取 Referer 的路径。不记请求和返回内容，手机号、邮箱、长数字先打码。
- 未处理异常、被 `@ExceptionHandler` 接住的异常、HTTP 4xx/5xx、返回体 `code` 不在 `success-codes`（默认 0、200）里，都算失败，错误信息取返回体的 `msg` / `message`。芋道的 `CommonResult` 不用改代码。
- 请求线程只把事件放进内存队列，后台每 10 秒批量签名上报；ReachAI 慢或不可用时直接丢弃，不影响业务。管理人员在 ReachAI 关掉采集后，Starter 自动暂停上报。
- 其他配置：`exclude-paths`（默认排除 `/reachai/**`、`/actuator/**`）、`browser-requests-only`、`max-queue-size`、`batch-size`、`flush-interval-ms`。

## 背后发生了什么

- 启动时 Starter 扫描 `scan-packages` 下带注解的方法，生成每个方法的输入输出结构，签名后同步给平台。平台记下来源版本，方法签名变了会提示「来源变化」，要你确认后才生效。
- 平台调用时，请求带着签名和一个短期调用令牌（里面有员工身份）到 `/reachai/**`。Starter 验签、验令牌，交给你的身份桥建立登录上下文，再执行方法。方法里原有的数据权限和事务照常生效。

## 遇到问题

**同步后业务能力里看不到方法。** 检查 `scan-packages` 是否包含方法所在包，方法所在类是否是 Spring Bean。

**更新了本地 SNAPSHOT 的 Starter，打包后没生效。** Maven 可能复用了旧的可执行包。用 `mvn -pl <启动模块> -am '-Dmaven.jar.forceCreation=true' package` 强制重新打包。

**调用返回 401 / 403。** 先看 [业务身份桥](business-identity.md) 是否接好，再看 [开发者常见问题](troubleshooting.md)。

参考：[Starter 说明](../../sdks/java/reachai-spring-boot2-starter/README.md)、[Capability SDK 说明](../../sdks/java/reachai-capability-sdk/README.md)、[SDK 接入协议](../contracts/sdk-protocol.md)。

## 下一步

- [业务身份桥](business-identity.md)
- [核对业务能力](capabilities.md)
