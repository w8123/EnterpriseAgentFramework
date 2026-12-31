# AI Common

`ai-common` 是后端微服务（Control、Runtime、Capability、Knowledge、Model 及可选的 Document）共用的 Java 17 平台基础设施模块，不持有任何业务表 Mapper 或跨服务领域状态（对外发布的 Java 8 业务系统 SDK 不依赖本模块）。

主要职责包：

- `internalauth`：服务间内部请求体精确字节 HMAC 签名、执行信封（调用方、资源、操作人）与持久化防重放 Nonce 校验支撑；
- `net`：出站 HTTP 目标解析与 SSRF 边界校验（拦截回环、私网、链路本地、云元数据与平台自身端口，配合固定 IP 连接池防 DNS Rebinding）；
- `capability` / `agent` / `knowledge` / `registry` / `resources`：跨服务共享的值对象、只读试运行策略（`WorkflowReadOnlyTrialPolicy`）与内部传输 DTO；
- `bootstrap` / `lock` / `config` / `response` / `exception`：服务启动时检查数据库版本，启用首次初始化时在会话锁内按[目标引擎基线](../../sql/README.md#新环境)初始化空库和本机密钥。提供统一 API 响应包装及安全异常分类。

服务与模块依赖边界见 [架构](../../docs/architecture.md)。在仓库根目录运行本模块测试：

```powershell
mvn -pl :ai-common test
```
