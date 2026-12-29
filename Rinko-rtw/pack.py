from pathlib import Path
import sys
import re
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

root = Path(__file__).resolve().parent
package = root / "package"
version = re.search(r'const PANEL_VERSION: &str = "(\d+\.\d+\.\d+)";',
                    (root / "src/releases.rs").read_text(encoding="utf-8"))[1].encode("ascii")
build = root / (sys.argv[1] if len(sys.argv) > 1 else "build")
entries = {path.relative_to(package).as_posix(): path
           for path in package.rglob("*") if path.is_file()}
entries.update({"backend.wasm": build / "backend.wasm", "web/main.js": build / "main.js"})

hub = build.name == "hub"
dev = build.name == "dev" or hub
if dev:
    from installer.build import desktop_files
    # Lazy bundle modules are loaded only on explicit download, through
    # Rintawa's asset store. No executable is opened by the web panel.
    setup_version, installers = desktop_files(reuse=hub)
    entries.update(installers)
    entries["web/index.html"] = entries["web/index.html"].read_bytes().replace(
        b'__SETUP_VERSION__', setup_version.encode("ascii"))

artifact = build / "minecraft.rtw"
temporary = artifact.with_suffix(".tmp")
with ZipFile(temporary, "w") as archive:
    for name, path in sorted(entries.items()):
        entry = ZipInfo(name)
        entry.create_system = 3
        entry.external_attr = 0o100644 << 16
        data = path if isinstance(path, bytes) else path.read_bytes()
        if name == "manifest.toml" and dev:
            data = data.replace(b'version = "0.1.0-alpha"', b'version = "' + version + b'"')
        if name == "manifest.toml" and not dev:
            data = data.replace(b', "artifact-import"', b'')
        if name == "manifest.toml" and (hub or not dev):
            # Only the full dev panel includes the folder installation backend.
            data = data.replace(b', "file-access"', b'')
        if name == "web/index.html" and hub:
            start = data.index(b'      <button id="open-installer"')
            end = data.index(b'      <progress id="download-progress"', start)
            data = data[:start] + data[end:]
            data = b"".join(line for line in data.splitlines(keepends=True) if b'data-i18n="guideFolder"' not in line)
        if name == "web/index.html":
            data = data.replace(b'__RINKO_VERSION__', version if dev else b'0.1.0-alpha')
        archive.writestr(entry, data, compress_type=ZIP_DEFLATED)
temporary.replace(artifact)
# Retain the internal package path for existing templates and scripts.
(build / "Rinko.rtw").write_bytes(artifact.read_bytes())
print(artifact)
