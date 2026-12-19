# <img src="ai-admin-front/public/reachai-icon.svg" alt="" width="36" align="absmiddle" /> ReachAI · 让 AI 按员工权限操作已有的业务系统

**[English](README.en.md)** · [官网](https://reachai.w8123.com:9443/) · [在线体验芋道 ERP](https://yudao.w8123.com:9443/index) · [管理台演示](https://reachaiconsole.w8123.com:9443/) · [本机体验](docs/start/try-in-10-minutes.md) · [安装部署](docs/admin/install.md)

ReachAI 是可自托管的企业 AI 智能体平台。员工可以在 ERP 页面里问库存，也可以通过 MCP 连接 Codex 或 Claude Code，申请新建客户。

**谁能调用哪个操作、写入前是否要审批，由 ReachAI 按配置检查。** 能看哪些数据、能否最终写入，仍由原来的 ERP、CRM 或 OA 校验。

[![CI](https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/ci.yml) [![CodeQL](https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/codeql.yml)

## AI 重复提交一次，ERP 会多建一个客户吗？

> “帮我在 ERP 里新建一个客户，名称是华南商贸有限公司。”

[芋道 ERP 示例](docs/developer/yudao-example.md)为新建客户开启了写入审批。**同一员工在待审批期间重复提交相同请求，只生成一张审批单。** 审核人能看到发起员工、来源工具和提交时固定的参数。

![芋道 ERP 演示环境中的写操作审批，可核对发起员工、来源工具、业务方法和提交时固定的参数](docs/images/manual/manager-approval-dialog.webp)

| 在芋道演示环境中执行的操作 | ERP 中的客户记录 |
| --- | --- |
| 没有调用权限的员工尝试新建 | 0 条，ReachAI 记录拒绝原因 |
| 有权限的员工提交，同一申请在待审批时重复提交 | 0 条，两次请求对应同一张审批单 |
| 管理员批准，复核与 ERP 执行都成功 | 1 条，创建人是申请员工 |
| 再次批准同一张审批单 | 重复审批被拒绝，仍为 1 条 |

查看 [v0.1.0 的实测结果和安装命令](https://github.com/w8123/EnterpriseAgentFramework/releases/tag/v0.1.0)。[验收脚本](scripts/verify-yudao-launch-acceptance.py#L212-L280)通过员工 MCP 发起请求，直接查 ERP 客户表，还会逐仓核对库存。**脚本会新建测试客户，只在全新的隔离演示环境中运行。**

## 选择体验方式

| 目标 | 怎么开始 |
| --- | --- |
| 先看产品，不装环境 | [芋道 ERP](https://yudao.w8123.com:9443/index) · [ReachAI 管理台](https://reachaiconsole.w8123.com:9443/) · [库存查询截图](docs/images/manual/business-assistant-stock.webp)。公共演示请只用示例数据。 |
| 把已有系统接给 AI | [安装独立平台](docs/admin/install.md)，使用预构建的 Docker 镜像，再[接入自己的 Spring Boot 项目](docs/developer/java-starter.md) |
| 本机复现审批和权限检查 | 用下面的命令启动 ReachAI 和已接好的芋道 ERP，演示环境含公开账号，仅供本机使用 |

### 本机启动芋道 ERP 示例

首次从源码构建通常需要 15–30 分钟或更久。请准备 Docker Compose v2、至少 8 GB 可用内存和 20 GB 磁盘，并确保能访问依赖仓库。

```bash
git clone --depth 1 https://github.com/w8123/EnterpriseAgentFramework.git
cd EnterpriseAgentFramework/deploy/quickstart
cp .env.example .env
# 使用内嵌助手时，在 .env 中填写 LLM_PROVIDER 和 LLM_API_KEY
docker compose up -d --build
docker compose logs -f reachai-init
```

Windows PowerShell 用 `Copy-Item .env.example .env` 复制配置。等日志出现 `[reachai-init] 完成` 后，打开[本机芋道 ERP](http://localhost:48080) 或 [ReachAI 管理台](http://localhost:18080)。[体验指南](docs/start/try-in-10-minutes.md)列出了本机演示账号和排错步骤。

- **在芋道页面查库存**。先配置模型，再从右下角助手提问“罗技无线鼠标还有多少库存？” [查看分仓结果示例](docs/images/manual/business-assistant-stock.webp)
- **用自己的 AI 工具办事**。按[个人连接说明](docs/business/own-ai-tool.md)接入 Codex 或 Claude Code。只调用已开放的员工 MCP 工具，可以不在 ReachAI 中配置模型密钥。
- **核对写入结果**。按[芋道业务联测说明](deploy/quickstart/README.md#运行芋道业务联测)准备全新演示环境，检查无权拒绝、审批、重复请求和库存一致性。

## 接入现有项目，要改多少代码？

[芋道示例](docs/developer/yudao-example.md)基于 Spring Boot 2.7 和 Vue 3。后端声明了 10 个读方法和 1 个写方法。以下节选自[新建客户的代码改动](docs/guides/yudao/yudao-reachai-integration.patch#L250-L256)，省略了说明和分类字段。

```java
@ReachCapability(name = "erpCustomerCreate", title = "新建客户",
        sideEffect = ReachSideEffectLevel.WRITE, businessIdentityRequired = true)
@PostMapping("/create")
@PreAuthorize("@ss.hasPermission('erp:customer:create')")
```

`@ReachCapability` 声明这是要求业务身份的写操作。身份桥把已验证的调用映射为芋道用户和租户，原来的 `@PreAuthorize` 继续检查新建客户权限。

| 你想做什么 | 从这里开始 |
| --- | --- |
| 看 Java 注解、原权限检查和身份桥 | [芋道后端补丁](docs/guides/yudao/yudao-reachai-integration.patch) · [业务身份桥](docs/developer/business-identity.md) |
| 在原页面嵌入助手，注册筛选动作 | [芋道前端补丁](docs/guides/yudao/yudao-ui-reachai-chat.patch) · [嵌入指南](docs/developer/embed-chat.md) |
| 从已有接口或其他语言接入 | [OpenAPI 导入](docs/developer/openapi-import.md) · [C#、Python、Node.js、Go、PHP SDK](docs/developer/other-sdks.md) |
| 编排和治理调用 | [Agent](docs/developer/agent.md) · [Workflow](docs/developer/first-workflow.md) · [审批](docs/manager/approvals.md) · [运行记录](docs/manager/run-center.md) |

接入时要配置身份映射和调用权限，并验证原系统对用户、租户及数据范围的校验。导入接口本身不会完成这些工作。

## 一次请求经过哪些服务？

[Control / Embed Gateway](docs/contracts/public-routes.md) 验证入口身份。接入时，开发者在 **Capability Catalog** 登记允许调用的方法。运行时，**Runtime Host** 负责执行 Agent 和 Workflow，记录每一步调用。需要生成回答或检索资料时，再按配置使用 **Model Gateway** 和 **Knowledge / Retrieval**。原业务系统负责最终的权限校验和事务提交。

## 开发与交流

- **从源码运行**需要 JDK 17、Maven、Python 3、Node.js 和 npm。可用 Docker 启动本机 MySQL 8。在仓库根目录执行 `./dev.sh up`，Windows 用 `.\dev.ps1 up`。详见[构建与启动](docs/development.md#构建与启动)和[服务架构](docs/architecture.md)。
- **了解产品和限制**可以先看[操作手册](docs/README.md)、[一次 ERP 调用的全过程](docs/start/how-it-works.md)和[当前支持范围](docs/status.md)。
- **交流与反馈**可以在[官网](https://reachai.w8123.com:9443/)打开「交流社区」，或在 [Issues](https://github.com/w8123/EnterpriseAgentFramework/issues) 分享你的接入场景。欢迎[参与贡献](CONTRIBUTING.md)。安全问题请走[私密反馈渠道](SECURITY.md)。

## 许可

平台源码可查看，满足附加条款时可在组织内部免费自部署和修改。第三方商业交付、托管服务、移除品牌等需要另行授权。列明的客户端接入 SDK 独立采用 MIT 许可。请阅读[完整许可与 SDK 清单](LICENSE)。
