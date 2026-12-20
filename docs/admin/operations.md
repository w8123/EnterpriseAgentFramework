# 日常运维：升级、备份、恢复、卸载

> 适合：平台管理员、运维。下面的命令适用于用 [一条命令安装](install.md) 的 ReachAI。

## 常用命令

| 要做的事 | 命令 |
| --- | --- |
| 看各服务状态 | `reachai status` |
| 体检（出问题先跑它） | `reachai doctor` |
| 看日志 | `reachai logs control`，加 `-f` 持续看；服务名：`model` `knowledge` `capability` `runtime` `control` `web` `sandbox`（即 `reachai-sandbox`） `mysql` `milvus` `redis` |
| 重启全部 / 某个服务 | `reachai restart` / `reachai restart runtime` |
| 改了 reachai.env | `reachai restart`（会重新创建容器，让新配置生效） |
| 停止 / 启动 | `reachai stop` / `reachai start` |
| 查看当前镜像版本 | `reachai version` |

日志由 Docker 自动轮转（每个服务最多 100MB），不用手动清理。

Windows 在安装目录里用 `.\reachai.ps1`，同样支持 `status`、`doctor`、`logs`、`restart`、`stop`、`start`、`backup`、`restore`、`upgrade`、`version` 与 `uninstall` 子命令。

## 连接企业插件市场

在 Control 服务设置以下两个环境变量。使用安装包时在 `reachai.env` 中填写，按现有方式重建 Control 容器。留空时不连接市场，本地安装和管理仍然可用。

