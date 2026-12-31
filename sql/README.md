# 数据库

一次部署使用一个数据库。五个核心服务和可选文档服务共用 MySQL 8 或达梦 DM8。各服务只维护[自己负责的表](../docs/contracts/tables.md)。切换配置不会搬迁业务数据。新装、升级和跨库迁移需要分别验收。

## 新环境

新装必须使用专用空库或空模式。启用首次初始化时，首个服务获取数据库会话锁、创建结构和种子、写入版本记录并回读。其他服务等待后复核。所有服务共用一份 `REACHAI_HOME` 和同一套数据库配置。已有表时服务不会自动重放初始化脚本或升级。

| 引擎 | 连接与准备 | 新库文件 |
| --- | --- | --- |
| MySQL 8 | 建好 UTF-8（utf8mb4）空库。支持 `AI_MYSQL_*` 配置，默认库名 `reach_ai`。初始化需要建表、建索引及写入种子数据的权限。 | [initV2.sql](initV2.sql) |
| 达梦 DM8 | 在应用专用模式验证。已测原生模式 `COMPATIBLE_MODE=0`、UTF-8、区分大小写、保留空串、32 KB 页。模式名采用普通大写标识符。应用用户可读本模式元数据，初始化需要建表、建索引等权限。确认可调用 `DBMS_LOCK.REQUEST/RELEASE` 和 `DBMS_CRYPTO.HASH`（来源契约及发布快照校验）。 | [dm/init.sql](dm/init.sql) |

