from pathlib import Path
import sys
import html
import json
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

root = Path(__file__).resolve().parent
package = root / "package"
build = root / (sys.argv[1] if len(sys.argv) > 1 else "build")
entries = {path.relative_to(package).as_posix(): path
           for path in package.rglob("*") if path.is_file()}
entries.update({"backend.wasm": build / "backend.wasm", "web/main.js": build / "main.js"})

catalog = []
if build.name == "dev":
    from installer.build import build_catalog
    catalog, modules = build_catalog()
    entries.update(modules)

artifact = build / "minecraft.rtw"
temporary = artifact.with_suffix(".tmp")
with ZipFile(temporary, "w") as archive:
    for name, path in sorted(entries.items()):
        entry = ZipInfo(name)
        entry.create_system = 3
        entry.external_attr = 0o100644 << 16
        data = path if isinstance(path, bytes) else path.read_bytes()
        if name == "manifest.toml" and build.name == "dev":
            data = data.replace(b'version = "0.1.0-alpha"', b'version = "0.2.17"')
        if name == "web/index.html":
            data = data.replace(b'__RINKO_VERSION__', b'0.2.17' if build.name == "dev" else b'0.1.0-alpha')
            data = data.replace(b'__RINKO_CATALOG__', html.escape(json.dumps(catalog, separators=(",", ":"))).encode())
        archive.writestr(entry, data, compress_type=ZIP_DEFLATED)
temporary.replace(artifact)
# Retain the internal package path for existing templates and scripts.
(build / "Rinko.rtw").write_bytes(artifact.read_bytes())
print(artifact)
