# 安装 ReachAI

> 适合：负责安装和维护 ReachAI 的运维、开发同学。读完你能用一条命令在服务器、自己电脑或 Windows 上装好 ReachAI。
>
> 只想先看看效果？用 [在自己电脑上体验 ReachAI](../start/try-in-10-minutes.md)，它自带一套接好的芋道 ERP。

## 做完你会得到什么

一套能用的 ReachAI：浏览器打开访问地址，用 `admin` 和初始密码登录管理台。之后按 [第一次登录](first-login.md) 接模型、接业务系统。

## 开始前你需要

| 项目 | 最低 | 推荐 |
| --- | --- | --- |
| CPU / 内存 | 2 核 4G（不开 Milvus） | 4 核 8G（开 Milvus） |
| 磁盘 | 20G 可用 | 50G 以上 |
| 系统 | 能装 Docker 的 Linux（x86_64 / arm64）、macOS、Windows 10/11 | Ubuntu 22.04 / Debian 12 / CentOS Stream 9 |
| 软件 | Docker 24+，docker compose 2.24+ | — |

- 服务器只需要对外开放一个端口（默认 8080）；配了反向代理就只开 80 / 443。
- 机器要能访问镜像仓库 `ghcr.io`。国内服务器访问慢时，见 [常见问题](troubleshooting.md) 里的镜像加速。
- 要让员工用 Codex / Claude Code 连 ReachAI，最好准备一个域名和 HTTPS 证书，见下文「配域名和 HTTPS」。

## 选一种安装方式

