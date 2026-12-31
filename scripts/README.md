# 仓库维护脚本

从仓库根目录执行下列命令。日常启动仍然用 `.\dev.ps1 up` 或 `./dev.sh up`。构建环境和各语言的命令见[开发手册](../docs/development.md#构建与启动)。

## 常用命令

| 想做什么 | 命令 |
| --- | --- |
| 检查架构、接口和文档 | `node scripts/verify-architecture.mjs` |
| 检查手册链接和脚本路径 | `node scripts/docs/check-documentation.mjs` |
| 离线核对展示项覆盖和逐题对照 | [说明与输入格式](evaluation/display-check.md) · `python -B scripts/evaluation/display_check.py --help` |
| 运行仓库脚本的 Node 测试 | `node --test scripts/repository.test.mjs scripts/open-source-sync.test.mjs` |
| 查看 SDK 版本和兼容范围 | `python scripts/sdk_release.py list` |
| 检查 SDK、SQL 和管理端页面约定 | `python scripts/check-release.py` |
| 核对本地 Java 服务的构建时间 | `node scripts/dev/check-local-service-artifact-freshness.mjs`，Windows 可加 `--check-running` 核对进程和 JAR 路径。使用 `dev.ps1` 时同时核对运行副本的摘要 |
| 备份、恢复与升级 | `python scripts/test_deploy_operations.py -v` 使用临时目录、仿真 Docker 和 HTTP。安装 Bash 和 PowerShell 后可覆盖两套脚本 |
| 检查五个核心服务和 Control 的聚合结果 | `node scripts/dev/check-physical-service-smoke.mjs`，受保护接口需要有效的 `REACHAI_PLATFORM_SESSION_TOKEN` |

## 按任务找工具

Go SDK 打包检查用 `python scripts/sdk/pack-go-sdk-artifacts.py --check`。

| 目录 | 用途 |
| --- | --- |
| [architecture/](architecture/) | 服务边界、表归属、路由、内部接口和代码结构检查 |
| [database/](database/) | SQL 检查、达梦基线生成、MySQL 连接检查和版本回执验证。结构升级使用[数据库管理工具](../sql/README.md#版本检查与升级) |
| [dev/](dev/) | 本地服务检查、接入诊断、Office 容器和芋道体验环境验收 |
| [docs/](docs/) | 文档、编码和手册截图。`node scripts/docs/capture-manual-screenshots.mjs --list` 只列出截图清单 |
| [evaluation/](evaluation/) | [业务回归与助手走查](../docs/operations.md#业务回归与内嵌助手走查)、平台 MCP 评测、功能覆盖率和 Skill 上线检查 |
| [memory/](memory/) | 个人记忆的性能、检索与擦除验证。`load-personal-memory.mjs` 仅测个人管理接口的列表可见性、账号隔离与按修订号清理，不验证 Agent 召回。执行前分别为两个测试账号配对设置 `REACHAI_MEMORY_LOAD_SESSION_TOKEN_A/B` 和 `REACHAI_MEMORY_LOAD_SESSION_ID_A/B`。外接适配器在 `memory/adapters/` |
| [sdk/](sdk/) | 六种语言的打包、安装验证、消费端测试和 C# 隔离验收 |
| [fixtures/](fixtures/) | 测试数据、示例证据、Java 8 与 Express 消费端样例 |
| [word-compat/](word-compat/) | 独立的 Word 兼容性工具，按[专项说明](../docs/development.md#word-内核与-sdk-验证)准备样本和依赖 |

[SDK 发布与回滚验证](../docs/development.md#sdk-版本与发布)和[开源同步](../docs/development.md#开源同步)使用 `scripts/` 顶层入口。开源策略、检查器和同步工具的位置由两边仓库共同校验。

个人记忆和 Skill 上线检查都需要数据库证据。新装时，`script` 填 `sql/initV2.sql` 或 `sql/dm/init.sql`，`checksumSha256` 填完整建库文件的 SHA-256 摘要。版本账本中的回执只覆盖对应版本段，不能用作完整文件的摘要。个人记忆检查还需验证 MySQL 的传输与静态加密，目前只接受 MySQL 证据。

新检查和对应的 `*.test.mjs` 放在同一主题目录。仓库测试自动发现各主题目录下的测试，独立 npm 工程和测试数据使用各自的验证流程。会写库、发布、调用付费模型或操作真实环境的工具应单独运行，执行前核对目标和参数。
