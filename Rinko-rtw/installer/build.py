"""Build the Windows and Linux installers and standalone Windows Fabric bundle."""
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
        if key == "rinko" and "byakushiki" not in info.get("depends", {}):
            raise ValueError("Rinko must depend on byakushiki: " + str(path))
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


def online_app():
    """Installer for the panel. No JARs or local Gradle checkout required."""
    exe = build / "Rinko-Setup-Web.exe"
    compile_cs(exe, ["/define:ONLINE", here / "PanelHost.cs", here / "Window.cs", here / "RemoteJar.cs", here / "Online.cs",
                     "/resource:" + str(here.parent / "package/LICENSE") + ",LICENSE"])
    return exe



# The desktop programs contain no mod JARs. Build the Swing application once
# on the packaging machine. It runs on Linux with a graphical Java 8+ runtime.
def linux_app():
    import shutil
    import tempfile
    import urllib.request
    libs = source / "java-libs"
    libs.mkdir(parents=True, exist_ok=True)
    dependencies = [
        ("com.google.code.gson", "gson", "2.11.0", "57928d6e5a6edeb2abd3770a8f95ba44dce45f3b23b7a9dc2b309c581552a78b"),
        ("com.formdev", "flatlaf", "3.6.2", "32c79dee6d51341a3f8603598415841b4461fe535de2c34bcc8ee40e91e72267"),
    ]
    jars = []
    for group, artifact, version, checksum in dependencies:
        name = artifact + "-" + version + ".jar"
        path = libs / name
        if not path.exists():
            cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
            local = next((cache/group/artifact/version).glob("*/" + name), None)
            if local:
                shutil.copyfile(local, path)
            else:
                url = "https://repo.maven.apache.org/maven2/" + "/".join((group.replace(".", "/"), artifact, version, name))
                with urllib.request.urlopen(url, timeout=30) as response:
                    data = response.read(2_000_000)
                if sha256(data).hexdigest() != checksum:
                    raise ValueError("Bad installer dependency " + name)
                path.write_bytes(data)
        if sha256(path.read_bytes()).hexdigest() != checksum:
            raise ValueError("Wrong installer dependency " + name)
        jars.append(path)

    online = (here / "Online.cs").read_text(encoding="utf-8")
    constants = dict(re.findall(r'const string (\w+)="([^"]+)"', online))
    port = re.search(r'const int Port=(\d+)', (here/"PanelHost.cs").read_text(encoding="utf-8"))[1]
    catalog = "port=" + port + "\n"
    for name, prefix, version in [("rinko","Rinko","Default"),("byakushiki","Base","Base"),("fabric-api","Fabric","Fabric")]:
        catalog += name + ".version=" + constants[version+"Version"] + "\n"
        catalog += name + ".sha256=" + constants[prefix+"Digest"] + "\n"

    from zipfile import ZIP_DEFLATED
    destination = build/"Rinko-Setup-Linux.jar"
    with tempfile.TemporaryDirectory(dir=source) as work:
        out = Path(work)
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-cp", os.pathsep.join(map(str, jars)),
                        "-d", out, *sorted((here/"linux").glob("*.java"))], check=True)
        with ZipFile(out/"installer.jar","w") as archive:
            def add(name, data):
                archive.writestr(ZipInfo(name), data, compress_type=ZIP_DEFLATED)
            add("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\r\nMain-Class: rinko.Installer\r\n\r\n")
            add("catalog.properties", catalog.encode("ascii"))
            add("fabric-profile.json", (here/"fabric-profile.json").read_bytes())
            add("LICENSE", (here.parent/"package/LICENSE").read_bytes())
            add("META-INF/NOTICE", b"Includes Gson 2.11.0 (Google) and FlatLaf 3.6.2 (FormDev Software GmbH), Apache License 2.0. Native modules omitted.\n")
            for jar in jars:
                with ZipFile(jar) as lib:
                    for name in sorted(lib.namelist()):
                        if name == "META-INF/LICENSE":
                            add("META-INF/LICENSE-APACHE-2.0",lib.read(name))
                        elif name.startswith("com/") and "/natives/" not in name and not name.endswith("/"):
                            add(name, lib.read(name))
            for path in sorted((out/"rinko").glob("*.class")):
                add("rinko/"+path.name, path.read_bytes())
        (out/"installer.jar").replace(destination)
    return destination


def desktop_files(*, reuse=False):
    from base64 import b64encode
    build.mkdir(parents=True,exist_ok=True)
    result = {}
    expected = re.search(r'DefaultVersion="([^"]+)"', (here/"Online.cs").read_text(encoding="utf8"))[1]
    if reuse:
        windows, linux = build / "Rinko-Setup-Web.exe", build / "Rinko-Setup-Linux.jar"
    else:
        windows = Path(os.environ["RINKO_WINDOWS_INSTALLER"]) if "RINKO_WINDOWS_INSTALLER" in os.environ else online_app()
        linux = linux_app()
    for name, path, magic in [("windows", windows, b"MZ"), ("linux", linux, b"PK")]:
        data = path.read_bytes()
        if not data.startswith(magic):
            raise ValueError("Invalid desktop installer " + name)
        info = dict(size=len(data), digest="sha256:" + sha256(data).hexdigest(), base64=b64encode(data).decode("ascii"))
        result["web/" + name + "-installer.js"] = ("export default " + json.dumps(info) + ";\n").encode("ascii")
    return expected, result


def release_files():
    conf = dict(re.findall(r"^(\w+)=(\S+)", (root / "Rinko/gradle.properties").read_text(), re.M))
    current = conf["mod_version"]
    # Earlier releases require the retired Fabric ID and cannot use this base.
    current_jar = Path(os.environ.get("RINKO_RELEASE_JAR") or root / "Rinko/build/libs" / ("rinko-" + current + ".jar"))
    return conf, [(current, current_jar)]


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
    base_name = "byakushiki-" + base_version + ".jar"
    base = Path(os.environ.get("RINKO_BYAKUSHIKI") or root / "tungsten-bot/build/libs" / base_name)
    common = {base_name: mod(base, "byakushiki", base_version), api_name: mod(Path(api), "fabric-api", api_version)}
    releases = [(version, {**common, path.name: mod(path, "rinko", version)}) for version, path in versions]
    panel_app(releases)
    return setup_archive(*releases[0])


if __name__ == "__main__":
    print(build_windows())
