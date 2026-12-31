# 运维

安装、配域名、备份恢复、升级和常见问题的操作步骤见 [安装 ReachAI](admin/install.md) 和 [日常运维](admin/operations.md)；本页是更细的环境、验收和准入条件。

## 环境与数据库

先明确目标环境、制品、配置、数据库与数据归属。新装使用[专用空库或空模式](../sql/README.md#新环境)。已有库先按[升级步骤](admin/operations.md#升级)用目标版本检查，未经登记或使用旧版本链的库需另建新环境。变更前停写、备份并确认恢复路径，注意 DDL 隐式提交。完成后确认 `READY`，回读表、列、索引、种子与中文。

配置写在 `reachai.env`（本地源码开发模板见仓库根目录 [reachai.env.example](../reachai.env.example)，容器化生产部署模板见 [deploy/reachai.env.example](../deploy/reachai.env.example)）或同名环境变量。非 Kubernetes 环境首次在空库上启动时，会在 `REACHAI_HOME`（默认 `reachai.env` 旁边的 `.reachai`，否则 `~/.reachai`）生成 `secrets.properties`，使用同一套自动生成密钥的服务必须读同一个目录，并且要和数据库一起备份；Kubernetes 不会自动生成，必须从 Secret 注入。禁用正式环境不需要的本地登录与 bootstrap。内部签名、模型凭据、工作流凭据、存储身份和会话策略分别管理；不把开发专用值投入生产。

平台 AI 业务方法和 HTTP API 写入审核另需为 Control 配置 `REACHAI_PLATFORM_AI_APPROVAL_KEY_ID` 和 `REACHAI_PLATFORM_AI_APPROVAL_KEY_BASE64`；后者是安全生成的 32 字节密钥的 Base64，须通过密钥管理注入并妥善备份，不自动生成或写入仓库。多实例必须使用同一密钥与标识；更换或丢失密钥会使尚未消费的审批无法解密，须重新申请。未配置时写入审批不可用。连接与审批表已纳入数据库基线。上线后用真实账号核验审核、吊销、过期、来源或凭据漂移、并发消费及结果未知的查询。

## 部署顺序

1. 构建与验证对应制品，记录版本和配置；命令见[开发](development.md)。
2. 准备 MySQL 或 DM8 及按需开启的依赖（Milvus 用于知识库向量检索，Docling 用于文档解析，Redis 用于 Runtime 生产多实例会话状态，对象存储用于多实例知识库制品），核对所有服务指向同一应用库或模式。
3. 启动 Model、Knowledge、Capability、Runtime、Control，核对进程归属、端口、制品新鲜度与健康。
4. 发布前端，代理管理端 `/api/**`、受保护 `/ai/**` 和 `/model/**` 到 Control，不暴露内部服务。浏览器 Embed SDK 的 `sdk/embed-chat/versions/<摘要>/` 是按构建内容固定的资源，升级时先将新版本目录完整发布，再切换管理端；必须保留旧版本目录供已嵌入的业务页面使用，不要以删除目标多余文件的方式同步该目录。默认 Docker Compose 使用 `reachai-embed-versions` 卷保留各版本，升级和迁移时不要删除该卷；自建容器需把 `/var/lib/reachai/embed-versions` 接到持久存储。旧版固定路径继续提供兼容，但脚本与样式应一起升级；自建静态服务器应让固定路径和 `manifest.json` 每次重新验证缓存，只有版本目录可配置长期不可变缓存。
5. 用真实角色、业务系统和外部客户端执行验收，再决定具体能力是否开启。

```powershell
node scripts/dev/check-local-service-artifact-freshness.mjs
node scripts/dev/check-physical-service-smoke.mjs
```

## 业务验收

| 范围 | 必验条件 |
| --- | --- |
| 登录与权限 | Cookie 恢复、多标签页、欢迎门禁、CSRF、退出撤销、不可用恢复、无角色落地、项目隔离和只读按钮；接口仍拒绝越权 |
| SDK 与业务能力 | 项目签名、心跳、来源同步、接纳、只读试调用、写确认、UNKNOWN 原记录查询、变更后的拒绝与显式重发布 |
| Workflow / Agent | 当前修订、草稿调试、发布 pin、运行回查、暂停恢复、确认/拒绝/取消、无证据回答和真实模型链路 |
| Embed / 员工工具 | 白名单、用户/租户隔离、页面就绪、个人连接、写审批、真实业务操作人及同一 Trace |
| MCP / A2A | 实际协议客户端、固定发布、作用域拒绝、吊销、暂停、信任、取消与审计；不能只测管理接口 |
| 评测 | 同一目标版本、数据集版本、评分、发布门禁及 Trace；夹具与真实执行分别说明 |

### 业务回归与内嵌助手走查

使用 `python scripts/evaluation/business_eval.py --only 指标分析 --offline` 复查指标上报、视角召回、跨期计算、条件测算、来源隔离和员工 MCP 权限。用业务方没有提供给接入工具的新问题单独核对模型选取的指标、时间范围、实际数字与回答依据。

修改接入、授权、检索或分页逻辑后，使用 `python scripts/evaluation/business_eval.py --only 千级目录 --offline` 核对批量授权、用法增量上报、变更后的可见范围、多主题召回和跨轮查询。场景使用隔离数据。真实项目还需用员工原话核对接口排名、用法消歧和最终结果。

先在开发环境运行 `python scripts/evaluation/business_eval.py`。需要 Python 3.10+、JDK 17 和 Maven，使用服务测试的隔离数据。用 `--list` 查看[场景和断言](../scripts/evaluation/business-scenarios.json)，用 `--only 跨系统办理` 选择场景，用 `--offline` 限制 Maven 只读本地依赖缓存。脚本运行所在测试类，仅将本轮 Surefire XML 中唯一匹配的方法计入场景。缺失、跳过、重复、失败或 Maven 返回非零均不能通过。在 `output/business-eval/` 下查阅每轮的 `report.json`、`report.md` 和 `maven.log`。

浏览器检查需要 Node.js 20+、Playwright 和 Chromium。可以通过 `EVAL_BROWSER=chrome` 选择本机 Chrome。

- 离线检查先在管理端运行 `npm run build:sdk`，然后回到根目录运行 `node scripts/evaluation/check-embed-answers.mjs`。使用本地 SDK 和模拟响应做四轮库存核对。图表与表格各有一组正确结果和一组交换仓库数量的错误结果，后者必须判错。加一个输出目录参数可保存截图。
- 在授权的测试业务系统中运行 `node scripts/evaluation/assistant-eval.mjs`。用 `EVAL_BASE_URL`、`EVAL_USERNAME`、`EVAL_PASSWORD` 指定地址和账号。按[走查任务](evals/assistant-walkthrough-v1.json)逐项开新会话，**会调用真实模型**。默认跳过标记为 `write: true` 的任务，仅在允许写入的隔离环境使用 `--include-writes`。自定义套件要先核对问题、写入标记和实际授权。报告和截图可能包含业务数据，请妥善保管 `eval-reports/`。
- 脚本核对本轮完成的回答、必要内容和禁用词。数据固定时可为任务设置 `"expectResult":{"headers":["仓库","库存"],"rows":[["甲仓",7],["乙仓",0]],"total":7}`。按行比较唯一、完整的 A2UI 表格或图表，允许行换序，拒绝漏行、重复、筛选或分页。图表只核对可见的维度和数值列，其他字段需另查原表。文字规则不能证明数值正确或审批已创建，还要查原系统、调用参数、业务回执和 Trace。

开启 Java Starter 或 PHP SDK 的主动感知（`reachai.activity.enabled`）前，核对基线中的操作记录、采集设置和分析结果表，检查敏感查询参数脱敏与租户隔离。

`BUILD SUCCESS`、HTTP 200 和 health UP 不能单独证明以上业务结果。需要逐 token 输出的入口检查浏览器 Network 的实际增量，不只看 Content-Type。

## 专题准入

| 能力 | 开启前必须完成 |
| --- | --- |
| 标准 Skill | 真实外部包、范围权限、审核发布、Agent 精确绑定、下载摘要、撤销和缓存篡改；内置包同版本同字节 |
| 个人记忆 | canonical 与投影一致性、双用户隔离、分层分组、shadow 对照、负载、删除、跨域擦除与备份恢复；保留策略 / Legal Hold 生效 |
| Knowledge | MySQL / Milvus 联合验证、迟到写入回收、存储 IAM、版本删除、持久卷、重启与整机故障；准确物理身份，不扫描全桶 |
| 自动化 | 固定已发布目标、时区/DST、双实例租约、防重复触发、取消、恢复、有限重试及 RunOps 关联 |
| Managed Executor | 固定镜像、Kubernetes 资源、网络与凭据隔离、跨租户攻击、容量、Artifact 上限、超时、回收和事故恢复 |

仓库提供 `scripts/evaluation/check-agent-skill-production-readiness.mjs`、`scripts/memory/check-personal-memory-*-readiness.mjs` 与对应测试辅助核对；其输出仅证明实际检查范围。真实服务、用户身份和外部依赖仍需本环境验证。

## 智能体主引擎

主引擎由 Runtime 管理。默认使用 AgentScope。要让某个项目的 Agent 改用其他引擎，在各 Runtime 实例的外部 Spring 配置中增加 `eaf.agent.decision.profiles`。完整示例见 [Runtime 配置](../services/reachai-runtime-service/src/main/resources/application.yml)开头的注释。以下示例仅向项目 `demo` 的 `assistant` 授权。

```yaml
eaf:
  agent:
    decision:
      profiles:
        company-model:
          provider: platform-model
          label: Agent 已发布模型
          agents: [demo/assistant]
          options: {selection-tokens: 2048}
          limits: {max-requests: 8, timeout-ms: 90000, concurrency: 2}
```

方案 ID 可用 1–64 位英文字母、数字、点、下划线或连字符。`agents` 逐项填写「项目编码/Agent 标识」，区分大小写，不能使用通配符。只配置要启用的方案。未知提供方、重复授权、非法选项或无效的 CLI 安装会阻止 Runtime 启动。

### 选择和隔离提供方

| `provider` | 运行标识 | 准备工作和限制 |
| --- | --- | --- |
| `platform-model` | `PLATFORM_MODEL` | 使用 Agent 发布版本已授权的模型，由 Model 服务解析凭据。模型需返回决策 JSON 和输入、输出 Token。默认请求 `json_object`，只支持提示词约束时可设 `options.response-format=prompt`。 |
| `codex` | `CODEX_CLI` | `options.executable` 指向原生 `codex` 或 `codex.exe`，`options.home` 指向专用已登录目录。两项均用 Runtime 所在系统内的绝对路径。 |
| `claude-code` | `CLAUDE_CODE` | `options.executable` 指向原生 `claude` 或 `claude.exe` 的绝对路径。通过密钥管理为 Runtime 注入专用环境变量 `REACHAI_CLAUDE_API_KEY`。子进程仅将该模型密钥映射为 `ANTHROPIC_API_KEY`。 |

两种 CLI 均可用 `options.model` 固定模型，省略时使用各自的默认模型。使用专用低权限系统账号、隔离的运行目录和受控的模型服务出口，限制对子进程可见文件的访问。不要挂载个人工作目录、业务凭据或宿主机控制套接字。不要填脚本、命令行、额外参数或环境变量映射。Runtime 用标准输入传递问题、授权描述和必要摘要，子进程环境按允许清单重建。上线前确认这些内容允许交给所选模型处理。

- Codex 默认 `options.transport=app-server`。一个活跃阶段内复用临时会话，发送任务前校验工具隔离、只读沙箱和禁用沙箱网络。等待用户、结束或取消时关闭进程。默认严格检查专用目录中的配置项，遇到未知字段先核对安装版本和配置。确认字段兼容后可显式设置 `options.allow-unknown-config=true`，隔离握手仍须通过。
- Codex 的 `options.transport=exec` 每次决策启动一个临时进程，忽略用户配置和项目规则。该模式没有 app-server 握手，使用固定只读参数和事件校验，进程启动开销按决策次数累计。两种模式均禁止原生工具执行，Runtime 不会在 `exec` 和 `app-server` 之间自动切换。
- 同一 `exec` 进程在作答前可能报告断线重连，或从 WebSocket 转到 HTTPS。Runtime 在原超时内等待唯一的完整答复、用量回执和正常退出，不会因此重新派发业务操作。未知错误、工具事件或不完整回执仍会导致本次决策失败。
- Claude Code 每次决策以[非交互模式](https://code.claude.com/docs/en/cli-reference)启动一次，使用 `--bare`、空工具列表、全部工具拒绝规则、严格 MCP 配置和单轮上限，关闭会话持久化。使用临时配置目录，不继承个人登录。只有正常结束、无工具调用或权限拒绝、附带有效用量的单轮文本结果才会进入决策校验。

### 启用、核验与停用

1. 先在验证环境准备提供方。为所有 Runtime 副本部署相同的方案配置和 CLI 版本，重启 Runtime，检查启动日志和健康状态。容器内必须能访问配置的路径和模型网络。
2. 首次保存 Agent 后，在[对话与决策](developer/agent.md)的「智能体主引擎」选择方案，保存、调试并发布。草稿提交方案 ID `configJson.engineProfile`，Runtime 生成并校验 `engineBinding`。切换主引擎会清除单独指定的[交互式查询引擎](agent.md#交互式查询引擎)。对话请求不能指定可执行文件或提供方。
3. 用有权限和无权限的员工分别核验候选流程、补参、审批、拒绝、取消及失败回查。运行中心应显示所选运行标识，业务执行、身份和审批由 Runtime 复核。配置了流程策略时，检查同一条运行中的 `SOP_REVIEW` 轨迹。流程改进的调整建议只汇总授权范围内已完成或失败的 EMBED 样本，同一运行的相同流程版本、节点和动作只计一次。审批观察还可显示可核验的等待会话。修改流程前仍需人工审核。写入流程按[上线后核对写入](manager/evolution.md#上线后核对写入)核对审批会话和实际回执。使用获准的测试业务数据，按同一发起人和运行标识比对授权、固定版本、确认内容、实际派发参数和业务单号。分别验证批准后只执行一次、非指定人员不能批准、拒绝或超时无该步写入、后续拒绝保留前序回执、结果未明不自动重放。
4. 切换或停用前先核对待确认和待恢复的运行。常规升级可先用新 ID 增配方案，重新保存并发布相关 Agent，待旧版本不再需要原方案后，再撤销旧授权并重启 Runtime。切回默认引擎时选择 AgentScope、保存并发布。紧急撤权可直接移除授权并重启。已绑定方案缺失或配置指纹改变时，旧版本会被拒绝，需要重新核对并发布。失败后先按 Trace 查明已执行的步骤，避免重复写入。

需要完全停用原生 AgentScope 对话时，先核对所有在用智能体、自动化和待办都已绑定其他可用主引擎，再设置 `eaf.agent.agentscope.enabled=false` 并重启 Runtime。没有绑定其他引擎的智能体会返回 `AGENT_ENGINE_UNAVAILABLE`。该开关只控制对话适配器装配，构建产物仍包含 AgentScope 依赖。

### 并发、用量与排障

主引擎方案和[只读查询方案](agent.md#交互式查询引擎)共用每个 Runtime 实例的 `eaf.a2ui.planning.instance-concurrency` 和 `provider-concurrency.<provider>`。默认实例上限 16，平台模型 4，Codex 和 Claude Code 各 2。主引擎按方案独立限流和熔断，容量指标中的方案名带 `decision:` 前缀。默认 `limits` 为每个决策会话 8 次请求、100000 输入 Token、8000 输出 Token、单次 90000 毫秒、并发 2。Agent 本轮剩余时间也会限制调用。最后一次超额响应可能已经计费，平台会丢弃超额决策。

运行元数据 `plannerUsage` 记录请求数、输入输出、缓存输入、进程启动次数和延迟。`unreported` 大于零时已知用量是下限。缓存输入已包含在输入中，推理 Token 已包含在输出中。平台模型按已绑定实例写入模型用量明细，CLI 费用以对应服务商账单为准。AgentScope 下的智能复核和节点决策使用 Agent 已授权的模型。Workflow 节点也可能另行调用平台模型，核对时区分节点用量与主引擎回执。

遇到 `AGENT_ENGINE_UNAVAILABLE` 或 `AGENT_ENGINE_BINDING_CHANGED`，检查授权、各副本配置和已发布版本。`AGENT_ENGINE_BUSY`、`AGENT_ENGINE_CIRCUIT` 表示并发已满或暂时熔断。超时、隔离校验、回执缺失或格式错误时，检查模型服务、CLI 版本和运行记录。主引擎不会因这些错误改用另一个提供方。

## 自动化、评测与托管执行开关

Skill 脚本与 Workflow 轻量 Python 分别选择执行后端，启用 Compose 的 `sandbox` profile 不会自动切换已有代码节点。配置示例见 [部署模板](../deploy/reachai.env.example)。确认 Worker 实际执行成功，不能仅以健康检查通过作为验收。

[沙箱管理](admin/operations.md#在管理台管理沙箱)的策略与环境版本保存在 Runtime 的 `RUNTIME_SKILL_SANDBOX_ADMIN_DIR` 下，Compose 默认挂载到 `/app/data/runtime-skill-sandbox-admin`。按单实例运行，重启后保留配置，最近任务和排队状态只在本实例内存中。`sidecar` 模式默认使用预装全部 20 项内置组件的 `reachai-sandbox-full` 镜像（可通过 `REACHAI_SANDBOX_IMAGE_SUFFIX=-office` 切换轻量办公镜像，或用 `REACHAI_SANDBOX_IMAGE` 指定自定义镜像），额外 Sidecar 节点可通过 `REACHAI_SKILL_SANDBOX_WORKERS_JSON` 预置（例如 `{"office":{"url":"http://office-worker:18608","allowedRuntimes":"python"}}`）；`opensandbox` 模式对接 Alibaba OpenSandbox Lifecycle 与 `execd` 接口，自动预置全量/办公/基础镜像模板，并支持通过 `REACHAI_SKILL_SANDBOX_WORKERS_JSON` 与 `REACHAI_OPENSANDBOX_ALLOWED_IMAGE_PREFIXES` 治理企业多镜像按需拉起与回收。一个节点上的多个环境共用物理并发容量。OpenSandbox 控制面在线只表示服务可连接。Runtime 按模板和镜像引用缓存实测结果，有效期 15 分钟，重启后清空。发布前须检测，实际使用时缺少有效结果会重新探测。仓库标签可能被覆盖，建议使用带 SHA256 摘要的地址。

### 沙箱镜像离线导入

仅适用于 OpenSandbox。Control 默认关闭导入。准备一个 Control 可写、OpenSandbox 执行节点可拉取的内部镜像仓库。

- 在 Control 运行环境内安装 Skopeo，将 `REACHAI_SANDBOX_IMPORT_SKOPEO` 设为可执行文件的绝对路径，例如 `/usr/bin/skopeo`。容器部署时需在 Control 容器内提供该工具。
- OpenSandbox 使用内网自签名证书时，在 Runtime 设置 `REACHAI_OPENSANDBOX_CA_FILE` 为可读的 PEM 证书文件路径。配置后仅沙箱客户端使用该文件中的信任根，控制面与执行端的地址都要与证书匹配。更换证书后重启 Runtime。
- 将 `REACHAI_SANDBOX_IMPORT_REPOSITORY` 设为固定仓库路径，例如 `registry.example.com/team/sandbox`，不含协议、标签或摘要。将 `registry.example.com/team/` 加入 Runtime 的 `REACHAI_OPENSANDBOX_ALLOWED_IMAGE_PREFIXES`。为 Control 配置 Skopeo 的仓库凭据和证书，另为 OpenSandbox 配置拉取权限。
- 仅全局平台管理员可导入。每个 Control 实例同时处理一个单镜像归档，文件上限 4 GiB。预留临时磁盘空间，按需调整外层代理的请求体上限和超时。Skopeo 复制超时为 10 分钟。导入通过唯一标签写入仓库并返回目标摘要，平台不构建镜像，不需要 Docker 套接字。中断后先检查仓库，再决定是否重试。
- 镜像要支持 `tail`、POSIX Shell 和基本命令，提供可写的 `/workspace`。在[沙箱管理](admin/operations.md#在管理台管理沙箱)中检测。失败时检查拉取权限、平台架构和 execd 连通性。

Agent 自主编写代码和 Workflow 独立代码执行共用 [动态代码环境](../workers/sandbox-worker/README.md#独立代码执行)。该能力默认关闭。Worker 就绪且允许执行已审核的 Skill 脚本，不代表它可以执行动态代码。

### 执行器版本与托管任务

启用[托管审批独立计时](ai-coding.md#managed-executor)时，先让在途任务结束，再配套升级 Runtime 和 Worker 镜像。只更新 Codex 可执行文件无法替换 Worker。旧 Worker 或对接旧 Runtime 的新 Worker 仍会把审批等待计入执行时限。

等待期间仍占用沙箱和并发名额。按执行时限与累计等待上限之和核对集群限制，Kubernetes Job 的 `activeDeadlineSeconds` 在此基础上另加 300 秒，OpenSandbox 的生存时间另加 180 秒。预留时间不增加执行额度。

Control 和 Runtime 指向同一受保护的本机目录 `REACHAI_EXECUTOR_HOME`，仅适用于单 Runtime。运维在根目录维护 UTF-8 的 `releases.json`。每条记录包含 `provider`、`version`、`sha256`，示例中的摘要须替换为经独立核对的 Linux 可执行文件 SHA-256 小写十六进制值。

```json
[{"provider":"CODEX","version":"1.2.3","sha256":"<64 位小写十六进制摘要>"}]
```

支持 `CODEX`、`OPENCODE`、`DEEPSEEK_HARNESS` 和 `ANTIGRAVITY` 的独立单文件版本。将不超过 512 MiB 的文件放到 `inbox/<sha256>`，或使用[管理台离线导入](admin/operations.md#独立升级执行器)。检查更新只刷新清单。Control 需要收件目录写权限，可信清单由运维管理。保留要回滚的版本和对应文件。检测使用临时禁网沙箱和固定到摘要的镜像，依赖 POSIX Shell、sha256sum 和可执行的临时目录。安装、启用和停用都不会重建镜像。

独立版本调度仅供 `REACHAI_MANAGED_EXECUTOR_SANDBOX_BACKEND=opensandbox`。使用默认 OpenSandbox Worker，并把审核过的完整镜像引用（含摘要）加入 `REACHAI_MANAGED_EXECUTOR_APPROVED_IMAGES`。镜像需预装 Node.js 20、Git、CA 证书及编译好的 [Worker](../workers/managed-executor-worker/README.md)，入口文件为 `/app/dist/src/remote-cli.js`。普通 Python 或 Node 镜像仅用于版本测试。Runtime 在任务入队时锁定版本，启动时复查文件和环境。停用、移除可信清单条目或变更环境会阻止旧任务使用失效的版本。

仅为已授权项目配置 `REACHAI_MANAGED_EXECUTOR_ALLOWED_PROJECTS`、规格、允许的执行器、非零并发、产物存储、固定提交的 HTTPS 仓库和验收命令。此后端不注入私有仓库凭据。使用 `REACHAI_MANAGED_EXECUTOR_RUNTIME_BASE_URL` 和 `REACHAI_MANAGED_EXECUTOR_MODEL_RELAY_BASE_URL` 配置 HTTPS 地址，并在 `REACHAI_MANAGED_EXECUTOR_EGRESS` 逐一列出仓库、Runtime 和模型代理的主机名（逗号分隔）。须由沙箱网关支持对应出站策略。禁网环境只做离线检测，保持托管调度关闭。个人登录态不进入共享镜像。

Agent 委派的 `managedExecutor.executorProvider` 缺省为 `CODEX`。试验 OpenCode 时须在 Runtime 显式配置 `REACHAI_MANAGED_EXECUTOR_ALLOWED_PROVIDERS=CODEX,OPENCODE`，并在 Agent 版本中选择 `OPENCODE`，再发布。版本选择不替代项目、资源规格或全局开关。切换托管后端前先停止新任务并确认旧后端无在途任务和待回收资源，详见[支持范围](status.md)。

Runtime 的 `REACHAI_AUTOMATION_ENABLED`、`REACHAI_EVAL_WORKER_ENABLED`、`REACHAI_MANAGED_EXECUTOR_ENABLED` 与 `REACHAI_MANAGED_EXECUTOR_AUTO_ROUTE_ENABLED` 各自控制能力，默认值与其他上限以服务 `application.yml` 为准。开启自动路由前，使用[手动委派用例](evals/managed-executor-explicit-routing-v1.json)和[智能委派用例](evals/managed-executor-auto-route-shadow-v1.json)分别对相应配置做影子评测。真实智能委派需要同时启用托管执行器、平台自动路由和已发布版本的智能委派。只关闭自动路由会退回手动模式，关闭托管执行器会停用两种方式。

可复用评测数据位于 [evals/](evals/)。Managed Executor 影子评测不得产生真实执行、Job、审批或 Artifact；正例召回、误路由和调用次数按待开放场景设置明确门禁。

### 在个人开发机验证 Codex 托管审批

仅限由本人管理的单用户开发机。桌面进程沿用本机 Codex 身份，宿主机没有容器隔离。不要在共享 Runtime、多租户环境或处理不可信仓库时使用。正式部署使用隔离执行环境。启用前确认当前库没有其他待调度任务。

1. 构建 [Worker](../workers/managed-executor-worker/README.md)，准备仅本人可写的任务根目录。设置 `REACHAI_MANAGED_DESKTOP_ROOT`、`REACHAI_MANAGED_DESKTOP_NODE`、`REACHAI_MANAGED_DESKTOP_WORKER`、`REACHAI_MANAGED_DESKTOP_CODEX`、`REACHAI_MANAGED_DESKTOP_HOME`，依次指向任务根目录、Node 可执行文件、编译后的 `dist/src/desktop-worker.js`、可信 Codex 程序和已登录的 Codex 配置目录。全部使用绝对路径，程序与配置放在任务根目录外。
2. 在 Runtime 设置 `REACHAI_MANAGED_EXECUTOR_ENABLED=true`、`REACHAI_MANAGED_EXECUTOR_SANDBOX_BACKEND=desktop`、`REACHAI_MANAGED_EXECUTOR_AUTO_ROUTE_ENABLED=false`、`REACHAI_MANAGED_EXECUTOR_MAX_CLUSTER_CONCURRENCY=1`。将同前缀的 `ALLOWED_PROJECTS` 限于测试项目，`ALLOWED_PROVIDERS=CODEX`、`ALLOWED_PROFILES=ANALYZE_READONLY`，设置 `ARTIFACT_STORE_TYPE=local` 和独立的 `ARTIFACT_LOCAL_ROOT`。重启 Runtime 并检查健康状态。
3. 创建默认租户的只读托管任务。按 Worker 说明准备对应工作区和授权文件，再由同一用户手动启动任务。使用默认验收配置，留空模型引用。对话审批沿用[平台 AI 接入](ai-coding.md)的独立配对和本人确认，也可回原任务审批。记录执行编号并核对审批后的事件和产物。
4. 本机 Runtime 退出时会关闭所管理的 Worker。重启前请检查是否有待审批的任务，等待任务结束或主动取消。租约丢失后，原执行会超时，不能靠补批恢复。核对原执行和产物后按需创建新任务，重新准备独立工作区。
5. 停用时关闭执行器开关、将后端恢复为 `disabled` 并重启 Runtime。工作区由本机操作者管理，服务不会删除目录。托管调度与审批卡片来源分别配置，停用临时宿主时一并移除其可信来源并撤销临时连接。

#### 用本机 Codex 验证卡片

如果客户端尚未内嵌 MCP Apps，可用本机联验脚本验证真实资源和任务。此脚本使用独立窗口，只通过 Codex app-server 读取指定任务。原生聊天窗口的渲染能力需在目标客户端另行验证。

- 本机 Control 使用 `127.0.0.1:18603`，管理端使用 `http://localhost:5200`。仅在个人开发环境设置 `REACHAI_PLATFORM_AI_REVIEW_UI_BASE_URL=http://localhost:5200` 和 `REACHAI_PLATFORM_AI_REVIEW_TRUSTED_ORIGINS=http://127.0.0.1:18788` 后重启 Control。后一个地址专供隔离卡片，不能给父窗口或其他开发服务器使用。
- 由任务发起人通过安全方式向联验进程提供 `REACHAI_PLATFORM_AI_TOKEN`。不要把令牌写入命令、项目文件或对话。在仓库根目录执行 `node scripts/evaluation/serve-codex-managed-review.mjs <taskId>`，使用真实编号替换占位符。无需连接的离线检查使用 `--self-test` 替代任务编号。
- 在本机打开 `http://127.0.0.1:18787/`，核对任务及连接编号，按卡片提示由本人配对、核对命令并决定。回读原任务的执行编号、状态、命令退出码和产物。宿主上限为一小时，可以提前按 Ctrl+C 退出。退出宿主不会批准或取消任务，也不会延长审批截止时间。

## 办公文件存储与验证

[办公脚本](agent.md#办公文件)使用 Runtime 管理的文件副本。按 `deploy/reachai.env.example` 开启 sandbox profile、sidecar 和共享密钥，选择 `REACHAI_SANDBOX_IMAGE_SUFFIX=-office`，将 `REACHAI_OFFICE_WORKSPACE_ROOT` 指向 Runtime 可写的专用持久目录。留空关闭文件存储。镜像构建目标为 `sandbox-office`，依赖见 `workers/sandbox-worker/office-requirements.txt`。默认的 `REACHAI_OFFICE_STORAGE=local` 仅适用于单实例 Runtime。目录内含原文件数据，应限制访问并按业务要求配置卷加密。不要让多个进程共享该目录。

多实例使用 `REACHAI_OFFICE_STORAGE=s3`，此时不使用本地目录。为各副本配置同一专用桶和 `REACHAI_OFFICE_S3_ENDPOINT`、`REACHAI_OFFICE_S3_BUCKET`、`REACHAI_OFFICE_S3_REGION`。仅向 Runtime 注入 `REACHAI_OFFICE_S3_ACCESS_KEY` 和 `REACHAI_OFFICE_S3_SECRET_KEY`，Compose 可从启动进程的环境传入，避免写进共享环境文件。服务端必须支持单次 PUT 的 `If-None-Match: *` 与 `If-Match` 条件写入。对 `reachai-office/v1/` 配置加密和一天过期规则，启用版本控制的桶还需清理非当前版本。应用按文件过期时间过滤，桶的物理删除按对象最近写入时间和存储端调度执行。切换后端不会搬迁旧文件。

可用 `node scripts/dev/check-office-image.mjs` 构建并验证临时镜像。验证已发布助手时，仅使用独立测试环境，提供以 `/api/embed` 结尾的 `REACHAI_OFFICE_ACCEPT_URL`、助手 ID `REACHAI_OFFICE_ACCEPT_AGENT`、短期 Embed Token `REACHAI_OFFICE_ACCEPT_TOKEN` 及其签发时的页面实例 ID `REACHAI_OFFICE_ACCEPT_PAGE_INSTANCE`。测试令牌的页面标识为 `office-acceptance`，路由为 `/office-acceptance`。本机 Python 需要安装 openpyxl。设置 `REACHAI_OFFICE_ACCEPT_CONFIRM=yes` 后运行 `node scripts/dev/check-office-published-agent.mjs`。脚本会新建会话、上传合成数据、触发两轮模型调用，校验汇总金额、图表、Word 附录、旧版本和幻灯片。脚本删除下载到本机的临时文件，测试站保留会话与执行记录。

## 故障与恢复

- 先停止新增高风险执行或关闭相应开关，再定位失败对象；不批量删表或清理无法证明归属的资源。
- 自动化 occurrence、交互恢复和审批执行按幂等身份找回，不能靠重发写操作查询结果。
- 保留已发布版本和不可变审计，回滚显式切换可用版本；数据库与外部副作用单独处理。
- 回收器持续保存未知外部写入、精确对象/向量身份和重试进度；存储迁移不使旧回收记录失效。
- Artifact 与公共错误按安全摘要展示，避免日志、事件或备份泄漏凭据与业务内容。

本页是操作与验收条件，不记录某次部署结果；当前支持与未开放范围见[当前边界](status.md)。
