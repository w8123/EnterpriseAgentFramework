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

**数据库和 `data/secrets.properties` 必须一起备份。** 密钥文件丢了，已保存的模型 API Key、Workflow 凭据就解不开了。配置了 `REACHAI_DATA_DIR` 时，以下 `data` 均指实际挂载的目录。可用绝对路径或相对安装目录的路径，含空格时用引号包住整个值。先用 `doctor` 核对密钥位置。

```bash
reachai backup         # Linux 生成 backups/reachai-*.tar.gz，Windows 生成 .zip，自动保留最近 10 份
```

- 备份包里有数据库导出、密钥文件（`secrets.properties`）、`reachai.env`、插件目录（`data/plugins`）、沙箱管理配置（`data/runtime-skill-sandbox-admin`）以及知识库和 Skill 磁盘制品（`data/knowledge-artifacts`、`data/skill-artifacts`），Linux 下权限是 600。请再拷一份到别的机器。
- 使用外部 MySQL（`--external-db`）或达梦（`--dm`）时，`reachai backup` 只备份密钥、配置和制品文件，数据库请用你们平时的方式备份。
- 备份时暂停制品发布，预留归档和解包校验空间。新版脚本会记录数据库类型、文件的 SHA-256 摘要及运行中 Control 和 Web 的镜像 ID。数据库导出或密钥缺失、文件校验失败时，会停止备份及依赖该备份的升级和卸载。明确设置 `REACHAI_BOOTSTRAP_GENERATE_SECRETS=false` 的环境要另行保管外部密钥。
- 建议每天定时备份：`crontab -e` 加一行 `0 3 * * * /usr/local/bin/reachai backup >/dev/null 2>&1`。

## 恢复

```bash
reachai restore backups/reachai-20261028-140334.tar.gz
# Windows PowerShell：
# .\reachai.ps1 restore backups\reachai-20261028-140334.zip
```

只恢复来源可信的备份。先用包里的 `reachai.env` 核对数据库、密钥来源和版本，在当前安装目录的 `reachai.env` 中准备匹配配置，并在本机准备对应镜像。数据目录可以换盘。脚本会在停服务前检查必需文件、数据库类型和版本，核对新包的文件摘要及已记录的镜像 ID。旧包缺少清单或备份时服务未运行，需自行核对镜像。

恢复会覆盖内置数据库、密钥和同名制品文件，完成后自动重启。仅目标目录中存在的其他文件会保留。当前目录的 `reachai.env` **不会被覆盖**。

## 升级

