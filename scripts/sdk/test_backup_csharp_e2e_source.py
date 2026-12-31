"""Synthetic backup selection checks. No driver, database, filesystem writes or dump process."""
import hashlib
import importlib.util
from pathlib import Path
import unittest


script = Path(__file__).with_name('backup-csharp-e2e-source.py')
spec = importlib.util.spec_from_file_location('backup_csharp_e2e_source', script)
backup = importlib.util.module_from_spec(spec)
spec.loader.exec_module(backup)

EXPECTED = ('fixture.invalid', 3307, 'lab')
URL = 'jdbc:mysql://fixture.invalid:3307/lab'
USER = 'fixture_user'
PASSWORD = 'synthetic=only # value'
MODERN = {'REACHAI_DB_HOST': EXPECTED[0], 'REACHAI_DB_PORT': '3307', 'REACHAI_DB_SCHEMA': 'lab',
          'REACHAI_DB_USER': USER, 'REACHAI_DB_PASSWORD': PASSWORD}
OLD = {'AI_MYSQL_HOST': EXPECTED[0], 'AI_MYSQL_PORT': '3307', 'AI_MYSQL_DATABASE': 'lab',
       'AI_MYSQL_USER': USER, 'AI_MYSQL_PASSWORD': PASSWORD}
SPRING = {'SPRING_DATASOURCE_URL': URL, 'SPRING_DATASOURCE_USERNAME': USER, 'SPRING_DATASOURCE_PASSWORD': PASSWORD}


def resolve(env, text='', expected=EXPECTED):
    return backup.resolve_source(text, env, expected)


class SourceTests(unittest.TestCase):
    def assert_source(self, source):
        self.assertEqual((source.host, source.port, source.database), EXPECTED)
        self.assertEqual(source.user, USER)
        self.assertEqual(source.password, PASSWORD)

    def denied(self, *args, **kwargs):
        with self.assertRaises(backup.BackupError) as problem:
            resolve(*args, **kwargs)
        message = backup.failure_message(problem.exception)
        for value in (USER, PASSWORD, 'other-secret', 'fixture.invalid', 'jdbc:'):
            self.assertNotIn(value, message)

    def test_explicit_new_legacy_or_spring_settings(self):
        for env in (MODERN, OLD, SPRING, {**MODERN, **OLD, **SPRING},
                    {'REACHAI_DB_TYPE': 'MYSQL', 'REACHAI_DB_URL': URL,
                     'REACHAI_DB_USER': USER, 'REACHAI_DB_PASSWORD': PASSWORD},
                    {'AI_MYSQL_URL': URL, 'AI_MYSQL_USER': USER, 'AI_MYSQL_PASSWORD': PASSWORD}):
            self.assert_source(resolve(env))

    def test_envfile_and_nonconflicting_process_settings(self):
        text = ('\ufeffexport REACHAI_DB_TYPE=mysql\n# example\nUNRELATED=ignored\n'
                ' REACHAI_DB_HOST = fixture.invalid # local fixture\nREACHAI_DB_PORT="3307"\n'
                "export REACHAI_DB_USER='fixture_user'\nREACHAI_DB_PASSWORD=\"synthetic=only # value\"\n")
        self.assert_source(resolve({'REACHAI_DB_SCHEMA': 'lab', 'REACHAI_DB_PORT': '3307'}, text))

    def test_duplicate_file_and_environment_conflicts(self):
        for text in ('REACHAI_DB_HOST=other.invalid\nREACHAI_DB_HOST=fixture.invalid',
                     'REACHAI_DB_PASSWORD=other-secret', 'REACHAI_DB_USER=other',
                     'REACHAI_DB_SCHEMA=other', 'REACHAI_DB_PORT=3306', 'REACHAI_DB_TYPE=dm'):
            self.denied(MODERN, text)

    def test_conflicts_rejected_even_if_cli_matches_first_or_last(self):
        other = ('other.invalid', 3307, 'lab')
        for name in backup.URLS:
            for expected in (EXPECTED, other):
                self.denied({**MODERN, name: 'jdbc:mysql://other.invalid:3307/lab'}, expected=expected)
        self.denied({**SPRING, 'REACHAI_DB_URL': URL + '_other'})
        self.denied({**MODERN, 'AI_MYSQL_DATABASE': 'old'})
        self.denied({**OLD, 'REACHAI_DB_PORT': '3307'})
        self.denied({**SPRING, 'AI_MYSQL_PORT': '3306'})

    def test_conflicting_credentials_include_hidden_aliases(self):
        for change in ({'SPRING_DATASOURCE_PASSWORD': 'other-secret'}, {'AI_MYSQL_PASSWORD': 'other-secret'},
                       {'AI_MYSQL_USER': 'other'}, {'REACHAI_DB_USER': 'other'}):
            self.denied({**MODERN, **SPRING, **change})
        self.denied({**OLD, 'REACHAI_DB_PASSWORD': PASSWORD})
        self.denied({**OLD, 'SPRING_DATASOURCE_USERNAME': USER})

    def test_no_defaults_or_partial_new_target_falling_back_to_legacy_url(self):
        for complete in (MODERN, OLD, SPRING):
            for omitted in complete:
                self.denied({k: v for k, v in complete.items() if k != omitted})
        self.denied({'AI_MYSQL_URL': URL, 'REACHAI_DB_HOST': EXPECTED[0],
                     'REACHAI_DB_USER': USER, 'REACHAI_DB_PASSWORD': PASSWORD})
        self.denied({'REACHAI_DB_PASSWORD': PASSWORD}, expected=('localhost', 3306, 'reach_ai'))

    def test_empty_ambiguous_and_unresolved_values(self):
        for invalid in ('', '  ', '${DB_SECRET}', 'one\ntwo', 'bad\0value'):
            self.denied({**OLD, 'REACHAI_DB_PASSWORD': invalid})
        for text in ('REACHAI_DB_PASSWORD=', 'REACHAI_DB_USER="unfinished', "REACHAI_DB_PASSWORD='a' # note"):
            self.denied(OLD, text)

    def test_explicit_confirmation_of_all_three_fields(self):
        for expected in (('other.invalid', 3307, 'lab'), ('fixture.invalid', 3306, 'lab'),
                         ('fixture.invalid', 3307, 'other')):
            self.denied(SPRING, expected=expected)

    def test_other_engine_driver_or_opaque_overrides(self):
        for invalid in ({'REACHAI_DB_TYPE': 'dm'}, {'REACHAI_DB_TYPE': 'mariadb'},
                        {'REACHAI_DB_TYPE': 'unknown'}, {'SPRING_DATASOURCE_DRIVER_CLASS_NAME': 'dm.jdbc.driver.DmDriver'},
                        {'SPRING_DATASOURCE_HIKARI_JDBC_URL': URL}, {'spring.datasource.url': URL},
                        {'SPRING_APPLICATION_JSON': '{}'}):
            self.denied({**OLD, **invalid})

    def test_unrecognized_connection_alias_does_not_reactivate_old_source(self):
        for key in ('REACHAI_DB_JDBC_URL', 'REACHAI_DB_DRIVER', 'REACHAI_DB_DATABASE',
                    'REACHAI_DB_USERNAME', 'REACHAI_DB_PASSWORD_FILE', 'AI_MYSQL_PASSWORD_FILE'):
            self.denied({**OLD, key: 'other-secret'})

    def test_split_target_must_be_an_unambiguous_name_and_port(self):
        for field, bad in (('HOST', 'one,two'), ('HOST', 'user@host'), ('HOST', 'host:123'),
                           ('PORT', '0'), ('PORT', '65536'), ('PORT', '-1'),
                           ('SCHEMA', '../lab'), ('SCHEMA', '--help'), ('SCHEMA', 'lab#other')):
            self.denied({**MODERN, 'REACHAI_DB_' + field: bad})

    def test_supported_jdbc_options_and_protocol_port(self):
        options = ('?useUnicode=true&characterEncoding=utf-8&serverTimezone=Asia/Shanghai',
                   '?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC')
        for query in options:
            self.assert_source(resolve({**SPRING, 'SPRING_DATASOURCE_URL': URL + query}))
        self.assertEqual(backup.jdbc_target('jdbc:mysql://fixture.invalid/lab'), ('fixture.invalid', 3306, 'lab'))

    def test_malformed_or_unsupported_jdbc_even_when_shadowed(self):
        for bad in ('jdbc:dm://other:5236?schema=LAB', 'jdbc:mariadb://fixture.invalid:3307/lab',
                    'jdbc:mysql:loadbalance://a,b/lab', 'jdbc:mysql://a,b/lab',
                    'jdbc:mysql://user:other-secret@fixture.invalid:3307/lab', 'jdbc:mysql://fixture.invalid:0/lab',
                    URL + '#other', URL + '/other', URL + '?', URL + '?user=other',
                    URL + '?pass%77ord=other-secret', URL + '?password=other-secret', URL + '?useSSL=true',
                    URL + '?socketFactory=custom', URL + '?useSSL=false&useSsl=false', URL + '?useUnicode=true;',
                    URL + '?serverTimezone=UTC&', URL + '?sessionVariables=other'):
            self.denied({**SPRING, 'AI_MYSQL_URL': bad})