达梦配置示例见[安装](../docs/admin/install.md#使用达梦-dm8)。服务自带两种驱动。不要给应用配置 DBA 账号。需要 DBA 预建时，先导出目标实例的空库计划并核对，使用对应客户端按顺序执行，**遇到错误立即停止**。直接用 MySQL 客户端执行 `initV2.sql` 会选择 `reach_ai`。命令行导出已去掉建库和切换库语句。两种脚本均只允许执行一次。建表前的 `requires_empty_schema` 查询发现已有表会报错，禁止设置忽略错误后继续执行。

预建后自行配置并保管全套安装密钥。已有表时服务不会自动补发密钥。若运行账号没有 DDL 权限，可以设置 `REACHAI_BOOTSTRAP_SCHEMA_INIT=false`，保留启动校验。请同时备份数据库、配置、密钥及本地制品。

## 版本检查与升级

首次受管基线为 `20261230.01`。工具拒绝接管未登记的非空库或使用旧版本链的库。请保留原开发库及配套的程序、配置、密钥和制品，将所有服务切换到同一批目标版本及新的专用空库。初始化后重新配置项目、授权、业务连接和命名 Key。需要保留原业务数据时，先另行安排迁移和回读验证。不要清空原库或改写版本账本。

[MySQL](database/upgrade.sql) 与 [达梦](database/dm/upgrade.sql) 的首段采用各自建库脚本的版本账本定义。初始化回执只校验该段 SQL。完整建库脚本见上表，其结构按[清单](database/upgrade.schema)核对。只有本基线之后的新增版本才有增量计划，禁止直接执行整份升级文件。

Linux 容器部署在安装目录用**目标版本**的镜像和应用数据库配置执行。管理台「开始使用 → 系统体检 → 服务 → 数据库」只读显示版本和历史。CLI 的 `plan` 和 `export` 不改库。

```bash
reachai db plan
reachai db export - > reviewed.sql
```

Windows、源码或 JAR 部署可用目标版本的 Control 包，指定受保护的 `REACHAI_CONFIG_FILE`，或通过进程环境传入相同配置。示例从仓库根目录执行。将末尾 `plan` 换成 `export reviewed.sql` 可写入一个新文件。PowerShell 中将整条命令写在一行，去掉行尾的反斜杠。

```bash
java "-Dloader.main=com.enterprise.ai.database.DatabaseCommand" \
  -cp services/reachai-control-service/target/reachai-control-service-1.0.0-SNAPSHOT.jar \
  org.springframework.boot.loader.launch.PropertiesLauncher plan
```

| 结果 | 操作 |
| --- | --- |
| `EMPTY` | 确认目标，按新环境安装。 |
| `READY` | 已登记到程序要求的版本，检查关键数据和业务功能。 |
| `PENDING` | 已登记，核对待执行版本及导出的 SQL。 |
| `DRIFT` | 缺表、列或受检查的唯一键。对照输出和对应版本脚本修复，重新检查。 |
| `INCOMPLETE`、`CONFLICT` | 目标非空且未受管、安装未完成、历史有缺口、摘要不匹配或程序版本落后。停写，核对备份、实际结构与制品，不要手工伪造成功记录。 |

### 执行计划

在隔离副本验证后，停写、备份并核对恢复方法，在目标实例重新核对计划和摘要。每个后续增量先写 `STARTED`，成功才改为 `UPGRADE`。中断后核对已提交的 DDL 和备份。结构检查覆盖表、列、MySQL 唯一键列组合和达梦的命名唯一索引。字段类型、默认值和种子内容另行回读。

```bash
reachai db apply "$PLAN_SHA256" --backup-confirmed
reachai db plan
```

成功后应为 `READY` 且无待执行版本。复核[关键表](../docs/contracts/tables.md)及业务行为，包括同一角色和工具在不同项目范围可分别授权、同范围不能重复，以及新项目的[流程改进自动起草](../docs/manager/evolution.md)默认关闭。若需回退，使用匹配的备份、配置和程序制品。

## 修改规则

1. 结构、索引、种子和字段语义变化同步 `initV2.sql`。在两个引擎的 `upgrade.sql` 末尾追加一段，单独一行写 `-- @version YYYYMMDD.NN`，下一行开始写 SQL。两边的版本号必须一致且严格递增，共用语句也要分别写入。不要修改已发布的段落。
2. 在 MySQL 新库基线末尾登记该版本的 SHA-256。摘要只计算段内 SQL，使用 UTF-8 和 LF，含末尾换行，不含版本标记。说明对已有数据、锁和回退的影响。
3. 在一次性的 MySQL 8 空库上用受限账号运行生成器，凭据只放在受保护的客户端配置中。安装 PyMySQL 并准备 MySQL 命令行。示例 `python scripts/database/generate-dm-schema.py --defaults-file /secure/client.cnf --database reachai_codegen_release`。生成器执行基线，从实际元数据与种子生成达梦建库脚本及其版本摘要，并更新[结构清单](database/upgrade.schema)。清单首段为完整结构，后续每段只存新增或变化的表定义和以 `-` 标记的删表记录。人工复核生成列、空值唯一约束、时间、长文本和种子主键。
4. 运行 `python scripts/database/test_migration_receipts.py` 核对两种引擎的所有版本、摘要和结构清单。运行 `python scripts/database/test_role_seeds.py` 在内存夹具检查角色种子和工具授权范围。
5. 分别验证空库初始化、后续增量、二次检查和失败阻断。针对两种真实引擎，在专用隔离库（如 `reachai_test_ci` 或 `RALABCI`）设置进程环境 `REACHAI_DB_*` 和与实际模式完全一致的 `REACHAI_DB_TEST_SCHEMA`，再运行下方命令。未设置测试模式时真实库用例跳过。行级测试写入后回滚，仍可能推进自增序列。调度器测试需要空任务队列，会提交一次性测试任务并校验消费清理。

```bash
mvn -pl :reachai-control-service,:reachai-runtime-service,:reachai-capability-service,:reachai-model-service -am \
  "-Dtest=*DatabaseEngineTest,DatabaseSettingsTest,SchemaManagerTest" -Dsurefire.failIfNoSpecifiedTests=false test
```

在专用 MySQL 测试库验证实例和注册并发时，沿用上述测试库环境变量，执行以下命令。用例只向独立的空表副本写入数据，结束时核对副本已删除、原表行数没变。模拟约束失败的用例单独在 H2 上执行。

```bash
mvn -pl :reachai-capability-service -am -Dreachai.mysql.instanceVerification=true -Dreachai.mysql.enrollmentVerification=true \
  "-Dtest=RegistryInstanceConcurrencyTest,RegistryEnrollmentPersistenceTest" -Dsurefire.failIfNoSpecifiedTests=false test
```
