# ReachAI Sandbox Worker

独立、无状态、零特权的轻量代码与 Skill 脚本执行沙箱服务（默认预构建全量镜像 `reachai-sandbox-full`，另提供办公子集 `reachai-sandbox-office` 与基础版 `reachai-sandbox`）。

- **默认全量镜像（`sandbox-full`，`profile=full`）**：开箱预装 [内置目录](src/catalog.mjs) 中的全部 20 项白名单组件（Python 3、Node.js、POSIX Shell、8 个办公与数据科学 Python 库、4 个常用 Node.js 库，以及 LibreOffice、Chromium、FFmpeg、Tesseract OCR 与 Noto CJK 中文字体），Compose 与 Kubernetes 部署默认使用该镜像。
- **轻量变体（`sandbox-office` / `sandbox`）**：仅需办公文档套件时可在 `reachai.env` 设置 `REACHAI_SANDBOX_IMAGE_SUFFIX=-office`；仅需纯净语言运行时可设为空后缀或通过 `REACHAI_SANDBOX_IMAGE` 指定任意自定义镜像标签。工作区协议可由 `POST /v1/skills/execute` 和 `POST /v1/code/execute` 使用，配置和限制见[办公文件](../../docs/agent.md#办公文件)。镜像的 `/healthz` 通过 `profile` 标明 `base`、`office` 或 `full`。从本目录运行 `docker build --target sandbox-full -t reachai-sandbox-full:dev .`（或 `--target sandbox-office`）可单独构建。

本地安装 `office-requirements.txt` 中的依赖并确保 Node 和 Python 可用后，在仓库根目录设置环境变量 `REACHAI_OFFICE_TEST=1`，运行 `mvn -pl :reachai-runtime-service -am -Dtest=OfflineOfficeFlowTest -Dsurefire.failIfNoSpecifiedTests=false test`。测试启动临时 Worker 并回读产物。

机器上有多套 Python 时，可在启动 Worker 前将 `REACHAI_SANDBOX_PYTHON_BIN` 设为装有依赖的 Python 解释器绝对路径。Office 测试会把通过依赖检查的解释器传给临时 Worker。Worker 运行 Skill 脚本时使用启动时探测到的解释器，子进程的 `PATH` 仍保持隔离。

## 职责与边界

- 为 `reachai-runtime-service` 提供已通过 `SANDBOX_REVIEWED` 审批的 **Agent Skill 脚本**（Python 3、Node.js、POSIX Shell）与 **Workflow `CODE` 节点**（`/v1/code/python`）隔离执行。
- **不连接数据库**、**不持有平台内部密钥或模型凭据**、默认部署于禁外网（`internal` / `default-deny-egress`）隔离网络。
- 所有执行请求默认强制校验精确正文 HMAC-SHA256 签名（`REACHAI_SANDBOX_V1`）、±300s 时间窗与防重放 Nonce；未配置 `REACHAI_SANDBOX_SECRET` 且未显式允许免鉴权时默认以 `HTTP 503` 安全拒绝（Fail-closed）。
- Skill 包按 `packageSha256` 内容寻址只读缓存；每次运行复制到独立的临时工作目录执行，结束后无条件递归销毁临时目录与子进程组。

## 本地验证

```bash
node --test
```

## 用管理台的组件清单构建镜像

在 **平台资源 → 沙箱管理 → 运行环境** 下载所需的组件清单。另存为 `manifest.json`，在仓库根目录运行以下命令。请使用未占用的输出文件名和新的镜像标签。

```bash
node workers/sandbox-worker/src/build-image.mjs --input manifest.json --output Dockerfile.sandbox-custom
docker build -f Dockerfile.sandbox-custom --target sandbox-custom -t reachai-sandbox:custom-v1 workers/sandbox-worker
```

第一步只在本地生成 Dockerfile。生成器接受 `reachai.sandbox.v1` 和[内置目录](src/catalog.mjs)中的组件 ID。默认保留 Office 依赖；希望从基础版按清单添加时，给生成命令加 `--no-office`。构建需要能获取基础镜像和相关软件包的构建环境，运行中的 Worker 无需联网。

核对新镜像后，在 `reachai.env` 中设置 `REACHAI_SANDBOX_IMAGE=<新镜像标签>`（或在 OpenSandbox 模式下为对应环境绑定新镜像标签）。若多个环境共用同一 Sidecar Worker，先检查清单是否包含其他环境需要的组件。保留旧标签以便恢复。在管理台执行 **运行自检**，确认实际加载的组件和版本后再发布环境配置。

管理台通过 Runtime 签名访问 `POST /v1/admin/inspect`。普通查询短时缓存组件检测结果，`{"check":true}` 要求重新检查。即使本地开发允许免签执行，管理查询仍需密钥。`/healthz` 仅作存活探测。


## 独立代码执行

`POST /v1/code/execute` 接受 Runtime 签名的 Python 或 Node.js 程序、标准输入和可选文件工作区。程序上限 64 KiB，输入上限 256 KiB，执行时长、输出和并发受 Worker 配置约束。此接口与已审核脚本缓存、受限 Python 节点分开，不能传入启动命令、挂载目录、环境变量或包地址。

1. 使用非 root Linux Worker，设置进程数、CPU、内存及临时空间上限，保留只读根目录和禁外网策略。运行环境需提供 `/usr/bin/bwrap`、`/usr/bin/prlimit`，并允许非特权用户命名空间。容器宿主或运行时策略可能不允许创建命名空间。
2. 仅在满足以上条件的专用节点设置 `REACHAI_SANDBOX_DYNAMIC_CODE=true`，重启该 Worker。启动时用实际隔离参数探测。若自检的 `dynamicCode` 为 false，请检查部署环境。不要授予特权模式或关闭隔离策略来通过探测。
3. 在该节点以 Worker 同一用户执行 `node --test test/sandbox-worker.test.mjs`，核对独立 Python 和 Node 测试确实运行且输出 42。测试跳过表示该环境尚未验证。随后在平台调试有相应授权的助手或流程，检查执行结果和释放记录。

每次调用使用独立命名空间、临时目录和受限进程。只传入已选文件和本次工作区，输出沿用文件类型、数量、大小和摘要校验。关闭、探测失败或旧版 Worker 都不会直接在宿主执行程序。
