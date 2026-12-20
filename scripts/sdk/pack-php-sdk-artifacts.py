"""Package and verify the PHP SDK Composer artifact archive distributed by Control."""
import hashlib
import os
import json
import re
from pathlib import Path
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'sdks/php'
OUTPUT = ROOT / 'services/reachai-control-service/src/main/resources/ai-assist/artifacts/php-sdk'
VERSION = json.loads((SOURCE / 'composer.json').read_text(encoding='utf-8'))['version']
if not re.fullmatch(r'\d+\.\d+\.\d+', VERSION):
    raise ValueError('Invalid PHP SDK version')
NAME = f'reachai-php-sdk-{VERSION}.zip'
PREFIX = 'reachai-php/'
EXECUTABLE = {'bin/reachai'}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def inputs():
    files = [SOURCE / name for name in ('composer.json', 'README.md', 'LICENSE', 'autoload.php', 'bin/reachai', 'config/reachai.php')]
    files.extend(SOURCE.glob('src/**/*.php'))
    return sorted(files, key=lambda path: path.relative_to(SOURCE).as_posix())


def archive_bytes(path):
    data = path.read_bytes()
    # The 1.0.0 ZIP predates sdks/. Keep its README byte-identical.
    if VERSION == '1.0.0' and path == SOURCE / 'README.md':
        return data.replace(b'](../../docs/', b'](../docs/')
    return data


def source_digest():
    h = hashlib.sha256()
    for path in inputs():
        if path.is_symlink() or not path.is_file():
            raise ValueError(f'invalid SDK source: {path}')
        data = path.read_bytes()
        if b'\r\n' in data:
            raise ValueError(f'PHP SDK source must use LF line endings: {path}')
        h.update(f'{path.relative_to(SOURCE).as_posix()}\0{digest(data)}\0{len(data)}\n'.encode())
    data = Path(__file__).read_bytes().replace(b'\r\n', b'\n')
    h.update(f'@pack-script\0{digest(data)}\0{len(data)}\n'.encode())
    return h.hexdigest()


def verify():
    data = (OUTPUT / NAME).read_bytes()
    if digest(data) != (OUTPUT / f'{NAME}.sha256').read_text(encoding='ascii').strip():
        raise ValueError('PHP SDK archive digest mismatch')
    if source_digest() != (OUTPUT / f'{NAME}.source.sha256').read_text(encoding='ascii').strip():
        raise ValueError('PHP SDK packaged source is stale')
    expected = {PREFIX + path.relative_to(SOURCE).as_posix() for path in inputs()}
    with zipfile.ZipFile(OUTPUT / NAME) as archive:
        names = archive.namelist()
        if len(names) != len(expected) or set(names) != expected:
            raise ValueError('PHP SDK archive contents mismatch')
        for path in inputs():
            if archive.read(PREFIX + path.relative_to(SOURCE).as_posix()) != archive_bytes(path):
                raise ValueError('PHP SDK archive source mismatch')
    print(f'PHP SDK archive {digest(data)} source {source_digest()}')


if sys.argv[1:] == ['--check']:
    verify()
elif len(sys.argv) == 1:
    before = source_digest()
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(prefix='reachai-php-', suffix='.zip', dir=OUTPUT, delete=False) as temporary:
        temp_path = Path(temporary.name)
    try:
        with zipfile.ZipFile(temp_path, 'w', compression=zipfile.ZIP_STORED) as archive:
            for path in inputs():
                info = zipfile.ZipInfo(PREFIX + path.relative_to(SOURCE).as_posix(), (2020, 1, 1, 0, 0, 0))
                info.create_system = 3
                info.external_attr = (0o100755 if path.relative_to(SOURCE).as_posix() in EXECUTABLE else 0o100644) << 16
                archive.writestr(info, archive_bytes(path))
        if before != source_digest():
            raise ValueError('PHP SDK source changed during packaging')
        data = temp_path.read_bytes()
        os.replace(temp_path, OUTPUT / NAME)
        (OUTPUT / f'{NAME}.sha256').write_text(digest(data) + '\n', encoding='ascii', newline='\n')
        (OUTPUT / f'{NAME}.source.sha256').write_text(before + '\n', encoding='ascii', newline='\n')
        verify()
    finally:
        if temp_path.exists():
            temp_path.unlink()
else:
    raise SystemExit('usage: python scripts/sdk/pack-php-sdk-artifacts.py [--check]')
