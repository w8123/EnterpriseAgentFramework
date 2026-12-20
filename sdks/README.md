# 业务系统接入 SDK

要为插件中心打包扩展、生成签名市场或迁移独立的 DSH 工具，使用[插件开发工具](plugins/)和[插件手册](../docs/developer/plugins.md)。

先看[版本与升级说明](../docs/developer/sdk-releases.md)，再从项目接入工作台下载对应语言的安装包。各语言共用[接入协议](../docs/contracts/sdk-protocol.md)和[测试向量](../shared/ai-runtime-contract/src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json)。

| 技术栈 | 接入说明与源码 |
| --- | --- |
| Java / Spring Boot | [Starter](java/reachai-spring-boot2-starter/README.md) · [核心 SDK](java/reachai-capability-sdk/README.md) · [可选 JVM 运行器](java/reachai-workflow-jvm/README.md) |
| C# / ASP.NET Core | [ReachAI.AspNetCore](dotnet/README.md) |
| Go / net/http | [reachai-go](go/README.md) |
| Node.js / Express | [@reachai/node-sdk](node/README.md) |
| PHP | [reachai/php-sdk](php/README.md) |
| Python / FastAPI | [reachai-fastapi](python/README.md) |

在页面里嵌入助手见[浏览器 SDK](../docs/developer/embed-chat.md)。维护 SDK 时按[开发手册](../docs/development.md#sdk-版本与发布)构建、验证和留存安装包。
