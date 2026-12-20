# 开发

开发 ReachAI 时遵循[仓库约定](../AGENTS.md)。按[架构](architecture.md)定位负责的服务，再选择构建与验证方式。

## 源码目录

| 目录 | 内容 |
| --- | --- |
| [sdks/](../sdks/README.md) | 六种语言的业务接入 SDK。Java 核心包、Starter 和可选运行器在 `sdks/java/` |
| [services/](../services/) | 五个核心后端服务和可选的文档服务 |
| [shared/](../shared/) | 公共组件、运行契约和数据库适配模块 |
| [workers/](../workers/) | [沙箱](../workers/sandbox-worker/README.md)和[托管执行器](../workers/managed-executor-worker/README.md) |
| [scripts/](../scripts/README.md) | 仓库级检查、SDK 打包、发布与专项验证工具 |
| [ai-admin-front/](../ai-admin-front/README.md) | 管理端和浏览器嵌入 SDK |

从旧目录结构切换后，在 IDE 中重新加载根 `pom.xml`。仓库外的脚本如果直接读源码或 `target/`，需同步调整路径。Maven 在根目录用 `-pl :artifactId` 选择模块，例如 `mvn -pl :reachai-control-service -am test`。

用平台安装包接入的项目保留原依赖和导入路径。直接引用本地 Git 检出目录的 Go 项目，将本地 `replace` 的目标改到 `sdks/go`，模块名保持不变。平台提供的 ZIP 仍解压为 `reachai-go/`。

## 构建与启动

使用 JDK 17、Maven、Node.js 和 npm。直接用 Maven 构建 Control 还需要 Python 3，Windows 默认调用 `python`，其他系统调用 `python3`，可用 `-Dpython.executable=路径` 指定解释器。安装和启用基础设施见[运维](operations.md)。

```powershell
mvn -pl :reachai-control-service,:reachai-runtime-service,:reachai-capability-service,:reachai-knowledge-service,:reachai-model-service -am -DskipTests compile
```

