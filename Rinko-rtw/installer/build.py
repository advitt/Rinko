"""Package Rinko JARs for the panel. Build the Windows installers separately."""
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
        # Standalone installations follow the system theme by default.
        archive.writestr(ZipInfo("Rinko.theme"), b"R1|A" + b"|000000"*12)
    return path


def panel_app(releases):
    """Build the Windows setup with offline versions and optional GitHub releases."""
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


def release_files():
    conf = dict(re.findall(r"^(\w+)=(\S+)", (root / "Rinko/gradle.properties").read_text(), re.M))
    current = conf["mod_version"]
    versions = [(current, Path(os.environ.get("RINKO_RELEASE_JAR") or root / "Rinko/build/libs" / ("rinko-" + current + ".jar")))]
    for previous in ("0.2.83-hug.10", "0.2.83-hug.9", "0.2.83-hug.8", "0.2.83-hug.7"):
        previous_jar = root / "dist" / previous / ("rinko-" + previous + ".jar")
        if current != previous and previous_jar.is_file():
            versions.append((previous, previous_jar))

    return conf, versions


def build_catalog():
    """The RTW contains only Rinko JARs, never the base, API or Windows binaries."""
    conf, versions = release_files()
    catalog, modules = [], {}
    for version, path in versions:
        data = mod(path, "rinko", version)
        parts = []
        for start in range(0, len(data), 384 * 1024):
            chunk = data[start:start + 384 * 1024]
            key = sha256(chunk).hexdigest()
            parts.append(key)
            modules["web/payload-" + key + ".js"] = b'export default "' + base64.b64encode(chunk) + b'";'
        jar = dict(name=path.name, size=len(data), digest="sha256:" + sha256(data).hexdigest(), parts=parts)
        catalog.append(dict(version=version, minecraft=conf["minecraft_version"], jar=jar))
    return catalog, modules


def build_windows():
    conf, versions = release_files()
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
    releases = [(version, {**common, path.name: mod(path, "rinko", version)}) for version, path in versions]
    panel_app(releases)
    return setup_archive(*releases[0])


if __name__ == "__main__":
    print(build_windows())
