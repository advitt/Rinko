"""Add the dev Minecraft package to the stock rtwKit TextRoleplay template."""

import hashlib
from contextlib import closing
from io import BytesIO
import json
from pathlib import Path
import sqlite3
import tempfile
import tomllib
import uuid
from zipfile import ZIP_DEFLATED, ZipFile

root = Path(__file__).resolve().parent
stock = root.parent / "references/rtwKit-dev/native-dev-artifacts/TextRoleplay.rtw"
build = root / "build/dev"
package = build / "minecraft.rtw"
output = build / "text-roleplay-minecraft-dev.rtw"
artifact_path = "extensions/minecraft.rtw"
events = root.parent / "references/rtwKit-events/packages/events/build/events.rtw"
events_data = events.read_bytes()
events_digest = "sha256:" + hashlib.sha256(events_data).hexdigest()
with ZipFile(BytesIO(events_data)) as z:
    events_manifest = tomllib.loads(z.read("manifest.toml").decode())
    events_schema = next(prop["schema"] for prop in json.loads(z.read("world-portability.json"))["properties"]
                         if prop["key"] == "rintawa.events.admission@1")
if events_manifest["id"] != "rintawa.rtwkit.events":
    raise ValueError("Expected the rtwKit External Events package")
profile_spec = json.loads((root / "dev-profile.json").read_text(encoding="utf-8"))


def chat_with_presence(data):
    web = build / "chat-web"
    if not (web / "index.html").is_file():
        raise FileNotFoundError("Build the dev Chat UI before packaging")
    result = BytesIO()
    with ZipFile(BytesIO(data)) as source, ZipFile(result, "w", ZIP_DEFLATED) as destination:
        manifest = tomllib.loads(source.read("manifest.toml").decode())
        version = manifest["version"] + "+rinko.1"
        for entry in source.infolist():
            if entry.filename.startswith("web/"):
                continue
            contents = source.read(entry)
            if entry.filename == "manifest.toml":
                old = f'version = "{manifest["version"]}"'
                contents = contents.decode().replace(old, f'version = "{version}"', 1).encode()
            destination.writestr(entry, contents)
        for path in sorted(web.rglob("*")):
            if path.is_file():
                destination.write(path, f"web/{path.relative_to(web).as_posix()}")
    return version, result.getvalue()


def policy_with_minecraft(data):
    result = BytesIO()
    with ZipFile(BytesIO(data)) as source, ZipFile(result, "w", ZIP_DEFLATED) as destination:
        manifest = tomllib.loads(source.read("manifest.toml").decode())
        version = manifest["version"] + "+rinko.4"
        for entry in source.infolist():
            contents = source.read(entry)
            if entry.filename == "backend.wasm":
                contents = (build / "policy.wasm").read_bytes()
            elif entry.filename == "manifest.toml":
                old = f'version = "{manifest["version"]}"'
                contents = contents.decode().replace(old, f'version = "{version}"', 1).encode()
            destination.writestr(entry, contents)
    return version, result.getvalue()


def minecraft_seed(data):
    with tempfile.TemporaryDirectory() as temporary:
        path = Path(temporary) / "seed.sqlite"
        path.write_bytes(data)
        with closing(sqlite3.connect(path)) as database:
            database.execute("PRAGMA foreign_keys=ON")
            with database:
                update_admissions(database)
                add_minecraft_profile(database)
        return path.read_bytes()


def update_admissions(database):
    owner = uuid.UUID("d855f299-69ac-44a6-85b3-60145af62bdd").bytes
    acl = {"revision": "1", "entries": [
        {"subject": {"instanceId": "minecraft", "componentId": "panel"},
         "operations": ["subscribe", "unsubscribe", "publish"]},
        {"subject": {"instanceId": "execution", "componentId": "backend"},
         "operations": ["collect", "revalidate"]},
    ]}
    database.execute("INSERT INTO property_registry(name,version,schema) VALUES(?,1,?)",
                     ("rintawa.events.admission", json.dumps(events_schema, separators=(",", ":"), sort_keys=True)))
    database.execute("INSERT INTO properties(item,name,version,data) VALUES(?,?,1,?)",
                     (owner, "rintawa.events.admission", json.dumps(acl)))
    for name, operations in (
        ("rintawa.chat.admission", ["allocate", "begin-attributed-append"]),
        ("rintawa.execution.admission", ["begin"]),
    ):
        rows = database.execute(
            "SELECT item, data FROM properties WHERE name = ? AND version = 1", (name,)
        ).fetchall()
        [(item, value)] = rows
        acl = json.loads(value)
        acl["entries"].append({
            "subject": {"instanceId": "minecraft", "componentId": "panel"},
            "operations": operations,
        })
        database.execute(
            "UPDATE properties SET data = ? WHERE item = ? AND name = ? AND version = 1",
            (json.dumps(acl), item, name),
        )


