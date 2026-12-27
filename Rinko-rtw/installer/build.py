"""Create offline Fabric kits and lazy web modules from local release artifacts."""
import base64
from hashlib import sha256
from io import BytesIO
import json
import os
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile, ZipInfo, ZIP_STORED

here = Path(__file__).resolve().parent
root = here.parent.parent
build = here.parent / "build/dev"
source = build / "installer"
csc = Path(os.environ.get("WINDIR", "C:/Windows")) / "Microsoft.NET/Framework64/v4.0.30319/csc.exe"
refs = ["System.Windows.Forms", "System.Drawing", "System.Runtime.Serialization", "System.IO.Compression", "System.IO.Compression.FileSystem"]


def compile_cs(output, sources, gui=True):
    subprocess.run([csc, "/nologo", "/target:" + ("winexe" if gui else "exe"),
                    "/optimize+", "/reference:System.Xaml.dll",
                    *["/reference:" + str(csc.parent/"WPF"/(lib+".dll")) for lib in ("WindowsBase","PresentationCore","PresentationFramework")],
                    "/resource:" + str(here / "Window.xaml") + ",window.xaml", "/main:" + ("Installer" if gui else "Tests"), "/codepage:65001", "/out:" + str(output),
                    *["/reference:" + lib + ".dll" for lib in refs], here / "Setup.cs",
                    here / "Launchers.cs", here / "Profiles.cs",
                    "/resource:" + str(here / "fabric-profile.json") + ",fabric.json", *sources], check=True)


def mod(path, key, version):
    with ZipFile(path) as jar:
        info = json.loads(jar.read("fabric.mod.json"))
        if jar.testzip() or info["id"] != key or info["version"] != version:
            raise ValueError("Wrong mod or version: " + str(path))
    return path.read_bytes()


def setup_archive(version, mods):
    folder = source / version
    folder.mkdir(parents=True, exist_ok=True)
    catalog = folder / "Catalog.cs"
    catalog.write_text(
        'using System.Collections.Generic;\nstatic class Catalog {\n'
        '    internal const string Version = ' + json.dumps(version) + ';\n'
        '    internal static readonly Dictionary<string,string> Files = new Dictionary<string,string> {\n' +
        ''.join('        {' + json.dumps(name) + ', "' + sha256(data).hexdigest() + '"},\n'
                for name, data in mods.items()) + '    };\n}\n', encoding="utf-8")
    exe = folder / "Rinko-Setup.exe"
    compile_cs(exe, [here / "Window.cs", catalog])
    path = build / ("Rinko-Fabric-1.21.1-" + version + ".zip")
    with ZipFile(path, "w", compression=ZIP_STORED) as archive:
        for name, data in mods.items():
            archive.writestr(ZipInfo("mods/" + name), data)
        archive.writestr(ZipInfo(exe.name), exe.read_bytes())
        archive.writestr(ZipInfo("README.txt"), (here / "README.txt").read_bytes())
        archive.writestr(ZipInfo("licenses/LICENSE"), (here.parent / "package/LICENSE").read_bytes())
        avatar = root / ("avatar" if (root / "avatar").is_dir() else "Byakushiki-Avatar")
        archive.writestr(ZipInfo("licenses/THIRD-PARTY-NOTICES.txt"), (avatar / "THIRD-PARTY-NOTICES.txt").read_bytes())
        with ZipFile(BytesIO(next(v for k,v in mods.items() if k.startswith("fabric-api-")))) as api:
            archive.writestr(ZipInfo("licenses/LICENSE-fabric-api"), api.read("LICENSE-fabric-api"))
        # Fixed-size, uncompressed, final entry. Only its colors and two CRCs
        # change when the panel exports the active Rintawa palette.
        archive.writestr(ZipInfo("Rinko.theme"), b"R1|A" + b"|000000"*12)
    return path


