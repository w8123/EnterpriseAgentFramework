# 选择 SDK 版本与升级

Java、C#、Python、Node.js、Go 和 PHP 六种业务 SDK 以 **2.0.0** 为统一起点，接入协议仍为 v1。后续各语言按实际变更独立发布。浏览器嵌入包沿用[嵌入助手](embed-chat.md)的版本与安装方式。

## 安装前核对

在项目的 SDK 接入向导选择技术栈，查看「安装当前技术栈的 SDK」。首次接入时，项目创建后的安装弹窗也会展示相同信息。

1. 对照业务服务器实际使用的运行环境。展开「版本记录与升级说明 → 查看依赖版本」，核对框架和依赖。范围表示包的声明，具体组合仍需在自己的项目里验证。
2. 核对接入协议和版本记录。Java 核心包、Starter 和可选的 Workflow JVM 使用同一版本。不同语言的版本号可以不同。
3. 通过安装页下载文件并核对 SHA-256。Java 安装器会核验 JAR 和独立 POM。缺少文件或摘要时，先请平台管理员核对制品。
4. 将确认过的包、摘要及项目锁文件保存在团队的制品库中。依赖使用明确版本，避免构建时自动切换到其他版本。

[Java 接入示例](java-starter.md)和[其他语言的环境要求](other-sdks.md)介绍了具体安装方式。

## 接入 2.x

Java、C#、Python 和 Node.js 的 2.0.1 包含 MIT 许可正文。Node.js 在构建时打包 `parse5`，不再通过宿主安装 HTML 解析依赖，升级后请刷新项目锁文件。Go 和 PHP 保持 2.0.0。旧版清单见 [1.x 归档](../../sdks/releases-1.x.json)。

首次接入请使用安装页为当前项目提供的制品和专用令牌。如果测试工程曾装过开发包，即使文件名也含 `2.0.0`，仍需核对摘要。摘要不一致时，用当前清单下载的包替换该项目的依赖，刷新锁文件并重新构建。

- Java 的核心包、Starter 和可选 Workflow JVM 使用相同版本。Java 8 项目使用 Spring Boot 2.7，已有旧版系统先核对 [Starter 兼容测试范围](java-starter.md#开始前你需要)。Spring Boot 3 项目和内嵌运行器需要 Java 17 或更高版本。宿主管理 Spring Boot、Spring MVC、YAML 解析器和日志实现。
- Go 的导入、依赖和本地替换路径都使用 `/v2`。

### 业务数据索引

由[只读业务方法](business-data-index.md#4-检验召回并按员工回源)查询候选，在业务系统按当前员工和租户权限读取记录，在 Agent 管理中授权该方法。验证授权、撤权和跨租户访问。新项目先声明索引，完成授权后初始化。

### Java、Node.js 和 Python 的本地 Workflow

工作流首次登记的 `sourceRevision` 默认为 1。修改声明时使用 `.revision(2)` 等正整数递增，只有工作流登记支持 `apply=false` 预览。Agent 登记直接写草稿，能力清单按服务端策略处理。工具与 MCP 节点统一使用 `inputMapping`。LLM 节点把有序的 `messages` 和 `modelParams` 作为运行配置，审批超时策略写入 `onTimeout`。

使用当前构造器或代码生成器重新生成含开发版配置的图和检查点，验证执行、恢复与重放。手写图按[节点配置](../workflow.md#节点配置)核对以下字段。

- 节点配置直接放在 `config` 中。循环使用 `collection` 和 `outputAlias`，审批使用 `approverMode`、`approverUsers`、`approverRoles` 和 `onTimeout`。
- 工具目标使用 `node.ref.qualifiedName` 或 `node.ref.name`，保留固定版本和契约信息。通过 `inputMapping` 显式映射参数和上一步输出。MCP_CALL 单独使用 `toolName`。
- 交互使用 `interactionType`，省略时收集输入。显式区分等待确认的 `CONFIRM_ACTION` 和仅展示的 `PRESENT_OUTPUT`。使用 `component` 和 `protectedAction`。
- 页面动作使用 `routePattern` 和布尔值 `confirm`。保留页面目录和风险规则的强制确认，普通参数 `args` 与受控映射 `inputMapping` 分开保存。Python 构造器使用 `input_mapping`。
- 本地运行器在执行、恢复和重放前检查整张图。配置无效时 Java 返回 `JVM_GRAPH_INVALID`，Node.js 和 Python 返回 `LOCAL_GRAPH_INVALID`。API 市场绑定由平台校验和执行，通用 HTTP 模拟回调不能接管市场操作。

## 验证与回退

先用测试项目验证启动、注册和心跳。核对平台看到的版本与安装版本一致，再调用一项已授权的只读方法，确认结果和拒绝未授权请求的行为。使用嵌入助手时还要验证令牌换取和退出。

需要回退时，先确认平台仍支持原接入协议，恢复上一个已验证的应用包或依赖和锁文件。不要回滚应用凭据或重放一次性接入令牌。重新部署后复查心跳和只读调用。涉及已知漏洞的旧版本应先评估风险。

历史记录供比对版本和摘要。平台镜像可能只携带当前包，回退文件从团队留存的离线包取回。维护者可按[SDK 版本与发布](../development.md#sdk-版本与发布)核验归档。

## 接入工具读取版本

沿用已有授权调用 `GET /api/ai-assist/artifacts/manifest`。每个业务制品的 `version` 是当前安装坐标，`releases` 从该坐标开始按版本降序列出记录。记录包含运行环境 `runtime`、依赖约束 `requirements`、宿主说明 `dependencies`、变更 `notes`、升级说明 `upgrade`、接入协议 `protocol` 和文件摘要 `sha256`。

下载前核对清单的安装坐标与文件名，安装前核对文件摘要。
