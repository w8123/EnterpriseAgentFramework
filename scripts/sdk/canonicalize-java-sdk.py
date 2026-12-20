"""Keep SDK downloads byte-identical across Maven builds on Windows and Linux."""
from io import BytesIO
import sys
from zipfile import ZipFile, ZipInfo


class MavenEntry(ZipInfo):
    def _encodeFilenameFlags(self):
        # Maven sets the UTF-8 flag even for ASCII entry names.
        return self.filename.encode("utf-8"), self.flag_bits | 0x800


def distribution(artifact, version, data):
    prefix = f"META-INF/maven/com.enterprise.ai/{artifact}/"
    result = BytesIO()
    with ZipFile(BytesIO(data)) as source, ZipFile(result, "w") as target:
        for entry in source.infolist():
            content = source.read(entry)
            if version == "1.0.0" and entry.filename == prefix + "pom.xml":
                # The original parent was the default ../pom.xml. This hint is
                # local to this checkout and absent from the published descriptor.
                content = content.replace(b"        <relativePath>../../../pom.xml</relativePath>\n", b"")
            elif entry.filename == prefix + "pom.properties":
                # Maven writes host line endings. The published SDKs use CRLF for this entry.
                content = content.replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
            item = MavenEntry(entry.filename, entry.date_time)
            item.compress_type = entry.compress_type
            item.external_attr = entry.external_attr
            item.create_system = entry.create_system
            item.create_version = entry.create_version
            item.extract_version = entry.extract_version
            target.writestr(item, content)
    return result.getvalue()


if __name__ == "__main__":
    artifact, version = sys.argv[1:]
    sys.stdout.buffer.write(distribution(artifact, version, sys.stdin.buffer.read()))