def panel_app(releases):
    """Build a single Windows setup with local, immutable versions of the mods."""
    assets = source / "embedded"
    assets.mkdir(parents=True, exist_ok=True)
    resources = {}
    versions = []
    for version, mods in releases:
        rows = []
        for name, blob in mods.items():
            digest = sha256(blob).hexdigest()
            if digest not in resources:
                file = assets / digest
                file.write_bytes(blob)
                resources[digest] = "/resource:" + str(file) + ",jar." + digest
            rows.append('{' + json.dumps(name) + ', "' + digest + '"}')
        versions.append('{' + json.dumps(version) + ', new Dictionary<string,string> {' + ','.join(rows) + '}}')
    catalog = assets / "Catalog.cs"
    catalog.write_text(
        'using System.Collections.Generic;\nstatic class Catalog {\n'
        '    internal static string Version = ' + json.dumps(releases[0][0]) + ';\n'
        '    internal static readonly Dictionary<string,Dictionary<string,string>> Releases = '
        'new Dictionary<string,Dictionary<string,string>> {\n' + ',\n'.join(versions) + '};\n'
        '    internal static Dictionary<string,string> Files { get { return Releases[Version]; } }\n'
        '}\n', encoding="utf-8")
    compile_cs(build / "Rinko-Setup.exe", ["/define:PANEL", here / "PanelHost.cs", here / "RemoteJar.cs",
               here / "Window.cs", catalog, *resources.values()])


def build_catalog():
    conf = dict(re.findall(r"^(\w+)=(\S+)", (root / "Rinko/gradle.properties").read_text(), re.M))
    current = conf["mod_version"]
    base_version = conf["byakushiki_version"]
    api_version = conf["fabric_version"]
    api_name = "fabric-api-" + api_version + ".jar"
    gradle = Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle")
    cache = gradle / "caches/modules-2/files-2.1/net.fabricmc.fabric-api/fabric-api" / api_version
    api = os.environ.get("RINKO_FABRIC_API") or next(cache.glob("*/" + api_name), None)
    if not api:
        raise FileNotFoundError("Build Rinko first or set RINKO_FABRIC_API to " + api_name)
    base_name = "tungsten-bot-" + base_version + ".jar"
    base = Path(os.environ.get("RINKO_BYAKUSHIKI") or root / "tungsten-bot/build/libs" / base_name)
    common = {base_name: mod(base, "tungstenbot", base_version), api_name: mod(Path(api), "fabric-api", api_version)}
    versions = [(current, Path(os.environ.get("RINKO_RELEASE_JAR") or root / "Rinko/build/libs" / ("rinko-" + current + ".jar")))]
    for previous in ("0.2.83-hug.10", "0.2.83-hug.9", "0.2.83-hug.8", "0.2.83-hug.7"):
        previous_jar = root / "dist" / previous / ("rinko-" + previous + ".jar")
        if current != previous and previous_jar.is_file():
            versions.append((previous, previous_jar))

    catalog, modules, releases = [], {}, []
    def descriptor(name, data):
        # Shared ZIP prefixes and JARs are stored only once. Import them
        # on demand using the same bundle policy as the panel's JS.
        parts = []
        for start in range(0, len(data), 384 * 1024):
            chunk = data[start:start + 384 * 1024]
            key = sha256(chunk).hexdigest()
            parts.append(key)
            modules["web/payload-" + key + ".js"] = b'export default "' + base64.b64encode(chunk) + b'";'
        desc = dict(name=name, size=len(data), digest="sha256:" + sha256(data).hexdigest(), parts=parts)
        if name.endswith(".zip"):
            with ZipFile(BytesIO(data)) as z:
                info = z.getinfo("Rinko.theme")
                central = len(data) - 22 - 46 - len(info.filename)
                assert data[central:central+4] == b"PK\x01\x02" and info.compress_type == ZIP_STORED
                desc["theme"] = dict(start=info.header_offset, central=central, length=info.file_size)
        return desc

    for version, path in versions:
        jar = mod(path, "rinko", version)
        releases.append((version, {**common, path.name: jar}))
        kit = setup_archive(*releases[-1])
        catalog.append(dict(version=version, minecraft=conf["minecraft_version"],
                            zip=descriptor(kit.name, kit.read_bytes()), jar=descriptor(path.name, jar)))
    panel_app(releases)
    return catalog, modules


if __name__ == "__main__":
    print([v["zip"]["name"] for v in build_catalog()[0]])
