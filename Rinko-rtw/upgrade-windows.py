"""Migrate the stopped Rinko Windows profile without modifying the original."""
import json
import os
from pathlib import Path
import runpy
import shutil
import sqlite3
import subprocess
import tempfile
import tomllib
import uuid
from zipfile import ZipFile
from contextlib import closing
from chat_admission import upgrade_chat

root = Path(__file__).resolve().parent
kit = root.parent / "references/rtwKit-fc5566e"
artifacts = kit / "native-dev-artifacts"
build = root / "build/dev"
source = build / "home-windows-e4912ac"
if not (source / ".minecraft-world").is_file():
    source = build / "home-windows-motion"
destination = build / "home-windows-fc5566e"
template = build / "text-roleplay-minecraft-dev.rtw"
core = Path(os.environ.get("RINTAWA_BINARY") or Path(os.environ["LOCALAPPDATA"]) / "Programs/Rintawa/rintawa.exe").resolve()


def stopped():
    check = subprocess.run(["powershell.exe", "-NoProfile", "-Command",
        "$ErrorActionPreference='Stop'; if (Get-CimInstance Win32_Process -Filter \"Name='rintawa.exe'\" "
        "| Where-Object { $_.CommandLine -match 'home-windows-(motion|e4912ac)' }) { exit 1 }"])
    if check.returncode:
        raise RuntimeError("Close the previous Rinko instance of Rintawa before migrating.")


def upgrade_optional_fields(database):
    # These two upstream packages added optional fields without changing
    # the schema number. Accept only that exact additive change on the copy.
    for slug, key, field in (
        ("chat", "rintawa.chat.conversation@2", "trash"),
        ("world-atlas", "rintawa.world-atlas.location@1", "background"),
    ):
        name, version = key.split("@")
        row = database.execute("SELECT schema FROM property_registry WHERE name=? AND version=?",
                               (name, int(version))).fetchone()
        if not row:
            continue
        with ZipFile(artifacts / (slug + ".rtw")) as archive:
            props = json.loads(archive.read("world-portability.json"))["properties"]
        [new] = [p["schema"] for p in props if p["key"] == key and p["componentId"] == "backend"]
        old = json.loads(row[0])
        if old == new:
            continue
        expected = dict(new, properties={k:v for k,v in new["properties"].items() if k != field})
        if field in new.get("required", []) or old != expected:
            raise ValueError("Unsupported schema change: " + name)
        # Definitions are immutable. Re-register only the known compatible
        # definition inside the transaction, keeping all values byte-for-byte.
        pair = (name, int(version))
        database.execute("CREATE TEMP TABLE preserved AS SELECT item,name,version,data "
                         "FROM properties WHERE name=? AND version=?", pair)
        database.execute("DELETE FROM properties WHERE name=? AND version=?", pair)
        database.execute("DELETE FROM property_registry WHERE name=? AND version=?", pair)
        database.execute("INSERT INTO property_registry(name,version,schema) VALUES (?,?,?)",
                         (*pair, json.dumps(new, sort_keys=True, separators=(",", ":"))))
        database.execute("INSERT INTO properties(item,name,version,data) SELECT * FROM preserved")
        if database.execute("SELECT * FROM preserved EXCEPT SELECT item,name,version,data "
                            "FROM properties WHERE name=? AND version=?", pair).fetchone():
            raise RuntimeError("Property data changed: " + name)
        database.execute("DROP TABLE preserved")