先用**目标版本**的 Control 和实际数据库配置做[只读版本检查](../../sql/README.md#版本检查与升级)。Linux 的 `reachai db plan` 使用当前 Compose 配置的 Control 镜像。若仍指向旧版，或在 Windows、源码环境下操作，可用目标版本的 Control JAR 检查。

- `READY` 表示版本和受检结构已匹配，可以升级应用。
- `EMPTY` 时先确认没有连错库，再按[新环境](../../sql/README.md#新环境)安装。
- 当前唯一基线为 `20261230.01`。旧版本链和未登记的非空库不能原地升级。保留原库、程序、配置、密钥和制品，另用专用空库或空模式安装整套目标版本。重新配置项目、授权、业务连接和命名 Key。需要保留业务数据时，单独安排迁移和回读验证。
- 只有后续版本才可能出现 `PENDING`。先在隔离副本验证，停写并备份，再按[执行计划](../../sql/README.md#执行计划)复核摘要、执行并确认 `READY`。
- 遇到 `CONFLICT`、`INCOMPLETE` 或 `DRIFT` 时停止升级，核对版本历史、实际结构与备份。不要直接执行整份升级文件或改写版本记录。

已有库确认 `READY` 后再升级应用。

```bash
reachai upgrade            # 跟随当前版本标签（默认 dev）拉最新镜像
reachai upgrade v0.2.0     # 升到指定版本
```

`reachai upgrade` 会备份当前配置和内置库，下载成功后才切换版本、重启并体检。它不会迁移已有库，这次备份也不能替代改库前的备份。外部库由 DBA 负责备份和恢复演练，`reachai restore` 不会恢复外部库。使用 `dev` 等可变标签时，先保留原镜像和 ID。拉取失败不会改写配置，但同名标签可能已指向部分新镜像。

- 升级后再次检查数据库版本，确认 `READY` 且没有待执行版本，回读关键数据、授权和中文内容。
- 如需回退，先停止应用，准备旧版配置和镜像，将 `REACHAI_VERSION` 改回原来的版本。若升级前已迁移数据库，选迁移前的配套备份。外部库由 DBA 先恢复。最后运行 `reachai restore`，再核对服务和业务数据。

## 分批开放智能体跨项目能力

升级前备份并核对内部工具、市场连接、宿主入口与写入授权。先为少量 Agent 和目标操作授权，确认员工权限、审批和回执后扩大范围。单个项目有问题时先停用对应授权或连接。需要全局暂停时，将下列 Spring 属性设为 `true` 并在对应服务所有实例加载，默认均为 `false`。

| 服务 | 属性 | 影响 |
| --- | --- | --- |
| Runtime | `eaf.agent.composition.pause-activation` | 拒绝包含关联查询、写声明或市场连接的新发布。保留线上版本、草稿和授权 |
| Runtime | `eaf.agent.composition.pause-market` | 阻止 Agent 和 Workflow 通过市场执行器发送请求。保留连接和申请 |
| Control | `eaf.agent.composition.pause-writes` | 隐藏跨项目写入选项并拒绝派发。记录查询与回执核对仍可用 |

暂停不会撤回已送达目标系统的请求。恢复前按执行编号核对派发中和结果未知的步骤，先排除重复派发，再恢复入口。调整或撤回策略后，需要重新核准未完成的操作。

## 打开可选功能

改 `reachai.env` 后运行 `reachai restart` 生效。

### 开启 AI Coding 对话审批

默认关闭。先核对[数据库版本](../../sql/README.md#版本检查与升级)及平台 AI 审批加密密钥，在所有 Control 实例部署相同配置和匹配版本的管理端。只有客户端能为该应用提供隔离的浏览器源与存储时才启用。以下是配置示例，域名需替换成实际部署值。

```yaml
reachai:
  platform-ai:
    review-ui-base-url: https://reach.example.com
    review-trusted-origins: https://reach-review.example.net
```

- 第一项是用户访问工作台和审批接口的公开地址，可含部署前缀。反向代理向 Control 转发 `/api/ai-review/` 的 POST 和 OPTIONS，保留 Origin 和 Authorization，不记录凭据或请求正文。不要重定向。
- 第二项是宿主分配给此审批卡片的**独立浏览器源**，多个用逗号分隔，精确到协议、主机和端口。它必须与实际 iframe 发起请求时的 Origin 一致。拒绝空来源、`null`、通配符、共享插件源和来历不明的域名。两项均要求 HTTPS，允许本机回环 HTTP 用于测试。无法提供隔离源的客户端继续使用工作台。
- 重新连接后应能发现 [`reachai_review` 和 `reachai_managed_review`](../protocols.md#对话审批卡片)。先用测试账号核对配对、拒绝、撤销和工作台同步。断开配对请在「访问凭据」中操作。停用时先断开配对，再移除两个配置项。无需更换平台登录 Cookie 策略。

对话审批和[托管调度](../operations.md#执行器版本与托管任务)分别开启。验证托管命令时，用测试账号发起一条需审批的 Codex 任务。按[开发者步骤](../developer/ai-tool-handoff.md#怎么处理-ai-提交的申请)确认后，核对同一执行编号下的决定、执行器接收记录和命令结果。仅看到审批回执还不能确认执行已恢复。

### 开启自动化

管理人员的「自动化中心」默认只能保存草稿、不会按计划运行。要打开，在 `reachai.env` 里加一行：

```bash
REACHAI_AUTOMATION_ENABLED=true
```

执行 `reachai restart` 后，确认自动化中心顶部显示「调度已开启」。再检查具体计划的同步状态、下一次触发时间和到期后的运行记录。调度开启只表示服务可用。待核对的运行请先查业务回执，避免重复发起。用法见 [让 AI 按计划自动办事](../manager/automations.md)。

### 项目助手的业务能力检索

升级含批量契约的版本时，先升级 Capability，再升级 Control 和 Runtime，最后更新管理端。内部操作超过两项时 Control 按批向 Capability 复核，旧节点不支持批量契约时无法加载大目录。已授权接口更改或撤销后，重新核对受影响的发布。仅增补其他接口时，原授权范围不会自动扩大。

在 [Agent 的加载与检索](../developer/agent.md#选择-agent-可用的项目能力) 中指定模型，或为 Control 配置 `REACHAI_DISCOVERY_EMBEDDING_MODEL` 和 `REACHAI_DISCOVERY_RERANK_MODEL`。项目助手按授权目录预热。自动加载遇到超出数量上限的目录时提前分批处理，直接使用按需检索时从首次检索开始处理。只有当前可见且允许发送给模型的接口文本会参与向量匹配。目录文字变动后按内容摘要补算。不可用时仍能按关键词查找。

Control 默认在本机 `./.reachai/discovery-vectors` 保存可重建的项目接口向量。用 `REACHAI_DISCOVERY_CACHE_DIRECTORY` 指向专用可写目录，设为空字符串可关闭落盘。各节点独立预热，最多保留 7 天的有效向量，单个范围最多 64 MiB，目录清理目标为 256 MiB。请按项目数据限制访问，升级或迁移时无需备份此缓存。缓存不含原文、查询或授权，个人应用的目录不会写入磁盘。

### 开启知识库向量检索（Milvus）

在 `reachai.env` 的 `COMPOSE_PROFILES` 列表中加入 `milvus`，保留当前已启用的其他项。使用外部数据库时无需加入 `mysql`。保存后运行 `reachai start`。多占约 1.5G 内存。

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

使用侧车 Worker 时先升级到提供签名管理探测接口 `POST /v1/admin/inspect` 的版本。缺少该接口时管理端报告节点不可用。公开的 `/healthz` 仅用于容器存活检查。

Skill 仍需获得脚本执行许可。Workflow 轻量 Python 的执行方式单独配置。允许 Agent 自主编程或选择独立沙箱前，请先确认目标节点已启用[独立代码执行](../../workers/sandbox-worker/README.md#独立代码执行)。安装办公组件不会自动开放轻量代码节点的导入范围。

### 访问内网里的业务系统

业务系统在内网其他机器（如 192.168.x.x）时，在 `reachai.env` 里打开（本机模式默认已打开）：

```bash
RUNTIME_HTTP_EGRESS_ALLOW_PRIVATE=true
```

### 调整 Agent 流式请求并发

Runtime 为内部和公开 Agent 流式执行入口共用独立的线程池。每个实例默认最多同时处理 32 个流式请求，达到上限时新请求在 Runtime 入口返回 HTTP 503，不排队。心跳调度独立运行。

可将 Runtime 环境变量 `RUNTIME_AGENT_STREAM_MAX_CONCURRENT` 设为正整数，重启对应实例后生效。按实际模型限额、内存和下游吞吐量分批验证，观察高峰期的首条响应时间、完成时间与拒绝数。若涉及业务写入，先核对原请求的执行回执再决定是否重试。

### 调整内存

每个服务的 Java 内存由 `REACHAI_JAVA_OPTS_*` 控制，安装时按机器内存自动设置。服务因内存不足被杀时，可以调小 `-Xmx`，或给机器加内存、开 swap。

## 卸载

```bash
reachai uninstall
```

会先问你要不要保留数据：

- **保留数据**（直接回车）：删除容器、网络、ReachAI 镜像和 `reachai` 命令，数据库、密钥、上传的文件和备份留在安装目录。使用匹配的原版本和配置重新运行 `install.sh --dir <安装目录>` 可沿用原管理员密码。换版本前先按[升级](#升级)核对数据库。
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