新装时，内置 MySQL 自动创建专用空库。使用外部数据库时，请先准备 MySQL 8 空库或达梦 DM8 空模式。启用首次初始化时，首个服务获取数据库会话锁后建表并写入种子和版本记录。也可由 DBA 按[新环境](../../sql/README.md#新环境)预建。已有表时先用目标版本做[升级检查](operations.md#升级)。关闭自动初始化仍会检查版本。

下面几种方式使用同一套服务。公开镜像名为 `reachai-server-public` 和 `reachai-web-public`。使用自建镜像仓库时，请按这两个名称同步镜像。旧安装目录里的 Compose 文件不会随镜像自动更新，切换前请备份目录并同步更新部署文件。

### 方式一：Linux 服务器（给团队用）

```bash
curl -fsSL https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.sh | sudo bash -s -- --server
```

安装过程会问两个问题：访问端口、浏览器访问地址（有域名就填域名）。没有 Docker 时会提示自动安装。最后屏幕上会打印访问地址、管理员账号 `admin` 和随机生成的初始密码。**把初始密码记下来。**

常用参数（加在 `--server` 后面）：

| 参数 | 作用 |
| --- | --- |
| `--url https://reachai.example.com` | 直接指定访问地址，不再提问 |
| `--port 8080` | 访问端口 |
| `--with-milvus` | 同时装 Milvus，知识库才能做向量检索（多占约 1.5G 内存） |
| `--dm` | 使用外部达梦 DM8，先准备[独立应用模式](#使用达梦-dm8) |
| `--external-db` | 使用外部 MySQL 8，新装前建好专用 `utf8mb4` 空库 |
| `--version v0.1.0` | 固定镜像版本，默认 `dev` 跟随最新开发版 |
| `--registry <地址>` | 换镜像仓库（国内加速） |
| `--dir /data/reachai` | 换安装目录 |
| `--yes` | 不提问，全部用默认值 |

### 方式二：自己电脑试用（Linux / macOS）

```bash
curl -fsSL https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.sh | bash
```

本机模式只监听 `127.0.0.1`，打开 http://localhost:8080 。和服务器模式的区别只在默认配置：ReachAI 可以访问本机和内网里的业务系统（业务系统在本机时，在 ReachAI 里填 `http://host.docker.internal:端口`）。

macOS 需要先装好并打开 [Docker Desktop](https://www.docker.com/products/docker-desktop/)。

### 方式三：Windows（Docker Desktop）

先装好并打开 Docker Desktop（需要 WSL2），然后在 PowerShell 里运行：

```powershell
irm https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.ps1 | iex
```

装在 `%USERPROFILE%\reachai`。要用服务器模式或带参数，先下载再运行：

```powershell
irm https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.ps1 -OutFile install.ps1
Set-ExecutionPolicy -Scope Process Bypass
.\install.ps1 -Mode server -Port 8080 -Url https://reachai.example.com -WithMilvus
```

装好后在安装目录用 `.\reachai.ps1 status | doctor | logs | restart | backup | upgrade` 管理，用法和 Linux 的 `reachai` 命令一样。

### 方式四：已经会用 Docker

```bash
mkdir reachai && cd reachai
base=https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy
curl -fsSLO $base/docker-compose.yml -fsSLO $base/milvus-embedEtcd.yaml
curl -fsSL $base/reachai.env.example -o reachai.env
vi reachai.env          # 填管理员密码和选用的数据库配置
docker compose --env-file reachai.env up -d --wait
```

### 方式五：没有外网，或镜像下载不了

在能上网的机器上导出镜像，拷到服务器上导入，再用 `--no-pull` 安装：

```bash
# 能上网的机器
docker pull ghcr.io/w8123/reachai-server-public:dev
docker pull ghcr.io/w8123/reachai-web-public:dev
docker pull mysql:8.0
docker save ghcr.io/w8123/reachai-server-public:dev ghcr.io/w8123/reachai-web-public:dev mysql:8.0 | gzip > reachai-images.tar.gz
# 服务器（同时把仓库的 deploy 目录拷过去）
docker load < reachai-images.tar.gz
sudo bash deploy/install.sh --server --no-pull
```

也可以在源码目录里现场构建镜像：`bash deploy/install.sh --build`（第一次约 10 分钟或更久）。

## 为 Linux 或 macOS 打包安装文件

要先检查文件或制作系统安装包，可在源码目录运行以下命令。请使用自己控制的临时目录，`--dir` 指定目标机器上的绝对安装路径。

```bash
stage="$(mktemp -d)"
DESTDIR="$stage" bash deploy/install.sh --dir /opt/reachai
ls "$stage/opt/reachai"
```

脚本把 Compose 文件、Milvus 配置、`reachai` 命令和 `reachai.env.example` 写入暂存目录。它会拒绝已有的目标目录和暂存树内的符号链接。此模式不调用 Docker、不创建密码或系统命令链接，也不执行卸载。将目录放到目标机器后，进入安装目录，复制模板为 `reachai.env`，限制文件权限为 `600`，按上面的手动部署步骤填入配置并启动。正常安装时请取消设置 `DESTDIR`。

## 使用达梦 DM8

新安装在 Linux 安装脚本加 `--dm`，按提示填写容器可达的数据库地址、端口、应用用户名、模式和密码。请使用含此功能的脚本和对应镜像。脚本不会安装达梦，也不会替已有部署切换数据库。手动使用 Compose 时，从 `COMPOSE_PROFILES` 删除 `mysql`，在安装目录的 `reachai.env` 中设置以下项目。

```dotenv
REACHAI_DB_TYPE=dm
REACHAI_DB_HOST=dm.internal.example
REACHAI_DB_PORT=5236
REACHAI_DB_USER=REACHAI
REACHAI_DB_SCHEMA=REACHAI
REACHAI_DB_PASSWORD=
```

请用实际内网地址，并通过受保护配置补齐密码。也可以用 `REACHAI_DB_URL` 指定 JDBC 地址，用户名、密码单独配置。不要混用不同目标的 `SPRING_DATASOURCE_*`、`REACHAI_DB_*` 或旧连接地址。六个服务应指向同一应用模式。继续使用原 MySQL 库前，先确认目标版本的检查结果为 `READY`。

安装前按[数据库准备要求](../../sql/README.md#新环境)核对模式、编码、权限和安装方式。将已有 MySQL 部署切到空达梦会得到一套空系统，业务数据和原有密钥须单独迁移与验证。

## 装好后目录里有什么

```text
reachai/                 （root 安装在 /opt/reachai，其他用户在 ~/reachai）
├── reachai.env          配置（含自动生成的密码，权限 600）
├── docker-compose.yml   服务编排，一般不用改
├── data/                密钥 secrets.properties、知识库原件、Skill 包
├── mysql/               自带 MySQL 的数据
├── backups/             reachai backup 的备份
└── reachai              运维命令（已链接到 /usr/local/bin/reachai）
```

**`reachai.env` 和 `data/secrets.properties` 很重要**：前者有数据库密码，后者用来加密模型 API Key 等敏感信息。不要贴到聊天里，不要提交到 Git，备份时一定要带上（见 [日常运维](operations.md)）。

## 按需开启文档工作台

1. 文档、快照与防重放表已随基线创建。已有部署启用文档服务前，按[版本检查与升级](../../sql/README.md#版本检查与升级)确认数据库为 `READY`。
2. 在部署目录的 `reachai.env` 中给 `COMPOSE_PROFILES` 追加 `document`，保留原有各项。例如原值为 `mysql` 时改成 `mysql,document`。同时设置 `REACHAI_DOCUMENT_ENABLED=true`。使用包含文档模块的新镜像，按原方式更新服务。
3. 独立 JAR 环境启动 `reachai-document-service`，默认端口 18609。给 Control 设置上述开关和内网 `REACHAI_DOCUMENT_SERVICE_URL`。两端沿用相同的内部密钥与数据库配置，勿向浏览器开放服务端口。反向代理须允许完整请求体，文档命令上限 13 MiB。
4. 确认文档服务的 `/actuator/health` 可用，登录后打开「我的 → 文档工作台」，新建、保存并重新打开一份测试稿。业务系统接入另见[嵌入文档工作台](../developer/embed-documents.md)。

### 配置 PDF 编辑环境

PDF 功能复用基线中的文档表，无需另行建表。先更新 Document 和 Control，再更新管理端和业务系统使用的文档 SDK。源码中的服务端镜像构建步骤会安装 PDFluent、PDFium、Poppler 和文泉驿字体。沿用旧镜像时需重新构建或换用包含这些依赖的版本。

独立 JAR 只需在 Document 主机准备运行环境。更新服务时同步安装新版依赖。PDFluent 改写后若超过 8 MiB，会先用 pikepdf 无损压缩对象流，再执行回读和版面核验。压缩后仍超限则保留原版本。安装 Python 3.11 或更高版本和 Poppler，让服务账号可从 PATH 执行 `pdftotext` 与 `pdftoppm`。在源码根目录创建专用环境，以下为 Windows 示例。

```powershell
python -m venv .reachai/pdf-runtime
.\.reachai\pdf-runtime\Scripts\python.exe -m pip install --only-binary=:all: -r services/reachai-document-service/requirements-pdf.txt
```

文档服务只用 Pillow 的常规图像处理功能。[Pillow 的 ImageMath 公告](https://github.com/advisories/GHSA-rr9w-vmjp-9cg9)涉及整数除法和取模。文档和 Office、Full 沙箱镜像在构建时移除相关扩展并验证它不能加载。自行安装的 Python 环境仍包含扩展，请勿用 ImageMath 处理不可信输入，升级到修复版本后再启用相关计算。

Linux 可使用 `python3 -m venv .reachai/pdf-runtime` 和 `.reachai/pdf-runtime/bin/python` 执行相同的 pip 安装命令。服务从当前目录向上两级查找上述虚拟环境。部署路径不同时把 `REACHAI_PDF_PYTHON` 指向解释器的绝对路径。服务账号需要独立的可写临时目录，建议以低权限运行并限制容器内存与网络访问。

当原件字库缺字时，Windows 会尝试匹配本机字体，Linux 默认使用文泉驿正黑。可通过 `REACHAI_PDF_FONT` 指定本地 TTF 或 TTC 文件。请使用允许嵌入文件的字体，并在目标环境检查字形。服务健康检查不包含原生编辑依赖，升级后应导入可选字的中文测试 PDF，逐处验证替换预览、保存、下载及重开。操作见[原页改字](../business/documents.md#在-pdf-原页修改文字)。

## 确认安装成功

```bash
reachai doctor
```

各项都是正常，浏览器能打开访问地址并登录，就装好了。

## 配域名和 HTTPS

员工的 AI 工具要从自己电脑连到 ReachAI，访问地址必须是员工电脑能打开的地址（不能是 localhost），建议用 HTTPS。ReachAI 只需要把整个站点反向代理到 `127.0.0.1:8080`：

1. 在 `reachai.env` 里把 `REACHAI_BIND` 改成 `127.0.0.1`（只让本机的 Nginx 访问），`REACHAI_PUBLIC_URL` 改成 `https://你的域名`。
2. 运行 `reachai restart` 让配置生效。
3. 配 Nginx（宝塔面板：网站 → 添加站点 → 反向代理到 `http://127.0.0.1:8080`，再申请 SSL 证书）：

```nginx
server {
    listen 443 ssl http2;
    server_name reachai.example.com;
    ssl_certificate     /path/fullchain.pem;
    ssl_certificate_key /path/privkey.pem;
    client_max_body_size 100m;

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        # 对话是流式输出，不能缓冲
        proxy_buffering off;
        proxy_read_timeout 600s;
    }
}
```

4. 运行 `reachai doctor`，「访问」一栏应显示 `https://你的域名 可以打开`。

## 让 AI 编程工具帮你部署

让 Codex、Claude Code 帮你部署或排障时，把本页和 [日常运维](operations.md) 发给它，并告诉它下面几条规矩：

1. 以你指定的目标、范围和现网结构为准。本页的安装脚本与 `reachai` 命令适用于它管理的容器环境；已有宝塔托管、systemd 等部署方式时，按现有方式维护，不要求先迁移。
2. 改配置前先读当前文件，核对实际生效方式，保留和任务无关的修改。
3. 改数据库前先备份；自带 MySQL 用 `reachai backup`，外部库由 DBA 另行备份。**不要在已有库上重跑初始化脚本**。
4. 没有你的明确同意，不删除 `data/`、`mysql/` 等数据目录；不把 `reachai.env`、`secrets.properties` 的内容贴到聊天或提交到 Git。
5. 在你已经授权的部署、重启或排障范围内持续推进，不因为某个操作没写在本页就反复确认；超出范围的新操作再问你。
6. 按现网方式看状态和日志：容器环境用 `reachai doctor`、`reachai logs <服务>`；systemd 环境用 `systemctl`、`journalctl` 和应用日志。
7. 完成后验证真实的访问地址能打开、能登录。

## 下一步

- [第一次登录和「开始使用」](first-login.md)
- [日常运维：升级、备份、恢复、卸载](operations.md)
