#!/usr/bin/env python3
"""Create and verify a private, consistent source backup before integration work.

Resolve one explicit MySQL source from the file and environment. Confirm its host,
port and schema on the command line. Conflicting declarations stop the backup.
The password is passed to the dump process via WSLENV.
"""
import argparse
import datetime
import hashlib
import os
import pathlib
import re
import subprocess
import sys
from dataclasses import dataclass


class BackupError(RuntimeError):
    """Only static, operator-safe messages may be printed."""


@dataclass(frozen=True, repr=False)
class Source:
    host: str
    port: int
    database: str
    user: str
    password: str


URLS = ('SPRING_DATASOURCE_URL', 'REACHAI_DB_URL', 'AI_MYSQL_URL')
USERS = ('SPRING_DATASOURCE_USERNAME', 'REACHAI_DB_USER', 'AI_MYSQL_USER')
PASSWORDS = ('SPRING_DATASOURCE_PASSWORD', 'REACHAI_DB_PASSWORD', 'AI_MYSQL_PASSWORD')
PARTS = (('REACHAI_DB_HOST', 'AI_MYSQL_HOST'), ('REACHAI_DB_PORT', 'AI_MYSQL_PORT'),
         ('REACHAI_DB_SCHEMA', 'AI_MYSQL_DATABASE'))
KEYS = {*URLS, *USERS, *PASSWORDS, 'REACHAI_DB_TYPE', 'SPRING_DATASOURCE_DRIVER_CLASS_NAME'}
KEYS.update(key for pair in PARTS for key in pair)
# Exclude credential, routing, custom socket and mandatory TLS settings the dump cannot reproduce.
JDBC_OPTIONS = {
    'useunicode': 'true', 'characterencoding': 'utf-?8', 'servertimezone': r'[a-z0-9_+/-]+',
    'connecttimeout': '[0-9]+', 'sockettimeout': '[0-9]+', 'usessl': 'false',
    'allowpublickeyretrieval': 'true|false', 'rewritebatchedstatements': 'true|false',
    'zerodatetimebehavior': 'exception|round|convert_to_null|converttonull',
}


def database_key(key):
    normalized = key.upper().replace('.', '_').replace('-', '_')
    if normalized in KEYS and key == normalized:
        return True
    if (normalized.removesuffix('_FILE') in KEYS or normalized.startswith('SPRING_DATASOURCE_')
            or normalized == 'SPRING_APPLICATION_JSON'
            or normalized in ('REACHAI_DB_DATABASE', 'REACHAI_DB_USERNAME', 'AI_MYSQL_SCHEMA', 'AI_MYSQL_USERNAME')
            or normalized.startswith(('REACHAI_DB_JDBC', 'REACHAI_DB_DRIVER', 'AI_MYSQL_JDBC', 'AI_MYSQL_DRIVER'))):
        raise BackupError('unsupported datasource override')
    return False


def database_settings(text, environment):
    # EnvFile syntax and DatabaseCommand's environment overlay, refusing conflicting overrides.
    values = {}

    def add(key, value):
        if (not value.strip() or any(c in value for c in ('\0', '\r', '\n', '${'))
                or (key in values and values[key] != value)):
            raise BackupError('ambiguous or empty database setting')
        values[key] = value

    for raw in text.splitlines():
        line = raw.strip().removeprefix('\ufeff')
        if not line or line.startswith('#'):
            continue
        key, _, value = line.removeprefix('export ').partition('=')
        key = key.strip()
        if not database_key(key):
            continue
        value = value.strip()
        if len(value) >= 2 and value[0] in ('"', "'") and value[-1] == value[0]:
            value = value[1:-1]
        else:
            value = value.partition(' #')[0].strip()
            if value.startswith(('"', "'")):
                raise BackupError('ambiguous quoted database setting')
        add(key, value)
    for key in environment:
        if database_key(key):
            add(key, environment[key])
    return values


def mysql_target(host, port, database):
    if (not re.fullmatch(r'[a-zA-Z0-9_][a-zA-Z0-9_.-]*', host) or '..' in host
            or not re.fullmatch(r'[1-9][0-9]{0,4}', port) or int(port) > 65535
            or not re.fullmatch(r'[a-zA-Z_][a-zA-Z0-9_$]{0,63}', database)):
        raise BackupError('expected a single explicit MySQL host, port and schema')
    return host, int(port), database


def jdbc_target(url):
    match = re.fullmatch(r'jdbc:mysql://([^/:?]+)(?::([0-9]+))?/([^?]+)(?:\?([^?#]+))?', url)
    if not match:
        raise BackupError('unsupported MySQL JDBC URL')
    host, port, database, query = match.groups()
    seen = set()
    if query:
        for option in query.split('&'):
            name, _, value = option.partition('=')
            name = name.lower()
            if name in seen or name not in JDBC_OPTIONS or not re.fullmatch(JDBC_OPTIONS[name], value.lower()):
                raise BackupError('unsupported or duplicate MySQL JDBC option')
            seen.add(name)
    return mysql_target(host, port or '3306', database)


