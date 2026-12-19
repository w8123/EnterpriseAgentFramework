# <img src="ai-admin-front/public/reachai-icon.svg" alt="" width="36" align="absmiddle" /> ReachAI · AI agents with per-user permissions

**[简体中文](README.md)** · [Website](https://reachai.w8123.com:9443/) · [Live ERP demo](https://yudao.w8123.com:9443/index) · [Admin demo](https://reachaiconsole.w8123.com:9443/) · [Self-hosting](docs/admin/install.md)

ReachAI is a self-hosted platform for connecting AI agents to existing business applications. Employees can check inventory in an embedded ERP assistant or ask Codex or Claude Code to create a customer over the Model Context Protocol (MCP).

**ReachAI checks which tools the employee can use and routes sensitive writes for approval.** Your ERP, CRM or internal app still decides which records the employee can see and whether to commit a change.

[![CI](https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/ci.yml) [![CodeQL](https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/codeql.yml)

## What happens if an agent submits the same request twice?

> “Create a new customer called South China Trading in the ERP.”

In the [Yudao ERP example](docs/developer/yudao-example.md), customer creation requires approval. If the same employee repeats an identical request while it is pending, **both calls refer to one approval request**. The reviewer sees the employee, the client, the operation and the exact arguments that will be used.

![The approval screen shows who requested the change, the source tool, the ERP operation and its frozen arguments](docs/images/manual/manager-approval-dialog.webp)

| Action in the Yudao demo | Result in the ERP |
| --- | --- |
| An employee without access requests the write | ReachAI records a denial. No customer is created. |
| An authorized employee submits the same request twice while approval is pending | One approval request, no new customer. |
| A reviewer approves the request and the ERP accepts the operation | One new customer. The requester is recorded as its creator. |
| A reviewer tries to approve the same request again | The second approval is rejected. There is still one customer. |

See the [v0.1.0 results and installation instructions](https://github.com/w8123/EnterpriseAgentFramework/releases/tag/v0.1.0). The [acceptance script](scripts/verify-yudao-launch-acceptance.py#L212-L280) calls MCP as the employee, checks the ERP customer table and compares stock counts with the ERP API. **It creates a test customer. Run it only in a fresh, disposable demo environment.**

## Try ReachAI

- **Explore the UI** in the [ERP](https://yudao.w8123.com:9443/index) or [admin console](https://reachaiconsole.w8123.com:9443/). Use sample data only. The demos and most linked guides are in Chinese.
- **Connect your own application** with the [standalone Docker installer](docs/admin/install.md) and [Spring Boot starter](docs/developer/java-starter.md).
- **Reproduce the approval checks** with the local demo below. It includes an ERP instance and public demo credentials. Keep it on your own machine.

### Run the ERP demo locally

The demo builds ReachAI and a preconfigured Yudao ERP from source. Allow 15–30 minutes or longer for the first build, with Docker Compose v2, at least 8 GB of free memory, 20 GB of disk space and access to the dependency registries.

```bash
git clone --depth 1 https://github.com/w8123/EnterpriseAgentFramework.git
cd EnterpriseAgentFramework/deploy/quickstart
cp .env.example .env
# For embedded chat, set LLM_PROVIDER and LLM_API_KEY in .env.
docker compose up -d --build
docker compose logs -f reachai-init
```

On Windows PowerShell, copy the file with `Copy-Item .env.example .env`. When the log shows `[reachai-init] 完成`, open [Yudao ERP](http://localhost:48080) or the [ReachAI console](http://localhost:18080). The default local demo login for both is `admin` / `admin123`. See the [demo guide](deploy/quickstart/README.md) for configuration and teardown.

- **Embedded assistant** — Ask how many Logitech wireless mice are in stock and compare the [warehouse breakdown](docs/images/manual/business-assistant-stock.webp) with the ERP.
- **Your own AI client** — Follow the [personal MCP connection guide](docs/business/own-ai-tool.md). Calling exposed employee tools directly from your client does not require a separate model key in ReachAI.
- **Approval checks** — Follow the [acceptance guide](deploy/quickstart/README.md#运行芋道业务联测) to verify access denial, duplicate submissions, customer creation and stock counts.

## What changes in your application?

The Yudao example uses Spring Boot 2.7 and Vue 3. It exposes ten read operations and one write. Here is the [customer creation endpoint](docs/guides/yudao/yudao-reachai-integration.patch#L250-L256) with descriptive fields omitted.

```java
@ReachCapability(name = "erpCustomerCreate", title = "新建客户",
        sideEffect = ReachSideEffectLevel.WRITE, businessIdentityRequired = true)
@PostMapping("/create")
@PreAuthorize("@ss.hasPermission('erp:customer:create')")
```

The [backend patch](docs/guides/yudao/yudao-reachai-integration.patch) maps the verified caller to a local user and tenant, preserving the application’s existing `@PreAuthorize` checks. The [frontend patch](docs/guides/yudao/yudao-ui-reachai-chat.patch) embeds the assistant and registers page actions.

[Spring Boot starter](docs/developer/java-starter.md) · [Identity mapping](docs/developer/business-identity.md) · [C#, Python, Node.js, Go and PHP SDKs](docs/developer/other-sdks.md) · [OpenAPI import](docs/developer/openapi-import.md) · [Agents](docs/developer/agent.md) · [Workflows](docs/developer/first-workflow.md)

Verify user mapping, tenant isolation and data access in each connected system. Importing an API alone does not establish those checks.

## How a request reaches your application

The [Control / Embed Gateway](docs/contracts/public-routes.md) verifies the caller. Developers register callable operations in the **Capability Catalog**. The **Runtime Host** runs agents and workflows and records each step. **Model Gateway** and **Knowledge / Retrieval** provide inference and retrieval when needed. Your application enforces its own permissions and commits the transaction.

## Development and support

To run from source, install JDK 17, Maven, Python 3, Node.js and npm. The development script can start MySQL 8 with Docker. From the repository root, run `./dev.sh up` or `.\dev.ps1 up` on Windows. See the [build guide](docs/development.md#构建与启动) and [architecture](docs/architecture.md).

[Issues](https://github.com/w8123/EnterpriseAgentFramework/issues) · [Documentation](docs/README.md) · [Current limitations](docs/status.md) · [Contributing](CONTRIBUTING.md) · [Report a security issue](SECURITY.md)

## License

The platform is source-available for internal use subject to additional terms. Third-party hosting, commercial delivery and removal of branding require separate authorization. The listed client SDKs are MIT-licensed. See the [license and SDK list](LICENSE).
