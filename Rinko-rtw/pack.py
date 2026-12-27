from base64 import b64encode
from hashlib import sha256
import json
from pathlib import Path
import sys
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

root = Path(__file__).resolve().parent
package = root / "package"
build = root / (sys.argv[1] if len(sys.argv) > 1 else "build")
entries = {path.relative_to(package).as_posix(): path
           for path in package.rglob("*") if path.is_file()}
entries.update({"backend.wasm": build / "backend.wasm", "web/main.js": build / "main.js"})

if build.name == "dev":
    from installer.build import online_app
    exe = online_app().read_bytes()
    # The RTW iframe loads bundle modules, without fetch or filesystem access.
    # Saving the EXE uses the shell's normal, user-confirmed asset download.
    installer = {"size": len(exe), "digest": "sha256:" + sha256(exe).hexdigest(),
                 "base64": b64encode(exe).decode("ascii")}
    entries["web/windows-installer.js"] = ("export default " + json.dumps(installer) + ";\n").encode("ascii")

artifact = build / "minecraft.rtw"
temporary = artifact.with_suffix(".tmp")
with ZipFile(temporary, "w") as archive:
    for name, path in sorted(entries.items()):
        entry = ZipInfo(name)
        entry.create_system = 3
        entry.external_attr = 0o100644 << 16
        data = path if isinstance(path, bytes) else path.read_bytes()
        if name == "manifest.toml" and build.name == "dev":
            data = data.replace(b'version = "0.1.0-alpha"', b'version = "0.2.22"')
        if name == "web/index.html":
            data = data.replace(b'__RINKO_VERSION__', b'0.2.22' if build.name == "dev" else b'0.1.0-alpha')
        archive.writestr(entry, data, compress_type=ZIP_DEFLATED)
temporary.replace(artifact)
# Retain the internal package path for existing templates and scripts.
(build / "Rinko.rtw").write_bytes(artifact.read_bytes())
print(artifact)
