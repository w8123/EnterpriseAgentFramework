# 运维

安装、配域名、备份恢复、升级和常见问题的操作步骤见 [安装 ReachAI](admin/install.md) 和 [日常运维](admin/operations.md)；本页是更细的环境、验收和准入条件。

## 环境与数据库

先明确目标环境、制品、配置、数据库与数据归属。新库可以执行 [sql/initV2.sql](../sql/initV2.sql)，也可以让服务首次启动时自动建表（连接到空库时按内置的 initV2.sql 初始化，`REACHAI_BOOTSTRAP_SCHEMA_INIT=false` 关闭）；已有库按 [SQL 说明](../sql/README.md)选择适用升级；不在已有库重跑初始化。结构变更需核对备份、DDL 隐式提交和恢复路径，执行后回读表、列、索引、种子与中文。

配置写在 `reachai.env`（本地源码开发模板见仓库根目录 [reachai.env.example](../reachai.env.example)，容器化生产部署模板见 [deploy/reachai.env.example](../deploy/reachai.env.example)）或同名环境变量。非 Kubernetes 环境首次在空库上启动时，会在 `REACHAI_HOME`（默认 `reachai.env` 旁边的 `.reachai`，否则 `~/.reachai`）生成 `secrets.properties`，使用同一套自动生成密钥的服务必须读同一个目录，并且要和数据库一起备份；Kubernetes 不会自动生成，必须从 Secret 注入。禁用正式环境不需要的本地登录与 bootstrap。内部签名、模型凭据、工作流凭据、存储身份和会话策略分别管理；不把开发专用值投入生产。

平台 AI 业务方法和 HTTP API 写入审核另需为 Control 配置 `REACHAI_PLATFORM_AI_APPROVAL_KEY_ID` 和 `REACHAI_PLATFORM_AI_APPROVAL_KEY_BASE64`；后者是安全生成的 32 字节密钥的 Base64，须通过密钥管理注入并妥善备份，不自动生成或写入仓库。多实例必须使用同一密钥与标识；更换或丢失密钥会使尚未消费的审批无法解密，须重新申请。未配置时写入审批不可用。已有库先按 SQL 说明准备连接与审批表；上线后用真实账号核验审核、吊销、过期、来源或凭据漂移、并发消费及结果未知的查询。

## 部署顺序

1. 构建与验证对应制品，记录版本和配置；命令见[开发](development.md)。
2. 准备 MySQL 及按需开启的依赖（Milvus 用于知识库向量检索，Docling 用于文档解析，Redis 用于 Runtime 生产多实例会话状态，对象存储用于多实例知识库制品），完成本环境适用升级。
3. 启动 Model、Knowledge、Capability、Runtime、Control，核对进程归属、端口、制品新鲜度与健康。
4. 发布前端，代理管理端 `/api/**`、受保护 `/ai/**` 和 `/model/**` 到 Control，不暴露内部服务。浏览器 Embed SDK 的 `sdk/embed-chat/versions/<摘要>/` 是按构建内容固定的资源，升级时先将新版本目录完整发布，再切换管理端；必须保留旧版本目录供已嵌入的业务页面使用，不要以删除目标多余文件的方式同步该目录。默认 Docker Compose 使用 `reachai-embed-versions` 卷保留各版本，升级和迁移时不要删除该卷；自建容器需把 `/var/lib/reachai/embed-versions` 接到持久存储。旧版固定路径继续提供兼容，但脚本与样式应一起升级；自建静态服务器应让固定路径和 `manifest.json` 每次重新验证缓存，只有版本目录可配置长期不可变缓存。
5. 用真实角色、业务系统和外部客户端执行验收，再决定具体能力是否开启。

