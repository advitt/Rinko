"""Generate a versioned vanilla block catalog for the dev RTW policy."""

import json
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile
from urllib.request import urlopen

root = Path(__file__).resolve().parent
version = "1.21.1"
with tempfile.TemporaryDirectory() as directory:
    output = subprocess.check_output(
        ["npm.cmd", "pack", "minecraft-data@3.119.0", "--json"], cwd=directory
    )
    package = Path(directory) / json.loads(output)[0]["filename"]
    with tarfile.open(package) as archive:
        prefix = "package/minecraft-data/data/"
        paths = json.load(archive.extractfile(prefix + "dataPaths.json"))
        blocks = json.load(archive.extractfile(prefix + paths["pc"][version]["blocks"] + "/blocks.json"))

assets = Path(os.environ["APPDATA"]) / ".minecraft/assets"
index = json.loads((assets / "indexes/1.21.json").read_text(encoding="utf-8"))
digest = index["objects"]["minecraft/lang/ru_ru.json"]["hash"]
translation = assets / "objects" / digest[:2] / digest
if translation.is_file():
    russian = json.loads(translation.read_bytes())
else:
    with urlopen(f"https://resources.download.minecraft.net/{digest[:2]}/{digest}", timeout=20) as response:
        russian = json.load(response)

catalog = [
    [f"minecraft:{block['name']}", block["displayName"], russian.get(f"block.minecraft.{block['name']}", "")]
    for block in blocks
]
target = root / "build/dev/policy-src/crates/narrative-policy/src/block-catalog.json"
target.write_text(json.dumps(catalog, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