| 变量 | 填写内容 |
| --- | --- |
| `REACHAI_PLUGIN_MARKET_URL` | 企业静态站点的 HTTPS 目录，如 `https://plugins.example.org/reachai/`。使用 Control 可访问并信任其证书的地址，不要带账号、密码、查询参数或片段 |
| `REACHAI_PLUGIN_MARKET_PUBLIC_KEY` | [市场发布工具](../developer/plugins.md#生成签名市场)输出的公钥值，使用 Ed25519 SPKI DER 的 Base64。只配置公钥，私钥由发布方单独保管 |

打开 **插件中心 → 插件市场** 核对站点、签名状态和到期时间。Control 按需获取目录和指定摘要的文件，不跟随重定向。请对齐发布机和服务端时钟，确保证书链与企业网络策略允许访问。签名异常时先核实公钥和发布记录，勿通过关闭校验处理。更换公钥不会撤销已安装或已导入的资产。

## 启用插件计算

Runtime 使用当前 Java 安装的 `bin/java` 启动[插件运行进程](../developer/plugins.md#插件运行进程)。服务账号需要有启动子进程、在 Java 临时目录创建和清理工作目录的权限。升级时先更新 Runtime，再更新 Control 和管理端。用运费示例测试后再开放调试权限。

## 备份

默认安装目录下的 `data/plugins` 保存[插件中心](../developer/plugins.md)的版本包、审核记录、待审核原文和启用状态。新版运维脚本将此目录纳入备份。自定义 `REACHAI_PLUGIN_DIRECTORY` 时单独备份该目录。恢复时暂停安装与发布，在空的插件目录恢复后核对审核状态、启用状态和摘要，避免与本机其他版本混用。

**必须一起备份的两样东西：数据库和 `data/secrets.properties`。** 密钥文件丢了，已保存的模型 API Key、Workflow 凭据就解不开了。

```bash
reachai backup         # Linux 生成 backups/reachai-时间.tar.gz（Windows 生成 .zip），自动保留最近 10 份
```

- 备份包里有数据库导出、密钥文件（`secrets.properties`）、`reachai.env` 以及知识库和 Skill 磁盘制品（`data/knowledge-artifacts`、`data/skill-artifacts`），Linux 下权限是 600。请再拷一份到别的机器。
- 使用外部 MySQL（`--external-db`）或达梦（`--dm`）时，`reachai backup` 只备份密钥、配置和制品文件，数据库请用你们平时的方式备份。
- 建议每天定时备份：`crontab -e` 加一行 `0 3 * * * /usr/local/bin/reachai backup >/dev/null 2>&1`。

## 恢复

```bash
reachai restore backups/reachai-20261028-140334.tar.gz
# Windows PowerShell：
# .\reachai.ps1 restore backups\reachai-20261028-140334.zip
```

恢复会用备份里的数据库、密钥（`data/secrets.properties`）和制品数据覆盖当前内容，完成后自动重启；当前目录的 `reachai.env` **不会被覆盖**，备份包里附带的那份可以手动对照。

## 升级

先用目标版本的数据库工具核对 `reachai db plan`。遇到待升级、旧库未登记或结构异常，按[版本检查与升级](../../sql/README.md#版本检查与升级)先处理。外部库需要 DBA 完成数据库备份与恢复演练。`reachai upgrade` 不会执行已有库的数据迁移，`reachai restore` 也不会恢复外部库。

```bash
reachai upgrade            # 跟随当前版本标签（默认 dev）拉最新镜像
reachai upgrade v0.2.0     # 升到指定版本
```

升级会自动：备份 → 下载新镜像 → 重启 → 体检。

- 新版本如果带数据库升级脚本，发布说明里会写明，需要按 [SQL 说明](../../sql/README.md) 执行（执行前已经有备份）。
- 升级后有问题：用 `reachai restore` 回到升级前的备份，并在 `reachai.env` 把 `REACHAI_VERSION` 改回原来的版本，再 `reachai restart`。

## 打开可选功能

改 `reachai.env` 后运行 `reachai restart` 生效。

### 开启自动化

管理人员的「自动化中心」默认只能保存草稿、不会按计划运行。要打开，在 `reachai.env` 里加一行：

```bash
REACHAI_AUTOMATION_ENABLED=true
```

执行 `reachai restart` 后，确认自动化中心顶部显示「调度已开启」。再检查具体计划的同步状态、下一次触发时间和到期后的运行记录。调度开启只表示服务可用。待核对的运行请先查业务回执，避免重复发起。用法见 [让 AI 按计划自动办事](../manager/automations.md)。

### 开启知识库向量检索（Milvus）

把 `reachai.env` 的 `COMPOSE_PROFILES` 改成 `mysql,milvus`，再 `reachai start`。多占约 1.5G 内存。

### 解析 PDF、Word 等文档（Docling）

未配置 Docling 服务时知识库会自动回退本地基础解析（txt、md、csv 等）。部署好 Docling 服务后，在 `reachai.env` 里配置（若 Docling 开启了鉴权，再填写可选的 `REACHAI_DOCLING_API_KEY`）：

```bash
REACHAI_DOCLING_ENABLED=true
REACHAI_DOCLING_BASE_URL=http://docling:5001
# REACHAI_DOCLING_API_KEY=你的Docling密钥
```

### Skill 代码独立沙箱（可选）

需要执行经平台管理员审批通过（`SANDBOX_REVIEWED`）的 Skill 脚本或隔离运行 Workflow Python 代码节点时，可以开启断外网零特权容器 `reachai-sandbox`（短名 `sandbox`）：在 `reachai.env` 的 `COMPOSE_PROFILES` 末尾加上 `,sandbox`，并配置 32 位以上随机密钥：

```bash
COMPOSE_PROFILES=mysql,sandbox
REACHAI_SKILL_SANDBOX_BACKEND=sidecar
REACHAI_SANDBOX_SECRET=请替换为32位以上随机字符串
```

保存后运行 `reachai start`（Windows 运行 `.\reachai.ps1 start`）拉起沙箱服务。

### 在管理台管理沙箱

使用平台管理员账号进入 **平台资源 → 沙箱管理**。

1. 在 **运行概览** 点 **运行自检**，确认执行节点（Sidecar）或运行底座控制面（OpenSandbox）可连接。多个环境共用同一执行节点或运行底座时，物理并发总容量只计算一次。
2. 打开 **运行环境 → 新建环境**，填写环境名称（也可点右上角 **从已有环境复制…** 快速带入既有配额）。Sidecar 模式选择已部署的 **执行节点**；OpenSandbox 模式先选 **运行底座（资源规格）**，再在 **运行镜像** 卡片中选择 **底座预置镜像**、**指定仓库镜像**，或切到 **离线导入镜像包** 上传单个 `docker save` 导出的 `.tar` 并点 **开始导入**（成功后自动填入带 `@sha256` 摘要的镜像地址）。默认环境固定使用默认底座。若导入不可用，参阅[离线导入配置](../operations.md#沙箱镜像离线导入)。
3. 在 OpenSandbox 下点 **检测镜像**，展开 **查看镜像内检出的组件与版本** 核对结果。设置并发上限、单次超时、输出上限与允许执行的脚本语言。在 **最低依赖要求** 点 **选择依赖组件** 声明必须安装的软件库（仅做准入校验，不会在线安装软件；缺少依赖时可切换满足依赖的底座/节点，或下载依赖清单交给运维[准备镜像](../../workers/sandbox-worker/README.md)后再检测）。需要为特定 Skill 分流专属环境时，在 **关联专属 Skill** 点 **选择 Skill**，在弹窗中勾选含可执行脚本的 Skill（默认可一并带入该 Skill 声明的语言与依赖要求）。新建环境检测就绪后直接点 **创建并发布**；编辑已有环境时点 **核对变更并发布**，确认变更对比后升级版本，在途任务沿用原版本。不再使用的自定义环境（无运行中或排队任务）可在列表或详情中 **删除**。
4. 在 **分配策略** 直接修改每人并发上限、每轮脚本调用上限、并发名额不足时是否排队及最长排队等待时间，点 **保存策略** 立即对新提交的任务生效。保存遇到版本冲突时，刷新后重新核对再提交。
5. 在 **执行记录** 按环境或任务状态查找最近的脚本调用。遇到失败，先核对执行时的环境版本和错误码，再到 [运行中心](../manager/run-center.md) 查对应运行。

### 独立升级执行器

在 **平台资源 → 沙箱管理 → 执行器** 查看版本和调度状态。内置执行器随平台提供。要为 Codex CLI 或 OpenCode 更换版本，请按以下步骤操作。

1. 点 **检查更新**，读取运维提供的[可信版本清单](../operations.md#执行器版本与托管任务)。点 **管理版本**，选中目标版本。如果列表为空，请先让运维登记版本和文件摘要。
2. 如果运维已预置文件，点 **安装**。也可以选择本地的 Linux 可执行文件，点 **离线导入** 并确认。不要上传镜像或压缩包。
3. 选择测试环境，点 **检测版本**。通过后点 **启用版本**。更换运行环境或镜像后重新检测。若要撤回升级，点 **回滚**。**停用** 会阻止新任务和还未启动的任务使用该执行器。
4. 查看状态旁的原因。检测通过只说明该二进制可在所选环境中启动并返回匹配版本。托管调度关闭、项目未授权或缺少托管 Worker 时，仍无法委派任务。DeepSeek Harness 和 Antigravity CLI 仅供专用本地 Worker 使用。

管理员统一维护共享环境。每次执行脚本时分配名额和临时工作目录，执行结束后释放。等待用户回复期间不会占用名额。要继续修改办公文件，在原对话中选中已保存的文件再发起任务，见 [办公文件](../agent.md#办公文件)。

Skill 仍需获得脚本执行许可。Workflow 轻量 Python 的执行方式单独配置。允许 Agent 自主编程或选择独立沙箱前，请先确认目标节点已启用[独立代码执行](../../workers/sandbox-worker/README.md#独立代码执行)。安装办公组件不会自动开放轻量代码节点的导入范围。

### 访问内网里的业务系统

业务系统在内网其他机器（如 192.168.x.x）时，在 `reachai.env` 里打开（本机模式默认已打开）：

```bash
RUNTIME_HTTP_EGRESS_ALLOW_PRIVATE=true
```

### 调整内存

每个服务的 Java 内存由 `REACHAI_JAVA_OPTS_*` 控制，安装时按机器内存自动设置。服务因内存不足被杀时，可以调小 `-Xmx`，或给机器加内存、开 swap。

## 卸载

```bash
reachai uninstall
```

会先问你要不要保留数据：

- **保留数据**（直接回车）：删除容器、网络、ReachAI 镜像和 `reachai` 命令，数据库、密钥、上传的文件和备份留在安装目录。以后重新运行 `install.sh --dir <安装目录>` 就能接着用，管理员密码不变。
- **全部删除**（回答 n，再输入 `delete` 确认）：再删掉数据和整个安装目录，以及只给 ReachAI 用的 MySQL / Milvus / Redis 镜像（别的容器还在用的会保留）。删除前会问要不要先导出一份备份，导出的文件放在安装目录的上一级，例如 `/opt/reachai-20261030-003020.tar.gz`。

写在脚本里、不想回答问题时：

```bash
reachai uninstall --keep-data --yes   # 保留数据
reachai uninstall --purge --yes       # 全部删除，不导出备份；要备份就再加 --backup
```

找不到 `reachai` 命令时，用安装脚本卸载，效果一样：`bash install.sh --uninstall`（装在别的目录时加 `--dir <安装目录>`）。Windows：在安装目录里运行 `.\reachai.ps1 uninstall`，可以加 `-KeepData` 或 `-Purge`，以及 `-Yes`。

补充说明：

- MySQL、Milvus 在容器里写出的文件属于容器用户，卸载会借一个容器把它们删干净，不需要 sudo。
- 用的是自己的 MySQL 时，卸载不会碰你的数据库，需要的话自己删掉 `reach_ai` 库。
- 只删除 ReachAI 自己装的东西。Docker 本身不会卸载；ReachAI 也不改系统环境变量和 shell 配置文件。

## 下一步

- [常见问题和排查](troubleshooting.md)