```powershell
node scripts/check-local-service-artifact-freshness.mjs
node scripts/check-physical-service-smoke.mjs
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

内嵌助手有一套可重复执行的走查评测：`node scripts/assistant-eval.mjs` 会登录业务系统，在各业务页面向助手提出 [assistant-walkthrough-v1.json](evals/assistant-walkthrough-v1.json) 里的问题，按预期词和禁用词判定回答，并记录每个任务的耗时，报告写到 `eval-reports/`。地址和账号用 `EVAL_BASE_URL`、`EVAL_USERNAME`、`EVAL_PASSWORD` 指定。每个任务都会真实调用模型；发版后跑一次并和上一次报告对比通过率与耗时，token 用量在「AI 使用情况 → 费用 → 推理与流程」查看。

开启 Java Starter 或 PHP SDK 的主动感知（`reachai.activity.enabled`）前需执行 [upgrade-20261109-activity-perception.sql](../sql/upgrade-20261109-activity-perception.sql) 与 [upgrade-20261206-audit-hardening.sql](../sql/upgrade-20261206-audit-hardening.sql)，核对敏感查询参数脱敏与租户隔离。

`BUILD SUCCESS`、HTTP 200 和 health UP 不能单独证明以上业务结果。需要逐 token 输出的入口检查浏览器 Network 的实际增量，不只看 Content-Type。

## 专题准入

| 能力 | 开启前必须完成 |
| --- | --- |
| 标准 Skill | 真实外部包、范围权限、审核发布、Agent 精确绑定、下载摘要、撤销和缓存篡改；内置包同版本同字节 |
| 个人记忆 | canonical 与投影一致性、双用户隔离、分层分组、shadow 对照、负载、删除、跨域擦除与备份恢复；保留策略 / Legal Hold 生效 |
| Knowledge | MySQL / Milvus 联合验证、迟到写入回收、存储 IAM、版本删除、持久卷、重启与整机故障；准确物理身份，不扫描全桶 |
| 自动化 | 固定已发布目标、时区/DST、双实例租约、防重复触发、取消、恢复、有限重试及 RunOps 关联 |
| Managed Executor | 固定镜像、Kubernetes 资源、网络与凭据隔离、跨租户攻击、容量、Artifact 上限、超时、回收和事故恢复 |

仓库提供 `scripts/check-agent-skill-production-readiness.mjs`、`check-personal-memory-*-readiness.mjs` 与对应测试辅助核对；其输出仅证明实际检查范围。真实服务、用户身份和外部依赖仍需本环境验证。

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

Agent 自主编写代码和 Workflow 独立代码执行共用 [动态代码环境](../sandbox-worker/README.md#独立代码执行)。该能力默认关闭。Worker 就绪且允许执行已审核的 Skill 脚本，不代表它可以执行动态代码。

### 执行器版本与托管任务

Control 和 Runtime 指向同一受保护的本机目录 `REACHAI_EXECUTOR_HOME`，仅适用于单 Runtime。运维在根目录维护 UTF-8 的 `releases.json`。每条记录包含 `provider`、`version`、`sha256`，示例中的摘要须替换为经独立核对的 Linux 可执行文件 SHA-256 小写十六进制值。

```json
[{"provider":"CODEX","version":"1.2.3","sha256":"<64 位小写十六进制摘要>"}]
```

支持 `CODEX`、`OPENCODE`、`DEEPSEEK_HARNESS` 和 `ANTIGRAVITY` 的独立单文件版本。将不超过 512 MiB 的文件放到 `inbox/<sha256>`，或使用[管理台离线导入](admin/operations.md#独立升级执行器)。检查更新只刷新清单。Control 需要收件目录写权限，可信清单由运维管理。保留要回滚的版本和对应文件。检测使用临时禁网沙箱和固定到摘要的镜像，依赖 POSIX Shell、sha256sum 和可执行的临时目录。安装、启用和停用都不会重建镜像。

独立版本调度仅供 `REACHAI_MANAGED_EXECUTOR_SANDBOX_BACKEND=opensandbox`。使用默认 OpenSandbox Worker，并把审核过的完整镜像引用（含摘要）加入 `REACHAI_MANAGED_EXECUTOR_APPROVED_IMAGES`。镜像需预装 Node.js 20、Git、CA 证书及编译好的 [Worker](../managed-executor-worker/README.md)，入口文件为 `/app/dist/src/remote-cli.js`。普通 Python 或 Node 镜像仅用于版本测试。Runtime 在任务入队时锁定版本，启动时复查文件和环境。停用、移除可信清单条目或变更环境会阻止旧任务使用失效的版本。

仅为已授权项目配置 `REACHAI_MANAGED_EXECUTOR_ALLOWED_PROJECTS`、规格、允许的执行器、非零并发、产物存储、固定提交的 HTTPS 仓库和验收命令。此后端不注入私有仓库凭据。使用 `REACHAI_MANAGED_EXECUTOR_RUNTIME_BASE_URL` 和 `REACHAI_MANAGED_EXECUTOR_MODEL_RELAY_BASE_URL` 配置 HTTPS 地址，并在 `REACHAI_MANAGED_EXECUTOR_EGRESS` 逐一列出仓库、Runtime 和模型代理的主机名（逗号分隔）。须由沙箱网关支持对应出站策略。禁网环境只做离线检测，保持托管调度关闭。个人登录态不进入共享镜像。

Agent 委派的 `managedExecutor.executorProvider` 缺省为 `CODEX`。试验 OpenCode 时须在 Runtime 显式配置 `REACHAI_MANAGED_EXECUTOR_ALLOWED_PROVIDERS=CODEX,OPENCODE`，并在 Agent 版本中选择 `OPENCODE`，再发布。版本选择不替代项目、资源规格或全局开关。切换托管后端前先停止新任务并确认旧后端无在途任务和待回收资源，详见[支持范围](status.md)。

Runtime 的 `REACHAI_AUTOMATION_ENABLED`、`REACHAI_EVAL_WORKER_ENABLED`、`REACHAI_MANAGED_EXECUTOR_ENABLED` 与 `REACHAI_MANAGED_EXECUTOR_AUTO_ROUTE_ENABLED` 各自控制能力，默认值与其他上限以服务 `application.yml` 为准。开启自动路由前，使用[手动委派用例](evals/managed-executor-explicit-routing-v1.json)和[智能委派用例](evals/managed-executor-auto-route-shadow-v1.json)分别对相应配置做影子评测。真实智能委派需要同时启用托管执行器、平台自动路由和已发布版本的智能委派。只关闭自动路由会退回手动模式，关闭托管执行器会停用两种方式。

可复用评测数据位于 [evals/](evals/)。Managed Executor 影子评测不得产生真实执行、Job、审批或 Artifact；正例召回、误路由和调用次数按待开放场景设置明确门禁。

## 办公文件存储与验证

[办公脚本](agent.md#办公文件)使用 Runtime 管理的文件副本。按 `deploy/reachai.env.example` 开启 sandbox profile、sidecar 和共享密钥，选择 `REACHAI_SANDBOX_IMAGE_SUFFIX=-office`，将 `REACHAI_OFFICE_WORKSPACE_ROOT` 指向 Runtime 可写的专用持久目录。留空关闭文件存储。镜像构建目标为 `sandbox-office`，依赖见 `sandbox-worker/office-requirements.txt`。默认的 `REACHAI_OFFICE_STORAGE=local` 仅适用于单实例 Runtime。目录内含原文件数据，应限制访问并按业务要求配置卷加密。不要让多个进程共享该目录。

多实例使用 `REACHAI_OFFICE_STORAGE=s3`，此时不使用本地目录。为各副本配置同一专用桶和 `REACHAI_OFFICE_S3_ENDPOINT`、`REACHAI_OFFICE_S3_BUCKET`、`REACHAI_OFFICE_S3_REGION`。仅向 Runtime 注入 `REACHAI_OFFICE_S3_ACCESS_KEY` 和 `REACHAI_OFFICE_S3_SECRET_KEY`，Compose 可从启动进程的环境传入，避免写进共享环境文件。服务端必须支持单次 PUT 的 `If-None-Match: *` 与 `If-Match` 条件写入。对 `reachai-office/v1/` 配置加密和一天过期规则，启用版本控制的桶还需清理非当前版本。应用按文件过期时间过滤，桶的物理删除按对象最近写入时间和存储端调度执行。切换后端不会搬迁旧文件。

可用 `node scripts/check-office-image.mjs` 构建并验证临时镜像。验证已发布助手时，仅使用独立测试环境，提供以 `/api/embed` 结尾的 `REACHAI_OFFICE_ACCEPT_URL`、助手 ID `REACHAI_OFFICE_ACCEPT_AGENT`、短期 Embed Token `REACHAI_OFFICE_ACCEPT_TOKEN` 及其签发时的页面实例 ID `REACHAI_OFFICE_ACCEPT_PAGE_INSTANCE`。测试令牌的页面标识为 `office-acceptance`，路由为 `/office-acceptance`。本机 Python 需要安装 openpyxl。设置 `REACHAI_OFFICE_ACCEPT_CONFIRM=yes` 后运行 `node scripts/check-office-published-agent.mjs`。脚本会新建会话、上传合成数据、触发两轮模型调用，校验汇总金额、图表、Word 附录、旧版本和幻灯片。脚本删除下载到本机的临时文件，测试站保留会话与执行记录。

## 故障与恢复

- 先停止新增高风险执行或关闭相应开关，再定位失败对象；不批量删表或清理无法证明归属的资源。
- 自动化 occurrence、交互恢复和审批执行按幂等身份找回，不能靠重发写操作查询结果。
- 保留已发布版本和不可变审计，回滚显式切换可用版本；数据库与外部副作用单独处理。
- 回收器持续保存未知外部写入、精确对象/向量身份和重试进度；存储迁移不使旧回收记录失效。
- Artifact 与公共错误按安全摘要展示，避免日志、事件或备份泄漏凭据与业务内容。

本页是操作与验收条件，不记录某次部署结果；当前支持与未开放范围见[当前边界](status.md)。
