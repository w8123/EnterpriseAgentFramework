# 开发

开发 ReachAI 时遵循[仓库约定](../AGENTS.md)。按[架构](architecture.md)定位负责的服务，再选择构建与验证方式。

## 构建与启动

使用 JDK 17、Maven、Node.js 和 npm。直接用 Maven 构建 Control 还需要 Python 3，Windows 默认调用 `python`，其他系统调用 `python3`，可用 `-Dpython.executable=路径` 指定解释器。安装和启用基础设施见[运维](operations.md)。

```powershell
mvn -pl reachai-control-service,reachai-runtime-service,reachai-capability-service,reachai-knowledge-service,reachai-model-service -am -DskipTests compile
```

本地一条命令启动用 `./dev.sh up`（Windows：`.\dev.ps1 up`），它生成 `reachai.env`、用 Docker 起 MySQL、编译并按 Model → Knowledge → Capability → Runtime → Control 启动服务和管理端。Windows 在 `REACHAI_DOCUMENT_ENABLED=true` 且文档服务 URL 指向回环地址时，会在 Runtime 之前启动 Document（默认端口 `18609`），远程地址由外部管理。已有数据库先按[安装说明](admin/install.md#按需开启文档工作台)升级。也可以使用仓库 `.run/` 配置或各模块的 `mvn spring-boot:run`。各服务都会读取当前目录或上一级的 `reachai.env`（同名环境变量优先），空库自动按 `sql/initV2.sql` 建表，本机密钥首次启动生成到 `reachai.env` 旁边的 `.reachai/secrets.properties`。只把需要用户决定的项写进 `reachai.env.example`；很少调整的参数直接写成 `application.yml` 的默认值。

```powershell
Set-Location ai-admin-front
npm ci
npm run dev
```

Vite 默认端口 5200。浏览器 API 经 Control，代理规则以 [vite.config.ts](../ai-admin-front/vite.config.ts)为准。

Python SDK 支持 Python 3.10–3.13。Maven 只用 Python 标准库从源码和 `reachai-python/wheel-metadata/` 离线重建 wheel，核对摘要后写入 Control 的构建输出。仓库不存放 wheel。修改 SDK 后，使用 Python 3.12 虚拟环境运行以下命令，提交更新的元数据及摘要。接入说明见 [Python SDK](../reachai-python/README.md)。

```sh
python -m pip install --require-hashes --only-binary=:all: -r reachai-python/build-requirements.txt
python scripts/pack-python-sdk-artifacts.py
python scripts/pack-python-sdk-artifacts.py --check
```

CI 和镜像的 Python 依赖锁定在 `reachai-python/` 与 `sandbox-worker/` 的 `*-requirements.txt`。用 `uv pip compile --python-version 3.12 --python-platform x86_64-unknown-linux-gnu --only-binary :all: --generate-hashes --no-header --no-annotate 输入文件 -o 输出文件` 更新。构建和 Office 依赖取同名 `.in`，测试依赖以 `reachai-python/pyproject.toml` 加 `--extra test -c reachai-python/build-requirements.txt` 生成，完整沙箱的增量依赖以 `full-requirements.in` 加 `-c sandbox-worker/office-requirements.txt` 生成。

Node.js SDK 在 `reachai-node/` 单独构建，执行 `npm ci --prefix reachai-node` 与 `npm test --prefix reachai-node`；更新 SDK 后执行 `node scripts/pack-node-sdk-artifacts.mjs` 生成 Control 分发的包与摘要，`node scripts/pack-node-sdk-artifacts.mjs --check` 校验包与源码的一致性。用 `node scripts/check-node-sdk-consumer.mjs 4` 和 `node scripts/check-node-sdk-consumer.mjs 5` 分别验证两套锁定的 Express 消费端。运行版本、Express 适配及接入约束见 [Node.js SDK](../reachai-node/README.md)。

管理执行器镜像的 CLI 版本由 `managed-executor-worker/runners/package.json` 和对应锁文件固定。变更版本时在该目录使用 `npm install --save-exact --package-lock-only --ignore-scripts` 指定新包版本，并同步更新 Dockerfile 的版本参数。参数与锁定版本不符时构建会停止。

PHP SDK 在 `reachai-php/` 执行 `php tests/run.php`（零依赖）；更新 SDK 后执行 `python scripts/pack-php-sdk-artifacts.py` 生成 Control 分发的 Composer 制品包，`--check` 校验一致性。`reachai-php/tests/e2e/` 的模拟平台和驱动脚本可对真实 Laravel/ThinkPHP 应用跑注册、同步、调用和换票。接入方式见 [PHP SDK](../reachai-php/README.md)。

Go SDK 在 `reachai-go/` 单独构建和测试，执行 `go test ./...`；更新 SDK 后在仓库根目录执行 `python scripts/pack-go-sdk-artifacts.py` 生成 Control 分发的源码包与摘要，`python scripts/pack-go-sdk-artifacts.py --check` 校验包与源码的一致性。接入方式和运行约束见 [Go SDK](../reachai-go/README.md)。

官网源码位于开发仓库的 `reachai-website/`，本地开发、演示地址配置与静态构建见开发库中该模块的 README。开源仓库不分发官网源码；核心服务与管理端无需构建官网。

## 开源同步

开发库保留官网源码与版本历史；开源库排除 `reachai-website/`。排除目录统一维护在 [open-source-policy.json](../scripts/open-source-policy.json)，开源库的 `.gitignore` 作为防误添加措施。开发库不忽略官网。

提交前在开发库根目录运行 `python scripts/check-release.py`。准备好 JDK 17、Maven、Python 3、Node.js 和 `ai-admin-front` 的 npm 依赖。脚本核对六种语言的 SDK 制品、SQL 迁移、页面布局、页头与弹层。它在临时目录构建 Java 模块并比较摘要，保留下载目录原样，最后汇总失败项。C# 源码变化时，先用 `reachai-dotnet/global.json` 指定的 .NET SDK 执行 `node scripts/pack-dotnet-sdk-artifacts.mjs`，检查 NuGet 包和两份摘要。

预检查的是当前工作区。通过后在开发库提交待同步代码及同步规则，再在干净的开源库检出中运行：

```powershell
node scripts/sync-open-source.mjs --source ../EnterpriseAgentFramework-dev --ref dev
node scripts/sync-open-source.mjs --source ../EnterpriseAgentFramework-dev --ref dev --apply
node scripts/check-open-source.mjs
```

首条命令仅预览；`--apply` 将过滤后的文件差异写入开源库工作区和暂存区，不提交、不推送。只读取指定修订的已提交文件，开发库未提交改动保持原样。同步会保留开源专用忽略规则；目标库有未提交文件、源修订缺少同步规则或两库策略不一致时拒绝执行。

审阅暂存差异、运行相关检查后，在开源库单独提交。同步不合并开发库提交历史，不使用直接 merge、pull 或整段 cherry-pick 导入含官网的历史。已进入待发布历史的官网必须在推送前从该历史移除，追加删除提交仍会公开旧版本。

每个开源检出启用推送检查；开发库不要启用此开源钩子：

```powershell
git config --local core.hooksPath .githooks
node --test scripts/open-source-sync.test.mjs
```

[推送钩子](../.githooks/pre-push)检查本次推送的每个分支和标签的完整历史，拦截曾包含排除目录的提交。开源仓库 CI 同样检查文件树与历史；浅克隆须先补齐历史。同步规则不替代提交或推送授权。

## 验证

| 改动 | 最小验证 |
| --- | --- |
| 后端 | 对应 Maven 模块的目标测试；涉及边界时运行架构检查 |
| Python SDK | 支持版本的目标测试、共享协议向量和分发制品一致性；身份与业务调用另做端到端验收 |
| Node.js SDK | 目标测试、共享协议向量和分发制品一致性；身份与业务调用另做端到端验收 |
| PHP SDK | 单元测试、共享协议向量和分发制品一致性；框架适配用 e2e 模拟平台验证 |
| Go SDK | 目标测试、共享协议向量和分发制品一致性；身份与业务调用另做端到端验收 |
| 前端 | 相关行为测试、`npm run build`（包含未使用本地符号与参数检查），并核对真实页面的交互与布局 |
| 体验初始化 Agent | `python scripts/test-quickstart-agent-revisions.py`，使用隔离 API 夹具，不执行真实初始化 |
| 数据库 | 同步 `sql/initV2.sql`；已有环境需要时提供 upgrade SQL，执行后回读结构与中文 |
| 文档与规则 | 按[文档维护](#文档维护)检查引用、服务清单与发布内容 |

平台 MCP 改动先运行 `node scripts/report-platform-ai-coverage.mjs` 和 `node --test scripts/inventory-human-api-operations.test.mjs scripts/report-platform-ai-coverage.test.mjs`。前端请求与工具关联只说明有相关能力，不能证明任务已跑通。

本机已安装 Codex CLI 时，用 `mvn -pl reachai-control-service -am "-Dtest=PlatformMcpCodexCompatibilityTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dreachai.codex.mcp.smoke=true" test` 通过回环地址验证协议和固定操作序列。另加 `"-Dreachai.codex.mcp.model=true"` 切换为模型自主调用测试，使用已登录账号并消耗模型额度。两种模式都只连接临时测试服务，后端用模拟数据，不验证真实账号权限、部署或业务结果。

Java SDK 跨平台安装器运行 `node --test scripts/install-java-sdk.test.mjs` 验证摘要失败阻断；设置 `REACHAI_TEST_REAL_MAVEN` 为 Maven 命令或绝对路径，并先构建 `reachai-capability-sdk`，可额外验证安装到隔离本地仓库。

更新 Java SDK 下载包时，在 JDK 17 下运行 `mvn -pl reachai-spring-boot2-starter,reachai-workflow-jvm -am package`，然后运行 `node scripts/pack-java-sdk-artifacts.mjs`。Starter 及其核心 SDK 继续以 Java 8 字节码分发，内嵌运行器使用 Java 17。

Starter 使用根 POM 管理的 Spring Boot 版本编译和测试。运行时的 Spring 环境由[接入项目](developer/java-starter.md#开始前你需要)提供。修改框架调用时，选择 Spring 5 和 6 都支持的方法签名，确保编译后的 JAR 能在两个版本上运行。

验证 Java 8 接入时，保留 `JAVA_HOME` 指向 JDK 17，另设 `JAVA8_HOME` 指向 JDK 8。打包后运行 `python scripts/check-java8-consumer.py`。它校验下载的 JAR、独立 POM 和字节码，在临时 Maven 仓库解析依赖，再用 Java 8 启动 Spring Boot 2.7.18 订单样例，验证只读方法和 HTTP 错误响应。旧版框架仅用于兼容性测试。样例仅监听回环地址，关闭平台注册。CI 在 Java SDK 打包后执行同一验证。

```powershell
node scripts/verify-architecture.mjs
node --test scripts/check-documentation.test.mjs
git diff --check
```

服务启动后再运行 `node scripts/check-physical-service-smoke.mjs`；更新运行包后用 `node scripts/check-local-service-artifact-freshness.mjs` 核对实际制品。命令执行成功只证明其检查范围，不能代替业务验收。

### Word 内核与 SDK 验证

Windows 环境需要 Chrome、WPS、Poppler 的 `pdftotext` 和样本使用的授权字体。先在 `ai-admin-front` 构建 `npm run build:documents`。以下命令在 `scripts/word-compat` 目录运行，使用 PowerShell 7、Node 22.3+ 和 Python 3.11+。首次运行源码对照时会获取固定版本的 EigenPal，已有对应检出可传入 `-Source`。

```powershell
npm ci --ignore-scripts
python -m pip install -r requirements.txt
python -m unittest test_long_fixtures
./verify.ps1 -WpsOptical
node sdk-smoke.mjs
./verify-roundtrip.ps1 -RunDirectory (Join-Path $env:TEMP ([guid]::NewGuid().ToString()))
```

`verify.ps1` 使用合成夹具对比内核源码和补丁。`verify-roundtrip.ps1` 用打包 SDK 和本地模拟保存接口验证 50、100、300 页固定分页文档。验证获准的本机 DOCX 时，加上 `-TrustedCorpus` 和目录路径，每次指定一个新的私有输出目录。输入目录只读，输出含原文副本、分页正文和 PDF，不能放进仓库或上传。使用前关闭正在编辑的 WPS 文档。预检不代替对文件来源的信任。

查看输出目录下的 `report.json`。脚本核对未改动导出字节、选区、单字修改后全部段落和标识、图片与历史修订，以及 WPS 修改前后逐页栅格。分页按两端都只出现一次的归一化 12 字符片段核对，记录覆盖页数和偏移页。页数相同但正文跨页时比较器返回 2。正文片段不覆盖重复内容、图形和无文本页面，仍需在目标桌面软件中人工检查。

## Windows 与 UTF-8

含中文的脚本、JSON、SQL 或请求体优先保存为 UTF-8 文件再执行。通过 PowerShell 管道向原生程序传递内容前，先在当前会话设置编码。

```powershell
$utf8 = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = $utf8
[Console]::InputEncoding = $utf8
[Console]::OutputEncoding = $utf8
```

API 或数据库写入中文后回读。若出现连续问号或其他乱码，先排查编码再继续验收。

## 排错顺序

1. 用同一接口、身份、数据或错误签名复现问题。
2. 确认路由、owning service、运行制品和配置，再检查代码与数据库。
3. SQL 缺表/缺列先比对 `initV2.sql` 和适用升级；不要直接改 Entity 掩盖结构漂移。
4. 前端核对 API 状态、响应体、作用域与迟到响应；空结果、无权限、加载失败和服务不可用分别处理。
5. 发布或调用失败核对来源契约、执行修订、凭据、ACL 和已发布 pin；不把显示名称或曾经成功当作当前有效证据。

浏览器验证使用可用的真实浏览器工具；隔离夹具注明范围。数据库检查优先使用只读连接，不将数据检查扩大为写入或导出。Windows 文件锁可能影响正在运行的 JAR；只操作已确认归属的进程与制品。

## 文档维护

更新事实时先确定它由谁维护。保留有当前使用者的兼容行为、拒绝条件和恢复方法。删除已失效的说明、讨论记录和重复清单，不另建归档。

| 发生了什么变化 | 改哪里 |
| --- | --- |
| 产品角色、对象或职责改变 | [产品](product.md)和[架构](architecture.md)。新增服务同时登记模块 README、数据归属和接口 |
| 页面、按钮、菜单或操作流程改变 | [角色手册](README.md)包含用户目标、步骤与可观察结果。界面变化时在一键体验环境运行 `node scripts/capture-manual-screenshots.mjs <截图名前缀>`，核对替换后的截图 |
| 协议、运行条件或默认行为改变 | 更新对应技术参考或契约。手册链接到规则，数值与枚举优先引用其定义，避免抄写多份。环境待验项写入[当前边界](status.md) |
| AI 可见工具或使用方法改变 | 核对同一任务的前端交接文本、平台指南、工具描述与实际输入契约。涉及内置 Skill 时遵守[版本规则](agent.md#内置包与来源) |

新增、移动、合并或删除文章时同步入口、引用、锚点及相关检查器。运行 `node scripts/check-documentation.mjs`、`node --test scripts/check-documentation.test.mjs` 和 `git diff --check`。

开发库的官网只发布明确登记的来源。修改手册时核对 `reachai-website/docs.config.js`，在官网目录执行 `npm run check`、`npm test`、`npm run build` 和 `npm run check:dist`，确认网页、搜索、Markdown 与 AI 索引一致。
