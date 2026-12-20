"""Use the same C# and PHP downloads supplied to a project, isolated from SDK source builds."""
import argparse
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from xml.etree import ElementTree as XML
from zipfile import ZipFile

import sdk_release as sdk


def dotnet(tmp, package, version):
    # Avoid the repository's ProjectReference and a machine's cached package of the same version.
    project = sdk.ROOT / "sdks/dotnet/SampleOrders"
    app = tmp / "consumer"
    app.mkdir()
    shutil.copyfile(project / "Program.cs", app / "Program.cs")
    pom = XML.parse(project / "SampleOrders.csproj")
    ref = pom.find(".//ProjectReference")
    ref.tag = "PackageReference"
    ref.attrib = {"Include": "ReachAI.AspNetCore", "Version": f"[{version}]"}
    pom.write(app / "SampleOrders.csproj", encoding="utf-8")
    feed = tmp / "feed"
    feed.mkdir()
    shutil.copyfile(package, feed / package.name)
    subprocess.run(["dotnet", "restore", "--source", str(feed), "--packages", str(tmp / "packages")],
                   cwd=app, check=True)
    subprocess.run(["dotnet", "build", "-c", "Release", "--no-restore"], cwd=app, check=True)


def php(root, package):
    tmp = root / "vendor"
    with ZipFile(package) as z:
        for item in z.infolist():
            target = (tmp / item.filename).resolve()
            sdk.require(target.is_relative_to(tmp / "reachai-php") and not item.is_dir(),
                        f"Unexpected PHP package entry: {item.filename}")
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(z.read(item))
    vectors = Path("shared/ai-runtime-contract/src/main/resources/contracts/reachai-sdk-protocol-v1.vectors.json")
    (root / vectors).parent.mkdir(parents=True)
    shutil.copyfile(sdk.ROOT / vectors, root / vectors)
    shutil.copytree(sdk.ROOT / "sdks/php/tests", tmp / "reachai-php/tests")
    subprocess.run(["php", "tests/run.php"], cwd=tmp / "reachai-php", check=True)
    subprocess.run(["php", str(sdk.ROOT / "ai-admin-front/scripts/check-php-sdk-snippet.php"),
                    str(tmp / "reachai-php")], cwd=tmp, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("language", choices=("php", "csharp"))
    language = parser.parse_args().language
    index = sdk.load(sdk.ROOT / sdk.INDEX)
    sdk.validate(index)
    release = index[language][0]
    sdk.check_current(language, release, required=True)
    package = sdk.folder(language) / next(iter(release["sha256"]))
    with TemporaryDirectory(prefix="reachai-consumer-") as folder:
        tmp = Path(folder).resolve()
        if language == "csharp":
            dotnet(tmp, package, release["version"])
        else:
            php(tmp, package)
