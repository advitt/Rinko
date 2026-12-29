"""Prepare the four assets of one stable Rinko update without publishing them."""
from hashlib import sha256
from pathlib import Path
import tomllib
from zipfile import ZipFile

from installer.tests.check_bundle import check

root = Path(__file__).resolve().parent / "build"
dev = root / "dev"
hub = root / "hub/Rinko.rtw"
full = dev / "Rinko.rtw"
windows = dev / "Rinko-Setup-Web.exe"
linux = dev / "Rinko-Setup-Linux.jar"

check(full, None, windows, linux, hub)
with ZipFile(full) as panel:
    manifest = tomllib.loads(panel.read("manifest.toml").decode())
    assert manifest["id"] == "dev.rinko.minecraft"
    version = manifest["version"]
    assert all(str(int(part)) == part for part in version.split(".")) and len(version.split(".")) == 3
out = root / "updates" / ("rtw-v" + version)
out.mkdir(parents=True, exist_ok=True)
for name, src in (("Rinko.rtw", hub), ("Rinko-full.rtw", full),
                  (windows.name, windows), (linux.name, linux)):
    data = src.read_bytes()
    if len(data) > 12 * 1024 * 1024:
        raise ValueError(f"Update exceeds the client limit: {name}")
    (out / name).write_bytes(data)
    print(sha256(data).hexdigest(), name)
print(out)
