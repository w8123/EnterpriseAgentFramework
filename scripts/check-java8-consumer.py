"""Run a Boot 2.7 host on Java 8 using only the SDK downloads served by Control."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from xml.etree import ElementTree
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
artifacts = root / 'reachai-control-service/src/main/resources/ai-assist/artifacts/java-sdk'
version = '1.0.0-SNAPSHOT'
java8 = Path(os.environ.get('JAVA8_HOME', '')) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')
if not os.environ.get('JAVA8_HOME') or not java8.is_file():
    raise SystemExit('Set JAVA8_HOME to a Java 8 installation')

with tempfile.TemporaryDirectory(prefix='reachai-java8-') as temp:
    # Never resolve a locally installed reactor POM or a previously cached SNAPSHOT.
    repo = Path(temp) / 'repository'
    for artifact in ('reachai-capability-sdk', 'reachai-spring-boot2-starter'):
        destination = repo / 'com/enterprise/ai' / artifact / version
        destination.mkdir(parents=True)
        for extension in ('jar', 'pom'):
            name = f'{artifact}-{version}.{extension}'
            data = (artifacts / name).read_bytes()
            if hashlib.sha256(data).hexdigest() != (artifacts / f'{name}.sha256').read_text().strip():
                raise ValueError(f'Java SDK digest mismatch: {name}')
            if extension == 'pom':
                # The consumer's BOM can mask unwanted dependencies in a startup test.
                groups = {node.text.strip() for node in ElementTree.fromstring(data).findall(
                    './/{*}dependency/{*}groupId') if node.text}
                supplied = groups & {'org.springframework', 'org.springframework.boot', 'org.yaml'}
                if supplied:
                    raise ValueError(f'{name} must leave these dependencies to the host: {sorted(supplied)}')
            (destination / name).write_bytes(data)
        with ZipFile(destination / f'{artifact}-{version}.jar') as jar:
            for entry in jar.namelist():
                if entry.endswith('.class') and int.from_bytes(jar.read(entry)[6:8], 'big') > 52:
                    raise ValueError(f'Not Java 8 bytecode: {entry}')
    app = Path(temp) / 'orders'
    fixture = root / 'scripts/fixtures/java8-consumer'
    shutil.copytree(fixture / 'src', app / 'src')
    shutil.copyfile(fixture / 'pom.xml', app / 'pom.xml')
    subprocess.run([shutil.which('mvn') or 'mvn', '-B', '-ntp', '-nsu', f'-Dmaven.repo.local={repo}',
                    f'-Djvm={java8}', '-DfailIfNoTests=true', 'test'], cwd=app, check=True)