def resolve_source(text, environment, expected):
    values = database_settings(text, environment)
    if (values.get('REACHAI_DB_TYPE', 'mysql').lower() != 'mysql'
            or values.get('SPRING_DATASOURCE_DRIVER_CLASS_NAME', 'com.mysql.cj.jdbc.Driver') != 'com.mysql.cj.jdbc.Driver'):
        raise BackupError('this backup requires MySQL')

    # DatabaseSettings.from selects Spring, then ReachAI. ReachAI components suppress AI_MYSQL_URL.
    # Even shadowed addresses must agree. Never fill an incomplete target with legacy defaults.
    urls = {key: jdbc_target(values[key]) for key in URLS if key in values}
    modern_parts = any(new in values for new, _ in PARTS)
    target = urls.get('SPRING_DATASOURCE_URL') or urls.get('REACHAI_DB_URL')
    if not target and not modern_parts:
        target = urls.get('AI_MYSQL_URL')
    if not target:
        keys = [new if modern_parts else old for new, old in PARTS]
        target = mysql_target(*(values.get(key, '') for key in keys))
    if any(other != target for other in urls.values()) or any(
            key in values and values[key] != str(part) for keys, part in zip(PARTS, target) for key in keys):
        raise BackupError('conflicting database targets')
    if target != expected:
        raise BackupError('configured source differs from explicitly expected target')

    def credential(keys):
        selected = [values[key] for key in keys if key in values]
        if not selected or len(set(selected)) != 1:
            raise BackupError('missing or conflicting database credentials')
        return selected[0]

    user, password = credential(USERS), credential(PASSWORDS)
    modern_user = any(key in values for key in USERS[:2])
    modern_password = any(key in values for key in PASSWORDS[:2])
    if user.strip() != user or modern_user != modern_password:
        raise BackupError('ambiguous database credentials')
    return Source(*target, user, password)


def verify_identity(source, identity):
    database, version, port, product, account = identity
    if database != source.database or port != source.port or account.rpartition('@')[0] != source.user:
        raise BackupError('connected database identity differs from target')
    if (not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+(?:[-+][a-zA-Z0-9_.-]+)?', version)
            or int(version.partition('.')[0]) < 8 or not re.match(r'MySQL(?: |$)', product, re.I)
            or re.search(r'mariadb|tidb|percona|oceanbase', version + ' ' + product, re.I)):
        raise BackupError('could not confirm a supported MySQL server')


def dump_command(source, distro):
    return ['wsl.exe', '-d', distro, '-u', 'root', '--', 'mariadb-dump', '--no-defaults',
            '--protocol=tcp', '--host=' + source.host, '--port=' + str(source.port), '--user=' + source.user,
            '--single-transaction', '--skip-lock-tables', '--routines', '--triggers', '--events',
            '--no-tablespaces', '--hex-blob', '--default-character-set=utf8mb4', '--databases', source.database]


def verify_dump(content, table_count):
    actual_tables = len(re.findall(rb'CREATE TABLE `', content))
    if not table_count or actual_tables != table_count or b'Dump completed' not in content:
        raise BackupError('backup completeness verification failed')
    return hashlib.sha256(content).hexdigest()


def failure_message(exc):
    detail = str(exc) if isinstance(exc, BackupError) else 'details suppressed'
    return 'backup_failed=' + type(exc).__name__ + ': ' + detail


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--config', required=True)
    parser.add_argument('--expect-host', required=True)
    parser.add_argument('--expect-port', required=True, type=int)
    parser.add_argument('--expect-database', required=True)
    parser.add_argument('--output-root', required=True)
    parser.add_argument('--wsl-distro', required=True)
    args = parser.parse_args()
    config = pathlib.Path(args.config).resolve()
    configured = os.environ.get('REACHAI_CONFIG_FILE')
    if configured is not None and pathlib.Path(configured).resolve() != config:
        raise BackupError('explicit configuration file differs from the application configuration')
    expected = (args.expect_host, args.expect_port, args.expect_database)
    source = resolve_source(config.read_text(encoding='utf-8'), os.environ, expected)

    import pymysql
    connection = pymysql.connect(host=source.host, port=source.port, user=source.user, password=source.password,
                                 database=source.database, charset='utf8mb4', connect_timeout=10,
                                 read_timeout=30)
    try:
        with connection.cursor() as cursor:
            cursor.execute('SELECT DATABASE(), VERSION(), @@port, @@version_comment, CURRENT_USER()')
            identity = cursor.fetchone()
            verify_identity(source, identity)
            cursor.execute("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE'")
            table_count = cursor.fetchone()[0]
            cursor.execute("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE' AND engine <> 'InnoDB'")
            if cursor.fetchone()[0]:
                raise BackupError('single-transaction backup requires all base tables to be InnoDB')
    finally:
        connection.close()
    if not table_count:
        raise BackupError('source database is unexpectedly empty')

    root = pathlib.Path(args.output_root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    directory = root / ('reachai-csharp-source-' + datetime.datetime.now().strftime('%Y%m%d-%H%M%S-%f'))
    directory.mkdir()
    if os.name == 'nt':
        username = os.environ.get('USERNAME')
        if not username:
            raise BackupError('cannot restrict backup directory without current username')
        subprocess.run(['icacls', str(directory), '/inheritance:r', '/grant:r', username + ':(OI)(CI)F'],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    target = directory / (source.database + '.sql')
    env = dict(os.environ, MYSQL_PWD=source.password, WSLENV='MYSQL_PWD/u')
    command = dump_command(source, args.wsl_distro)
    try:
        with target.open('xb') as output:
            result = subprocess.run(command, stdout=output, stderr=subprocess.PIPE, env=env, check=False)
        if result.returncode:
            raise BackupError('database backup command failed (details suppressed)')
        content = target.read_bytes()
        digest = verify_dump(content, table_count)
        (directory / 'sha256.txt').write_text(digest + '  ' + target.name + '\n', encoding='ascii')
        print('backup_directory=' + str(directory))
        print('database_version=' + str(identity[1]))
        print('base_tables=' + str(table_count))
        print('backup_bytes=' + str(len(content)))
        print('sha256=' + digest)
    except Exception:
        target.unlink(missing_ok=True)
        raise


if __name__ == '__main__':
    try:
        main()
    except Exception as exc:
        print(failure_message(exc), file=sys.stderr)
        sys.exit(1)
