# AI Runtime Contract

`ai-runtime-contract` 维护文档工作区的输入输出契约与校验规则。

跨语言 SDK 协议测试向量位于 `src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json`，供 Java、C#、Python、Node.js、Go 和 PHP SDK 核对请求体签名、时间戳、Nonce 和令牌校验，详见[业务系统 SDK 接入协议](../../docs/contracts/sdk-protocol.md)。

在仓库根目录运行文档工作区校验测试。

```powershell
mvn -pl :reachai-runtime-service -am "-Dtest=WorkspaceContractValidationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```