def add_minecraft_profile(database):
    stock_id = uuid.UUID(profile_spec["stockProfileId"]).bytes
    minecraft_id = uuid.UUID(profile_spec["profileId"]).bytes
    key = "rintawa.execution.profile"
    (data,) = database.execute(
        "SELECT data FROM properties WHERE item = ? AND name = ? AND version = 2",
        (stock_id, key),
    ).fetchone()
    profile = json.loads(data)
    profile["bindings"].append({
        "key": "events", "effect": "read", "operations": ["collect", "revalidate"],
        "target": {"instanceId": "events", "componentId": "backend",
                   "point": "rintawa/execution-call/v1", "contract": {"id": "rintawa.events", "version": 1}},
        "inputSchema": "rintawa.context.request@1", "outputSchema": "rintawa.context.result@1",
    })
    for binding in profile_spec["bindings"]:
        profile["bindings"].append({
            **binding,
            "target": {
                "instanceId": "minecraft", "componentId": "backend",
                "point": "rintawa/execution-call/v1",
                "contract": {"id": "dev.rinko.minecraft.actions", "version": 1},
            },
            "inputSchema": "dev.rinko.minecraft.request@1",
            "outputSchema": "dev.rinko.minecraft.result@1",
        })
    database.execute("INSERT INTO items(id,type,subject,object) VALUES(?,1,NULL,NULL)", (minecraft_id,))
    database.execute(
        "INSERT INTO properties(item,name,version,data) VALUES(?,?,2,?)",
        (minecraft_id, key, json.dumps(profile)),
    )

data = package.read_bytes()
digest = "sha256:" + hashlib.sha256(data).hexdigest()
with ZipFile(package) as archive:
    manifest = tomllib.loads(archive.read("manifest.toml").decode())

with ZipFile(stock) as source:
    template = json.loads(source.read("template.json"))
    template["name"] = "Text Roleplay + Minecraft (Dev)"
    template["components"].append({
        "slot": "events", "artifact": events_digest, "enabled": True,
        "packageId": events_manifest["id"], "version": events_manifest["version"],
    })
    template["artifacts"].append({"digest": events_digest, "path": "extensions/events.rtw"})
    template["composition"]["requestedGrants"].append({
        "slot": "events", "componentId": "backend", "permission": "background-task",
    })
    template["components"].append({
        "slot": "minecraft", "artifact": digest, "enabled": True,
        "packageId": manifest["id"], "version": manifest["version"],
    })
    template["artifacts"].append({"digest": digest, "path": artifact_path})
    template["composition"]["preferredProviders"].append({
        "contractId": "dev.rinko.minecraft.actions", "contractVersion": 1,
        "provider": {"slot": "minecraft", "componentId": "backend"},
    })
    chat = next(slot for slot in template["components"] if slot["slot"] == "chat")
    chat_artifact = next(item for item in template["artifacts"] if item["digest"] == chat["artifact"])
    chat_path = chat_artifact["path"]
    chat["version"], chat_data = chat_with_presence(source.read(chat_path))
    chat["artifact"] = chat_artifact["digest"] = "sha256:" + hashlib.sha256(chat_data).hexdigest()
    policy = next(slot for slot in template["components"] if slot["slot"] == "narrative-policy")
    policy_artifact = next(item for item in template["artifacts"] if item["digest"] == policy["artifact"])
    policy_path = policy_artifact["path"]
    policy["version"], policy_data = policy_with_minecraft(source.read(policy_path))
    policy["artifact"] = policy_artifact["digest"] = "sha256:" + hashlib.sha256(policy_data).hexdigest()
    replacements = {chat_path: chat_data, policy_path: policy_data}
    grants = template["composition"]["requestedGrants"]
    for component in manifest["components"]:
        for permission in component.get("permissions", {}).get("runtime", []):
            grants.append({
                "slot": "minecraft", "componentId": component["id"],
                "permission": permission,
            })

    temporary = output.with_suffix(".tmp")
    try:
        with ZipFile(temporary, "w", compression=ZIP_DEFLATED) as archive:
            for entry in source.infolist():
                if entry.filename == "template.json":
                    continue
                contents = replacements[entry.filename] if entry.filename in replacements else source.read(entry)
                if entry.filename == template["seed"]:
                    contents = minecraft_seed(contents)
                archive.writestr(entry, contents)
            archive.writestr("template.json", json.dumps(template, ensure_ascii=False))
            archive.writestr(artifact_path, data)
            archive.writestr("extensions/events.rtw", events_data)
        temporary.replace(output)
    finally:
        temporary.unlink(missing_ok=True)

print(output)
