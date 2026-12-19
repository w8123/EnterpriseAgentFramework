"""Check the development working tree before exporting a public snapshot."""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
failed = []


def check(*command):
    print(f"\n[release] {' '.join(command)}", flush=True)
    try:
        subprocess.run(command, cwd=ROOT, check=True)
    except (OSError, subprocess.CalledProcessError) as error:
        failed.append(str(error))
        return False
    return True


for name in ('dotnet', 'node'):
    check('node', f'scripts/pack-{name}-sdk-artifacts.mjs', '--check')
for name in ('python', 'go', 'php'):
    check(sys.executable, f'scripts/pack-{name}-sdk-artifacts.py', '--check')
for name in ('consolidated-upgrade', 'mcp-hub', 'model-center-v2'):
    check('node', f'scripts/check-{name}-sql.mjs')
for name in ('page-rhythm', 'page-header-family', 'overlay-migration'):
    check('node', f'ai-admin-front/scripts/check-{name}-contract.mjs')

# Maven reads all reactor POMs even with -pl. Build only the SDK sources in a
# clean directory so a running test suite and stale local classes cannot interfere.
modules = ('reachai-capability-sdk', 'reachai-spring-boot2-starter', 'reachai-workflow-jvm')
with tempfile.TemporaryDirectory(prefix='reachai-release-') as temp:
    build = Path(temp)
    for pom in [ROOT / 'pom.xml', *ROOT.glob('*/pom.xml')]:
        target = build / pom.relative_to(ROOT)
        target.parent.mkdir(exist_ok=True)
        shutil.copyfile(pom, target)
    for module in modules:
        shutil.copytree(ROOT / module / 'src/main', build / module / 'src/main')
    if check(shutil.which('mvn') or 'mvn', '-B', '-ntp', '-q', '-f', str(build / 'pom.xml'),
             '-pl', ','.join(modules), 'package', '-Dmaven.test.skip=true'):
        check('node', 'scripts/pack-java-sdk-artifacts.mjs', '--check', str(build))

if failed:
    raise SystemExit('\n[release] Failed checks:\n' + '\n'.join(failed))
print('\n[release] SDK artifacts, SQL and page contracts passed')