def migrate(stage):
    # Use the pinned kit's manifest checks and approval reconciliation on the copy.
    tools = runpy.run_path(str(kit / "scripts/local-run.py"))
    digest = tools["digest"]
    manifest = tools["package_manifest"]
    def cli(*args):
        subprocess.run([core, "--home", stage, *args], check=True, stdout=subprocess.DEVNULL)

    stopped()
    if any(p.is_symlink() or getattr(p, "is_junction", lambda: False)() for p in source.rglob("*")):
        raise RuntimeError("Unexpected link in the old profile")
    shutil.copytree(source, stage)
    stopped()
    world = str(uuid.UUID((stage / ".minecraft-world").read_text().strip()))
    if not (stage / "worlds" / world / "composition.toml").is_file():
        raise RuntimeError("Missing original Minecraft world")
    for db in (stage / "worlds").glob("*/world.sqlite"):
        if digest(db) != digest(source / db.relative_to(stage)):
            raise RuntimeError("World changed during copy")
        connection = sqlite3.connect(db.as_uri() + "?mode=ro", uri=True)
        try:
            if connection.execute("PRAGMA quick_check").fetchall() != [("ok",)]:
                raise RuntimeError("World database check failed")
        finally:
            connection.close()

    replacements = {}
    def store(package):
        cli("package-install", package)
        replacements[manifest(package)["id"]] = digest(package)

    for slug in ("web-runtime", "web-ui", "settings-ui", "package-manager", "ai-provider"):
        store(artifacts / (slug + ".rtw"))
    cli("package-install", template)
    # The Minecraft template contains patched Chat and policy packages.
    with ZipFile(template) as archive, tempfile.TemporaryDirectory(dir=build) as temp:
        package = Path(temp) / "component.rtw"
        for item in json.loads(archive.read("template.json"))["artifacts"]:
            package.write_bytes(archive.read(item["path"]))
            if digest(package) != item["digest"]:
                raise RuntimeError("Template component digest mismatch")
            store(package)
    if replacements["rintawa.rtwkit.ai-provider"] != digest(artifacts / "ai-provider.rtw"):
        raise RuntimeError("Mismatched AI provider")

    grants = []
    profiles = list((stage / "profiles").glob("*.toml")) + [stage / "worlds" / world / "composition.toml"]
    for profile in profiles:
        for row in tomllib.loads(profile.read_text(encoding="utf-8")).get("activations", []):
            subject = row["subject"]
            if subject not in replacements:
                continue
            def stored(key):
                return manifest(stage / "artifacts/sha256" / (key.removeprefix("sha256:") + ".rtw"))
            for component in tools["new_ui_background_components"](stored(row["artifact"]), stored(replacements[subject])):
                grants.append((row["instance-id"], component, row["scope-id"]))
        tools["refresh_profile"](profile, stage, replacements)
    for instance, component, scope in grants:
        cli("grant-runtime", instance, component, "background-task", "--scope", scope)
    # Only migrate the Rinko World designated by our original launcher.
    folder = stage / "worlds" / world
    composition = tomllib.loads((folder / "composition.toml").read_text(encoding="utf-8"))
    owners = {row["subject"]: row["instance-id"] for row in composition["activations"]}
    if "dev.rinko.minecraft" in owners:
        with closing(sqlite3.connect((folder / "world.sqlite").as_uri() + "?mode=rw", uri=True)) as db:
            db.execute("PRAGMA foreign_keys=ON")
            with db:
                db.execute("BEGIN IMMEDIATE")
                upgrade_optional_fields(db)
                upgrade_chat(db, owners["rintawa.rtwkit.execution"])
                if db.execute("PRAGMA foreign_key_check").fetchone() or db.execute("PRAGMA quick_check").fetchall() != [("ok",)]:
                    raise RuntimeError("Migrated world database check failed")
    cli("run", "--once")
    for path in profiles:
        before = tomllib.loads((source / path.relative_to(stage)).read_text(encoding="utf-8"))
        after = tomllib.loads(path.read_text(encoding="utf-8"))
        if before.get("preferences") != after.get("preferences"):
            raise RuntimeError("Preferences changed during migration")
        for old in before.get("activations", []):
            expected = dict(old, artifact=replacements.get(old["subject"], old["artifact"]))
            if expected not in after.get("activations", []):
                raise RuntimeError("Missing or changed activation: " + old["subject"])
    for folder in ("credentials", "assets"):
        for path in (source / folder).rglob("*"):
            if path.is_file() and digest(path) != digest(stage / path.relative_to(source)):
                raise RuntimeError("Copied profile data did not match: " + folder)
    stopped()
    print("Verified Rinko world", world, "with", len(replacements), "packages.")


if __name__ == "__main__":
    if destination.exists():
        raise FileExistsError(destination)
    with tempfile.TemporaryDirectory(dir=build) as work:
        stage = Path(work) / "home"
        migrate(stage)
        stage.rename(destination)