class BackupGuardTests(unittest.TestCase):
    def test_identity_requires_mysql_account_port_and_schema(self):
        source = resolve(MODERN)
        identity = ('lab', '8.4.1', 3307, 'MySQL Community Server - GPL', USER + '@%')
        backup.verify_identity(source, identity)
        for pos, value in ((0, 'other'), (1, '5.7.45'), (1, '11.4.2-MariaDB'), (1, '8.0.1-TiDB'),
                           (2, 3306), (3, 'unknown product'), (3, 'Other MySQL wrapper'), (4, 'other@%')):
            bad = list(identity)
            bad[pos] = value
            with self.assertRaises(backup.BackupError):
                backup.verify_identity(source, bad)

    def test_dump_uses_checked_target_and_no_password_or_client_defaults(self):
        source = resolve(SPRING)
        command = backup.dump_command(source, 'synthetic-wsl')
        self.assertEqual(command[command.index('mariadb-dump') + 1], '--no-defaults')
        self.assertEqual(command[-2:], ['--databases', 'lab'])
        for flag in ('--host=fixture.invalid', '--port=3307', '--user=' + USER,
                     '--single-transaction', '--skip-lock-tables', '--triggers', '--routines', '--events'):
            self.assertIn(flag, command)
        for output in (repr(command), repr(source), backup.failure_message(RuntimeError(PASSWORD))):
            self.assertNotIn(PASSWORD, output)

    def test_incomplete_dump_fails_before_digest(self):
        one = b'CREATE TABLE `example` (id INTEGER);\n'
        complete = one + b'-- Dump completed on synthetic date\n'
        self.assertEqual(backup.verify_dump(complete, 1), hashlib.sha256(complete).hexdigest())
        for body, count in ((one, 1), (complete, 2), (b'-- Dump completed', 0), (b'', 1)):
            with self.assertRaises(backup.BackupError):
                backup.verify_dump(body, count)
