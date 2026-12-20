# AI Runtime Contract

`ai-runtime-contract` 维护平台服务端与多语言业务系统 SDK 共用的纯契约模型、JSON Schema 与跨语言签名协议测试向量，不包含任何数据库访问或具体微服务业务实现。

- **回源鉴权业务索引契约**：`BusinessIndexReference`、`BusinessIndexResolution` 及 `src/main/resources/contracts/reachai-business-index-*-v1.schema.json`，约束索引发现引用与宿主按当前员工身份回源授权时的租户、项目、对象标识及源版本校验规则（详见 [数据与模型](../../docs/data.md)）。
- **跨语言 SDK 协议测试向量**：`src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json`，供 Java、C#、Python、Node.js、Go 与 PHP 六套 SDK 在各自单元测试中核对完全一致的请求体 HMAC 签名、时间戳/Nonce 规范化与令牌校验行为（协议规范见 [业务系统 SDK 接入协议](../../docs/contracts/sdk-protocol.md)）。

在仓库根目录运行契约校验测试：

```powershell
mvn -pl :ai-runtime-contract test
```
