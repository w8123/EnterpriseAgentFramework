"""Exercise the distributed Starter in a Java 8 / Boot 2 or Java 17 / Boot 3 application."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from xml.etree import ElementTree
from zipfile import ZipFile

root = Path(__file__).resolve().parents[2]
artifacts = root / 'services/reachai-control-service/src/main/resources/ai-assist/artifacts/java-sdk'
parser = argparse.ArgumentParser(description=__doc__)
host = parser.add_mutually_exclusive_group()
host.add_argument('--boot3', action='store_true', help='Use the platform Boot 3 line on Java 17')
host.add_argument('--boot21', action='store_true', help='Test Boot 2.1.7 / Spring 5.1.9 / Jackson 2.9.9 on Java 8')
parser.add_argument('--artifacts', type=Path, default=artifacts, help='Use an isolated set of distribution JARs, POMs and digests')
args = parser.parse_args()
boot3 = args.boot3
artifacts = args.artifacts
properties = ElementTree.parse(root / 'pom.xml').find('{*}properties')
version = properties.findtext('{*}reachai.sdk.version')
env = 'JAVA_HOME' if boot3 else 'JAVA8_HOME'
jvm = Path(os.environ.get(env, '')) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')
spec = '17' if boot3 else '1.8'
if not os.environ.get(env) or not jvm.is_file():
    raise SystemExit(f'Set {env} to a Java {spec} installation')

with tempfile.TemporaryDirectory(prefix='reachai-java-consumer-') as temp:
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
    pom = ElementTree.parse(fixture / 'pom.xml')
    if args.boot21:
        pom.find('{*}parent/{*}version').text = '2.1.7.RELEASE'
        # Boot 2.1.7 manages Jupiter 5.3.2, before the junit-jupiter aggregate artifact.
        ElementTree.SubElement(pom.find('{*}properties'), 'junit-jupiter.version').text = '5.8.2'
    if boot3:
        pom.find('{*}parent/{*}version').text = properties.findtext('{*}spring-boot.version')
        pom.find('{*}properties/{*}java.version').text = '17'
        pom.find('{*}properties/{*}maven.compiler.release').text = '17'
    ElementTree.register_namespace('', 'http://maven.apache.org/POM/4.0.0')
    pom.write(app / 'pom.xml', encoding='utf-8', xml_declaration=True)
    subprocess.run([shutil.which('mvn') or 'mvn', '-B', '-ntp', '-nsu', f'-Dmaven.repo.local={repo}',
                    f'-Dreachai.sdk.version={version}', f'-Dconsumer.java={spec}',
                    f"-Dconsumer.boot={pom.findtext('{*}parent/{*}version')}", f'-Djvm={jvm}',
                    '-DfailIfNoTests=true', 'test'], cwd=app, check=True)
