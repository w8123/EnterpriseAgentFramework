"""Verified MySQL snapshot for dev.ps1. Credentials stay in the child environment."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from datetime import datetime
from urllib.parse import parse_qsl

if __package__:
    from ..database.migrations import DATABASE, SCHEMA, apply_delta, sections
else:
    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
    from database.migrations import DATABASE, SCHEMA, apply_delta, sections


def mysql_target(env):
    # Same precedence as DatabaseSettings.from. Do not guess at multi-host JDBC URLs.
    host = env.get("REACHAI_DB_HOST") or env.get("AI_MYSQL_HOST") or "localhost"
    port = env.get("REACHAI_DB_PORT") or env.get("AI_MYSQL_PORT") or "3306"
    schema = env.get("REACHAI_DB_SCHEMA") or env.get("AI_MYSQL_DATABASE") or "reach_ai"
    url = env.get("SPRING_DATASOURCE_URL") or env.get("REACHAI_DB_URL")
    if not url and not any(env.get("REACHAI_DB_" + k) for k in ("HOST", "PORT", "SCHEMA")):
        url = env.get("AI_MYSQL_URL")
    if url:
        match = re.fullmatch(r"jdbc:mysql://([\w.-]+)(?::(\d+))?/([\w$]+)(?:\?([^#]*))?", url, re.ASCII)
        if not match:
            raise ValueError("无法确定单一 MySQL 备份目标。")
        host, port, schema, params = match.groups()
        port = port or "3306"
        safe = {"useunicode", "characterencoding", "servertimezone", "connecttimeout", "sockettimeout",
                "allowpublickeyretrieval", "usessl", "zerodatetimebehavior", "rewritebatchedstatements"}
        if any(k.lower() not in safe for k, _ in parse_qsl(params or "", keep_blank_values=True)):
            raise ValueError("JDBC 选项无法用于自动备份，请按 sql/README.md 核对目标。")
    target = f"{host}:{port}/{schema}"
    if not re.fullmatch(r"[\w.-]+:[0-9]+/[\w$]+", target, re.ASCII):
        raise ValueError("备份目标格式异常。")
    allowed = env.get("REACHAI_DEV_AUTO_UPGRADE_TARGET")
    if (allowed or host not in {"localhost", "127.0.0.1"}) and target != allowed:
        raise ValueError("目标未匹配 reachai.env 的 REACHAI_DEV_AUTO_UPGRADE_TARGET（主机:端口/库名）。")
    return host, port, schema


def dump_command(env, compose):
    host, port, schema = mysql_target(env)
    user = env.get("SPRING_DATASOURCE_USERNAME") or env.get("REACHAI_DB_USER") or env.get("AI_MYSQL_USER") or "reach_ai"
    password = env.get("SPRING_DATASOURCE_PASSWORD") or env.get("REACHAI_DB_PASSWORD") or env.get("AI_MYSQL_PASSWORD")
    if not password:
        raise ValueError("数据库备份缺少密码。")
    if compose:
        if host not in {"localhost", "127.0.0.1"} or port != env.get("AI_MYSQL_PORT", "3306"):
            raise ValueError("备份目标与本地 Compose 不一致。")
        client = ["docker", "compose", "--env-file", "reachai.env", "-f", "deploy/docker-compose.infra.yml",
                  "exec", "-T", "-e", "MYSQL_PWD", "mysql", "mysqldump"]
        host, port = "127.0.0.1", "3306"
    else:
        local = Path(".reachai/tools/mysql/mysqldump.exe").resolve()
        exe = env.get("REACHAI_DEV_MYSQLDUMP") or (str(local) if local.is_file() else shutil.which("mysqldump"))
        if not exe or not Path(exe).is_absolute() or not Path(exe).is_file():
            raise ValueError("找不到 MySQL 8 mysqldump，请在 reachai.env 设置 REACHAI_DEV_MYSQLDUMP 绝对路径。")
        client = [exe]
    return client + [
        "--no-defaults", "--protocol=TCP", "--host=" + host, "--port=" + port, "--user=" + user,
        "--single-transaction", "--quick", "--skip-lock-tables", "--hex-blob", "--no-tablespaces",
        "--set-gtid-purged=OFF", "--column-statistics=0", "--max-allowed-packet=256M",
        "--routines", "--events", "--triggers", "--default-character-set=utf8mb4", schema,
    ], dict(env, MYSQL_PWD=password)


def sha256(path):
    h = hashlib.sha256()
    with path.open("rb") as src:
        for block in iter(lambda: src.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def schema_tables(version):
    """Reconstruct the full source schema, including the first snapshot."""
    tables = {}
    for current, delta in sections(SCHEMA).items():
        apply_delta(tables, delta)
        if current == version:
            if "control_schema_history" in tables:
                return set(tables)
            break
    raise ValueError("缺少升级前版本的表清单。")


def expected_receipts(version):
    # Match SchemaManager's exact prefix, including the LF at the end of each section.
    expected = []
    for current, sql in sections(DATABASE / "upgrade.sql").items():
        expected.append((current.encode(), hashlib.sha256(sql.encode("utf-8")).hexdigest().encode()))
        if current == version:
            return expected
    raise ValueError("缺少升级前版本的 MySQL 回执。")


def verify_dump(src, version, tables):
    src.seek(0)
    missing = set(tables)
    expected = iter(expected_receipts(version))
    first = True
    finished = False
    prefix = b"INSERT INTO `control_schema_history` VALUES "
    for line in src:
        if line.startswith(b"CREATE TABLE `"):
            missing.discard(line.split(b"`", 2)[1].decode("utf-8"))
        if line.startswith(b"INSERT INTO `control_schema_history`"):
            if not line.startswith(prefix) or not line.rstrip().endswith(b";"):
                raise ValueError("无法识别备份中的数据库版本记录。")
            for row in re.split(rb"(?<=\)),(?=\()", line[len(prefix):].rstrip()[:-1]):
                record = re.fullmatch(
                    rb"\('(\d{8}\.\d{2})','([0-9a-f]{64})','(BASELINE|UPGRADE)','[^']+'\)", row)
                if not record:
                    raise ValueError("备份中的数据库版本记录不完整。")
                current, digest, kind = record.groups()
                if next(expected, None) != (current, digest) or (first and kind != b"BASELINE"):
                    raise ValueError("备份中的数据库版本或摘要与升级前版本不一致。")
                first = False
        finished = line.startswith(b"-- Dump completed on")
    if missing or next(expected, None) is not None or not finished:
        raise ValueError("导出不完整或备份库的版本与计划不一致。")


def run_dump(args, child, output, version, tables):
    # Never pass SQL bytes through a PowerShell text redirection.
    result = subprocess.run(args, env=child, stdout=output, stderr=subprocess.PIPE)
    if result.returncode:
        raise ValueError(f"mysqldump 失败（退出码 {result.returncode}），请核对工具、连接及导出权限。")
    verify_dump(output, version, tables)


def backup(version, compose=False, check=False):
    args, child = dump_command(os.environ, compose)
    tables = schema_tables(version)
    sources = [Path("reachai.env"), Path(os.environ["REACHAI_HOME"]) / "secrets.properties"]
    if os.environ.get("REACHAI_BOOTSTRAP_GENERATE_SECRETS", "").lower() == "false" and not sources[-1].exists():
        sources.pop()
    if not all(f.is_file() for f in sources):
        raise ValueError("缺少 reachai.env 或安装密钥，无法备份。")
    if check:
        # Exercise the real client before shutting down any services.
        with tempfile.TemporaryFile() as probe:
            run_dump(args + ["control_schema_history"], child, probe, version, {"control_schema_history"})
        return
    base = Path(".reachai/backups")
    base.mkdir(parents=True, exist_ok=True)
    folder = Path(tempfile.mkdtemp(prefix=datetime.now().strftime("dev-%Y%m%d-%H%M%S-"), dir=base))
    if os.name == "nt":
        sid = subprocess.check_output(["whoami.exe", "/user", "/fo", "csv", "/nh"]).strip().split(b",")[-1].strip(b'"').decode("ascii")
        subprocess.run(["icacls.exe", str(folder), "/inheritance:r", "/grant:r", f"*{sid}:(OI)(CI)F",
                        "*S-1-5-18:(OI)(CI)F"], check=True, stdout=subprocess.DEVNULL)
    hashes = {}
    for source in sources:
        copy = folder / source.name
        shutil.copyfile(source, copy)
        hashes[copy.name] = sha256(copy)
        if hashes[copy.name] != sha256(source):
            raise ValueError("配置或密钥备份校验失败。")
    sql = folder / "database.sql"
    with sql.open("x+b") as out:
        run_dump(args, child, out, version, tables)
    hashes[sql.name] = sha256(sql)
    manifest = {"version": version, "schema": args[-1], "sha256": hashes}
    (folder / "backup.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(folder.resolve().relative_to(Path.cwd()))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("version")
    parser.add_argument("--compose", action="store_true")
    parser.add_argument("--check", action="store_true")
    try:
        backup(**vars(parser.parse_args()))
    except ValueError as error:
        sys.exit(str(error))
    except (OSError, subprocess.SubprocessError):
        sys.exit("无法运行备份工具或写入受保护的备份目录。")
