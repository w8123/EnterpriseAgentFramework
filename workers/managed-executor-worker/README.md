# Managed Executor Worker

Worker 在受限 Workspace 中驱动 Codex app-server，或显式试用 OpenCode JSON 事件流，向 Runtime 报告状态、事件与 Artifact；Runtime 拥有租约、审批、取消和执行事实，Control 拥有产品任务与权限。OpenCode 必须在同一会话的最后一步返回非空文本和明确的结束事件，进程退出码 0 不代表任务完成。

在托管 Codex 任务中，Worker 收到 Runtime 对 `APPROVAL_REQUESTED` 的确认后，按[审批时限](../../docs/ai-coding.md#managed-executor)等待决定。等待期间保留原进程，通过心跳续租并继续检查取消命令。Runtime 确认对应的 `APPROVAL_RESOLVED` 后，Worker 才向原请求返回决定。租约丢失时终止执行，无法通过补批恢复。

在专用 Linux 测试机预先构建本目录的 Worker 镜像，在仓库根目录设置 `REACHAI_DOCKER_TEST_IMAGE` 为本地镜像名，运行 `mvn -pl :reachai-runtime-service -am -Dtest=DockerManagedSandboxProvisionerTest -Dsurefire.failIfNoSpecifiedTests=false test`。该可选测试使用本机 Docker Engine 创建无网络临时容器，验证只读根目录下匿名卷初始化、非 root 读取及容器删除，不连接 Git、Runtime 或模型。未设置镜像名时跳过。

## 个人开发机的调度入口

按[本地调度说明](../../docs/operations.md#在个人开发机验证-codex-托管审批)配置单用户 Runtime。在本目录用 `npm ci` 和 `npm run build` 构建。由本机操作者逐个准备任务，禁止由工具、模型或远端请求指定本机目录和启动程序。

- 在任务根目录下创建与任务编号同名的目录。子目录 `workspace` 使用独立、干净的 Git 仓库，无符号链接、子模块、未跟踪或忽略文件、工作区配置 `.codex` 和外部 Git 钩子。请先核对仓库内容和任务目标。
- 在 `workspace` 旁放入 UTF-8 的 `binding.json`。字段为 `taskId`、`ownerUserId`（平台用户编号字符串）、`projectCode`（大写）、`objectiveSha256`（原任务目标 UTF-8 字节的十六进制小写 SHA-256）、`sourceRevision`（`git rev-parse HEAD` 完整值）。不要将连接令牌、配对码或平台配置写入工作区。
- Runtime 校验任务绑定并独占创建 `dispatched`，通过标准输入向 Worker 交付执行凭据。Worker 仅连接本机 Runtime，校验提交和领取的任务目标，再进入 Codex。保留同目录的 `state` 与 `output` 用于核对结果。一次授权只能派发一次，故障后先核对原任务状态，避免重复执行。

## 独立版本与本地单次任务

OpenSandbox 使用预装本 Worker 的受信任镜像。Runtime 把已核对摘要的 Linux 可执行文件暂存到单次任务的容器，并提供 `REACHAI_EXECUTOR_BINARY`。Codex 生成独立的无个人凭据配置，默认模型为 `reachai-codex`。OpenCode 使用配置的模型代理。参见[部署要求](../../docs/operations.md#执行器版本与托管任务)。

本地运行 DeepSeek Harness 或 Antigravity CLI 时，先在受限、可丢弃的 Git 工作区审查任务和验收命令。运行 `npm run build`，给当前进程指定 `REACHAI_EXECUTOR_BINARY` 绝对路径，再运行 `node dist/src/cli.js --job <任务文件绝对路径>`。配置遵循 `reachai.managed-executor.job.v1`，`executorProvider` 为 `DEEPSEEK_HARNESS` 或 `ANTIGRAVITY`，`sandboxProfile` 使用 `ANALYZE_READONLY`。工作区外的独立目录存放目标文件和结果。通过 `REACHAI_HARNESS_HOME` 显式指定已登录的个人配置目录，DeepSeek 可从本地环境读取 `REACHAI_DSH_API_KEY`。不要把个人凭据写入任务配置或镜像。

反重力 CLI 以计划模式执行，DeepSeek Harness 使用 headless 模式。Worker 会核对 Git 差异，发现改动将任务判为失败。文件系统写入限制和网络隔离由本地运行环境提供。共享调度不接收这两个本地执行器。

本模块的启动、接口和依赖以本目录代码与部署配置为准。Worker 不持有平台主密钥、数据库凭据或集群管理权限，不接受不受范围约束的文件、网络或命令能力。

控制面与任务关系见 [AI Coding](../../docs/ai-coding.md)，隔离要求见[安全](../../docs/security.md)，镜像、集群、容量、攻击与恢复验收见[运维](../../docs/operations.md)。
