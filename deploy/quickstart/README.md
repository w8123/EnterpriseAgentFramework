# Docker 体验

在本机启动 ReachAI 和已接入的芋道 ERP，体验嵌入对话、员工 AI 工具连接与写审批。需要 Docker Compose v2，并能访问构建所需依赖仓库。

## 启动

MySQL 容器只在数据卷为空时执行 [initV2.sql](../../sql/initV2.sql) 初始化 ReachAI 库。重建镜像或重启容器不会在已有卷上重放该脚本。

已有体验环境时，先保留原 `.env` 和数据卷，核对[数据库版本](../../sql/README.md#版本检查与升级)。旧版本链和未登记的非空库需另用独立 Compose 项目和空卷。在新目录准备配置，启动前在新 `.env` 中设置未使用的项目名，例如 `COMPOSE_PROJECT_NAME=reachai-demo-new`。后续在同一目录运行 Compose 命令。两套环境同时运行时请错开端口。

在仓库根目录执行：

```bash
cd deploy/quickstart
cp .env.example .env
docker compose up -d --build
```

Windows PowerShell 用 `Copy-Item .env.example .env` 复制配置。按 `.env.example` 填写环境参数；对话需要模型凭据，员工工具直接调用已开放业务能力不要求平台替其模型付费。

| 地址 | 用途 | 演示账号 |
| --- | --- | --- |
| `http://localhost:48080` | 芋道 ERP 与 AI 面板 | admin / admin123 |
| `http://localhost:18080` | ReachAI 管理端 | admin / admin123 |

这些账号和配置仅用于本机演示。服务、端口、持久卷与资源限制以本目录 Compose 文件为准，正式部署用一条命令安装，见[安装 ReachAI](../../docs/admin/install.md)。

## 使用

登录芋道，从右下角 AI 面板查询库存；在“在我的 AI 工具中使用”中生成个人连接并复制到自己的工具。写操作到 ReachAI 的 **待办与审核**（或 **员工连接与审批 → 写操作审批**）处理，结果从调用记录和运行中心核对。

模型参数在启动后修改时，按初始化服务要求重跑配置；检查 `docker compose logs -f reachai-init` 与各服务日志，不把容器启动当作业务初始化完成。

Agent 初始化使用[共同修订协议](../../docs/protocols.md)：先读取当前修订，保存后使用返回的新修订发布；冲突或响应无法确认时停止，不自动重新读取并覆盖。核对实际配置后再决定是否重新执行初始化。Control 与 Runtime 必须同时支持该协议，旧服务不会回退到无修订写入口。

## 运行芋道业务联测

使用包含 `04-launch-acceptance-accounts.sql` 的全新一键体验数据库。初始化会创建两个演示员工，分别用于正常调用和权限拒绝。保留旧环境数据时，用独立 Compose 项目和空卷启动联测环境。

在仓库根目录执行。若启动时加了 `-p`，给脚本同时传入对应的 `--compose-project`。使用自定义本机端口时传入 `--reachai` 和 `--yudao`。

```bash
python scripts/dev/verify-yudao-launch-acceptance.py --confirm-disposable-demo --out yudao-integration-report.json
```

脚本直接使用员工 MCP，无需配置聊天模型。它比较库存查询和独立芋道接口的结果，检查审批前后及权限拒绝后的客户表，再用同一审批单验证重复请求。成功会保留一条带唯一测试名称的演示客户记录。JSON 报告包含项目、四项结果和平台证据编号，通过 `--out` 保存。

## 停止与排错

```bash
docker compose ps
docker compose logs --tail=100
docker compose down
```

停止时默认保留数据卷；需要重新初始化时先确认数据归属和影响，不把删除卷作为常规重试。更详细的接入和联测见[芋道 ERP 接入实战](../../docs/developer/yudao-example.md)。