本地一条命令启动用 `./dev.sh up`（Windows：`.\dev.ps1 up`），它生成 `reachai.env`、默认用 Docker 起 MySQL（填写 `REACHAI_DB_*` 则使用外部数据库）、编译并按 Model → Knowledge → Capability → Runtime → Control 启动服务和管理端。Windows 在 `REACHAI_DOCUMENT_ENABLED=true` 且文档服务 URL 指向回环地址时，会在 Runtime 之前启动 Document（默认端口 `18609`），远程地址由外部管理。已有数据库先按[安装说明](admin/install.md#按需开启文档工作台)升级。也可以使用仓库 `.run/` 配置或各模块的 `mvn spring-boot:run`。各服务都会读取当前目录、上一级或仓库根目录的 `reachai.env`（同名环境变量优先），空库按[目标引擎基线](../sql/README.md)初始化，本机密钥首次启动生成到 `reachai.env` 旁边的 `.reachai/secrets.properties`。只把需要用户决定的项写进 `reachai.env.example`；很少调整的参数直接写成 `application.yml` 的默认值。

```powershell
Set-Location ai-admin-front
npm ci
npm run dev
```

Vite 默认端口 5200。浏览器 API 经 Control，代理规则以 [vite.config.ts](../ai-admin-front/vite.config.ts)为准。

Python SDK 支持 Python 3.10–3.13。Maven 只用 Python 标准库从源码和 `sdks/python/wheel-metadata/` 离线重建 wheel，核对摘要后写入 Control 的构建输出。仓库不存放 wheel。修改 SDK 后，使用 Python 3.12 虚拟环境运行以下命令，提交更新的元数据及摘要。接入说明见 [Python SDK](../sdks/python/README.md)。

```sh
python -m pip install --require-hashes --only-binary=:all: -r sdks/python/build-requirements.txt
python scripts/sdk/pack-python-sdk-artifacts.py
python scripts/sdk/pack-python-sdk-artifacts.py --check
```

CI 和镜像的 Python 依赖锁定在 `sdks/python/` 与 `workers/sandbox-worker/` 的 `*-requirements.txt`。用 `uv pip compile --python-version 3.12 --python-platform x86_64-unknown-linux-gnu --only-binary :all: --generate-hashes --no-header --no-annotate 输入文件 -o 输出文件` 更新。构建和 Office 依赖取同名 `.in`，测试依赖以 `sdks/python/pyproject.toml` 加 `--extra test -c sdks/python/build-requirements.txt` 生成，完整沙箱的增量依赖以 `full-requirements.in` 加 `-c workers/sandbox-worker/office-requirements.txt` 生成。

Node.js SDK 在 `sdks/node/` 单独构建，执行 `npm ci --prefix sdks/node` 与 `npm test --prefix sdks/node`；更新 SDK 后执行 `node scripts/sdk/pack-node-sdk-artifacts.mjs` 生成 Control 分发的包与摘要，`node scripts/sdk/pack-node-sdk-artifacts.mjs --check` 校验包与源码的一致性。用 `node scripts/sdk/check-node-sdk-consumer.mjs 4` 和 `node scripts/sdk/check-node-sdk-consumer.mjs 5` 分别验证两套锁定的 Express 消费端。运行版本、Express 适配及接入约束见 [Node.js SDK](../sdks/node/README.md)。

管理执行器镜像的 CLI 版本由 `workers/managed-executor-worker/runners/package.json` 和对应锁文件固定。变更版本时在该目录使用 `npm install --save-exact --package-lock-only --ignore-scripts` 指定新包版本，并同步更新 Dockerfile 的版本参数。参数与锁定版本不符时构建会停止。

PHP SDK 在 `sdks/php/` 执行 `php tests/run.php`（零依赖）；更新 SDK 后执行 `python scripts/sdk/pack-php-sdk-artifacts.py` 生成 Control 分发的 Composer 制品包，`--check` 校验一致性。`sdks/php/tests/e2e/` 的模拟平台和驱动脚本可对真实 Laravel/ThinkPHP 应用跑注册、同步、调用和换票。接入方式见 [PHP SDK](../sdks/php/README.md)。

Go SDK 在 `sdks/go/` 单独构建和测试，执行 `go test ./...`；更新 SDK 后在仓库根目录执行 `python scripts/sdk/pack-go-sdk-artifacts.py` 生成 Control 分发的源码包与摘要，`python scripts/sdk/pack-go-sdk-artifacts.py --check` 校验包与源码的一致性。接入方式和运行约束见 [Go SDK](../sdks/go/README.md)。

官网源码位于开发仓库的 `reachai-website/`，本地开发、演示地址配置与静态构建见开发库中该模块的 README。开源仓库不分发官网源码；核心服务与管理端无需构建官网。

## SDK 版本与发布

六种业务 SDK 共用仓库和[接入协议](contracts/sdk-protocol.md)，各自记录版本。Java 核心包、Starter 和可选运行器作为一个发布单元。浏览器嵌入包沿用原构建流程。安装和回退见[选择 SDK 版本与升级](developer/sdk-releases.md)。

### 选择版本

先运行 `python scripts/sdk_release.py list`。在原生项目中维护版本和依赖，打包器读取这些配置。Control 和安装页读取[版本记录](../services/reachai-control-service/src/main/resources/ai-assist/sdk-releases.json)。版本号采用 `主版本.次版本.补丁版本`。兼容修复增加补丁版本，兼容新增功能增加次版本。提高最低运行环境、删除公开接口或要求调用方改代码前，评估影响并安排主版本迁移。发布过的同名安装包和历史记录保留原内容。

| 发布单元 | 修改版本时核对 | 验证安装包 |
| --- | --- | --- |
| `java` | 根 POM 的 `reachai.sdk.version`、三个模块自己的版本及独立消费 POM。复制旧消费 POM 为新文件，更新坐标与内部依赖。保留平台父 POM 版本 | 下文的 Java 接入样例 |
| `csharp` | `ReachAI.AspNetCore.csproj`、RegistryClient 心跳 | `python scripts/check-sdk-consumer.py csharp` |
| `python` | `pyproject.toml`、client 心跳和打包后的 wheel 元数据 | 隔离环境安装 wheel 后运行 `python -m pip check` 和 `python -m pytest sdks/python/tests` |
| `node` | `package.json`、锁文件、core 心跳 | `node scripts/sdk/check-node-sdk-consumer.mjs 4 --test-sdk`，再将 4 改为 5 |
| `go` | `client.go` 的 sdkVersion 与 `go.mod`。更换模块主版本时同步核对导入路径 | `python ai-admin-front/scripts/check-go-sdk-snippet.py` |
| `php` | `composer.json` 和 RegistryClient 的 SDK_VERSION | `python scripts/check-sdk-consumer.py php` |

### 记录、验证和留存

1. 根据上表修改目标 SDK，按本页对应的打包命令构建。更新依赖时检查最低运行环境、宿主提供的框架、共享协议测试和示例。只改平台服务时保留未变化的 SDK 版本。
2. 用 `record` 追加记录。下面以 Node.js 为例，参数需要填写本次的实际变更。命令会核对当前制品，并从包配置提取依赖约束。记录只写入当前工作区。
3. 运行目标 SDK 验证、`python scripts/check-release.py` 和发布工具测试。检查已发布版本时，工具逐项对比基准提交。构建输出中的 JAR 和 wheel 由构建流程生成。已有环境的旧包应提前归档。
4. 用 `bundle` 保存已验证的包、逐文件 SHA-256 和版本记录。将归档留在团队的制品库，随版本保存对应代码修订和验证结果。使用可信版本库的记录核验后再解压，保留应用自己的依赖锁文件。

```sh
python scripts/sdk_release.py record node --runtime "Node.js 20+，Express 4.18–5.x" --dependencies "宿主提供 Express" --notes "本次实际变更" --upgrade "本次升级步骤"
python scripts/sdk_release.py check --base HEAD
python -m unittest discover -s scripts -p "test_sdk_release.py"
python scripts/sdk_release.py bundle node
python scripts/sdk_release.py verify output/sdk-releases/reachai-node-1.0.0.zip
```

`verify` 的路径替换为实际输出。它只使用归档与本地可信记录。旧版本已从下载目录移除时，仍能核验留存包。`bundle all` 需要六种当前版本的下载文件全部就绪。`bundle java --version 1.0.0-SNAPSHOT` 仅适用于仍保留对应旧文件及摘要的检出。任何已有的同名归档内容不同时都会停止写入。

在 GitHub 手动运行 CI，选择 `sdk_bundle` 可以将指定语言或全部 SDK 的离线包保存为本次运行的构建产物。默认不导出。发布前还要核对整次运行的仓库、语言矩阵和应用测试结果。该操作不创建 GitHub Release，也不推送到公共包仓库。

## 源码发布

版本标签的源码包、签名与 SLSA 来源证明见[源码发布与验签](release-source.md)。

## 开源同步

开发库保留官网源码与版本历史；开源库排除 `reachai-website/`。排除目录统一维护在 [open-source-policy.json](../scripts/open-source-policy.json)，开源库的 `.gitignore` 作为防误添加措施。开发库不忽略官网。

提交前在开发库根目录运行 `python scripts/check-release.py`。准备好 JDK 17、Maven、Python 3、Node.js 和 `ai-admin-front` 的 npm 依赖。脚本核对六种语言的 SDK 制品、SQL 迁移、页面布局、页头与弹层。它在临时目录构建 Java 模块并比较摘要，保留下载目录原样，最后汇总失败项。C# 源码变化时，先用 `sdks/dotnet/global.json` 指定的 .NET SDK 执行 `node scripts/sdk/pack-dotnet-sdk-artifacts.mjs`，检查 NuGet 包和两份摘要。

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

[贡献要求](../CONTRIBUTING.md)中的源码格式检查可在本地执行。下例检查相对当前提交的改动，新文件先加入暂存区。检查整个分支时将 `HEAD` 换为分支基准提交。

```sh
git -c core.whitespace=blank-at-eol,blank-at-eof,space-before-tab,tab-in-indent,cr-at-eol diff --check HEAD -- '*.java' '*.ts' '*.tsx' '*.vue' '*.js' '*.mjs' '*.py' '*.cs' '*.php'
```

| 改动 | 最小验证 |
| --- | --- |
| 后端 | 对应 Maven 模块的目标测试；涉及边界时运行架构检查 |
| Python SDK | 支持版本的目标测试、共享协议向量和分发制品一致性；身份与业务调用另做端到端验收 |
| Node.js SDK | 目标测试、共享协议向量和分发制品一致性；身份与业务调用另做端到端验收 |
| PHP SDK | 单元测试、共享协议向量和分发制品一致性；框架适配用 e2e 模拟平台验证 |
| Go SDK | 目标测试、共享协议向量和分发制品一致性；身份与业务调用另做端到端验收 |
| 前端 | 相关行为测试、`npm run build`（包含未使用本地符号与参数检查），并核对真实页面的交互与布局 |
| 体验初始化 Agent | `python scripts/dev/test-quickstart-agent-revisions.py`，使用隔离 API 夹具，不执行真实初始化 |
| 数据库 | 按[数据库修改规则](../sql/README.md#修改规则)同步基线、版本和达梦脚本，在两种引擎验证结构、种子与中文 |
| 文档与规则 | 按[文档维护](#文档维护)检查引用、服务清单与发布内容 |

平台 MCP 改动先运行 `node scripts/evaluation/report-platform-ai-coverage.mjs` 和 `node --test scripts/evaluation/inventory-human-api-operations.test.mjs scripts/evaluation/report-platform-ai-coverage.test.mjs`。前端请求与工具关联只说明有相关能力，不能证明任务已跑通。

本机已安装 Codex CLI 时，用 `mvn -pl :reachai-control-service -am "-Dtest=PlatformMcpCodexCompatibilityTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dreachai.codex.mcp.smoke=true" test` 通过回环地址验证协议和固定操作序列。另加 `"-Dreachai.codex.mcp.model=true"` 切换为模型自主调用测试，使用已登录账号并消耗模型额度。两种模式都只连接临时测试服务，后端用模拟数据，不验证真实账号权限、部署或业务结果。

Java SDK 跨平台安装器运行 `node --test scripts/sdk/install-java-sdk.test.mjs` 验证摘要失败阻断；设置 `REACHAI_TEST_REAL_MAVEN` 为 Maven 命令或绝对路径，并先构建 `reachai-capability-sdk`，可额外验证安装到隔离本地仓库。

更新 Java SDK 下载包时，在 JDK 17 下运行 `mvn -pl :reachai-spring-boot2-starter,:reachai-workflow-jvm -am package`，然后运行 `node scripts/sdk/pack-java-sdk-artifacts.mjs`。Starter 及其核心 SDK 继续以 Java 8 字节码分发，内嵌运行器使用 Java 17。

Starter 使用根 POM 管理的 Spring Boot 版本编译和测试。运行时的 Spring 环境由[接入项目](developer/java-starter.md#开始前你需要)提供。修改框架调用时，选择 Spring 5 和 6 都支持的方法签名，确保编译后的 JAR 能在两个版本上运行。

验证 Java 8 接入时，保留 `JAVA_HOME` 指向 JDK 17，另设 `JAVA8_HOME` 指向 JDK 8。打包后运行 `python scripts/sdk/check-java8-consumer.py`。它校验下载的 JAR、独立 POM 和字节码，在临时 Maven 仓库解析依赖，再用 Java 8 启动 Spring Boot 2.7.18 订单样例，验证只读方法和 HTTP 错误响应。旧版框架仅用于兼容性测试。用同一份制品执行 `python scripts/sdk/check-java8-consumer.py --boot3`，在 Java 17 和平台所用的 Spring Boot 3 版本上执行同一组断言。样例仅监听回环地址，关闭平台注册。CI 在 Java SDK 打包后执行同一验证。

```powershell
node scripts/verify-architecture.mjs
node --test scripts/docs/check-documentation.test.mjs
git diff --check
```

服务启动后再运行 `node scripts/dev/check-physical-service-smoke.mjs`；更新运行包后用 `node scripts/dev/check-local-service-artifact-freshness.mjs` 核对实际制品。命令执行成功只证明其检查范围，不能代替业务验收。

### PDF 原文修改验证

按[安装说明](admin/install.md#配置-pdf-编辑环境)配置文档服务的本地依赖后，在仓库根目录执行以下命令。第一个测试使用临时 PDF 和内存数据库，检查所有权、预览、提交、冲突和历史版本。后两条命令使用真实样本。

```powershell
mvn -pl :reachai-document-service -am "-Dreachai.pdf.test=true" test
.\.reachai\pdf-runtime\Scripts\python.exe -I -B scripts/pdf-compat/verify.py "$samples"
mvn -pl :reachai-document-service -am "-Dreachai.pdf.test=true" "-Dreachai.pdf.sample=$samples\reserve.pdf" test
```

将 `$samples` 设为仓库外的样本目录绝对路径。按[样本清单](../scripts/pdf-compat/fixtures.json)中的来源准备五份公开文件，命名为 `tax.pdf`、`office.pdf`、`reserve.pdf`、`college.pdf`、`uni.pdf`。脚本离线核对 SHA-256，逐例在临时目录中执行，核对目标文字与应拦截的情况。按同一清单的 `longSources` 准备 `inov.pdf`、`lux.pdf`，在 `verify.py` 命令末尾追加 `--long` 可复测图文表格、同页第二处定位、保存时压缩和末页选区外变化拦截。不同版本的 Poppler 抗锯齿可能影响框外像素检查，需记录实际结果。管理端和嵌入端在 `ai-admin-front` 运行 `npm run test:documents` 和 `npm run build`。在浏览器验证选区、建议采纳、版本对照、下载重开和只读入口。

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
| 页面、按钮、菜单或操作流程改变 | [角色手册](README.md)包含用户目标、步骤与可观察结果。界面变化时在一键体验环境运行 `node scripts/docs/capture-manual-screenshots.mjs <截图名前缀>`，核对替换后的截图 |
| 协议、运行条件或默认行为改变 | 更新对应技术参考或契约。手册链接到规则，数值与枚举优先引用其定义，避免抄写多份。环境待验项写入[当前边界](status.md) |
| AI 可见工具或使用方法改变 | 核对同一任务的前端交接文本、平台指南、工具描述与实际输入契约。涉及内置 Skill 时遵守[版本规则](agent.md#内置包与来源) |

新增、移动、合并或删除文章时同步入口、引用、锚点及相关检查器。运行 `node scripts/docs/check-documentation.mjs`、`node --test scripts/docs/check-documentation.test.mjs` 和 `git diff --check`。

开发库的官网只发布明确登记的来源。修改手册时核对 `reachai-website/docs.config.js`，在官网目录执行 `npm run check`、`npm test`、`npm run build` 和 `npm run check:dist`，确认网页、搜索、Markdown 与 AI 索引一致。
