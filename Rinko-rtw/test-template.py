"""Build a local Text Roleplay variant that includes the Minecraft panel."""

import argparse
from hashlib import sha256
import json
from pathlib import Path
import tomllib
from io import BytesIO
from zipfile import ZIP_STORED, ZipFile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("text_roleplay", type=Path, help="Source Text Roleplay .rtw")
parser.add_argument("--chat-web-dir", type=Path, help="Built rtwKit Chat web UI with Minecraft input")
parser.add_argument("--narrator-wasm", type=Path, help="Componentized Narrator with Minecraft tool decisions")
parser.add_argument("--ai-provider-wasm", type=Path, help="Componentized AI Provider with optional JSON mode")
parser.add_argument("--ai-provider-output", type=Path, help="Write the matching baseline provider as a separate RTW")
parser.add_argument("--output", type=Path, help="Destination RTW; defaults to build/minecraft-test.rtw")
args = parser.parse_args()
if args.ai_provider_output and not args.ai_provider_wasm:
    parser.error("--ai-provider-output requires --ai-provider-wasm")

build = Path(__file__).resolve().parent / "build"
plugin = (build / "minecraft.rtw").read_bytes()
with ZipFile(BytesIO(plugin)) as archive:
    manifest = tomllib.loads(archive.read("manifest.toml").decode())
digest = f"sha256:{sha256(plugin).hexdigest()}"
output = args.output or build / "minecraft-test.rtw"


def overlay_extension(original, version, replacements, web_dir=None):
    updated = BytesIO()
    with ZipFile(BytesIO(original)) as package, ZipFile(updated, "w", compression=ZIP_STORED) as result:
        for entry in package.infolist():
            if web_dir and entry.filename.startswith("web/"):
                continue
            data = replacements[entry.filename] if entry.filename in replacements else package.read(entry)
            if entry.filename == "manifest.toml":
                old_version = tomllib.loads(data.decode())["version"]
                data = data.replace(f'version = "{old_version}"'.encode(), f'version = "{version}"'.encode(), 1)
            result.writestr(entry, data)
        if web_dir:
            for asset in sorted(web_dir.rglob("*")):
                if asset.is_file():
                    result.write(asset, "web/" + asset.relative_to(web_dir).as_posix())
    return updated.getvalue()


with ZipFile(args.text_roleplay) as source:
    template = json.loads(source.read("template.json"))
    template["name"] = "Text Roleplay + Minecraft"
    replacements = {}
    minecraft = next(
        (component for component in template["components"] if component["packageId"] == manifest["id"]), None,
    )
    if minecraft:
        artifact = next(artifact for artifact in template["artifacts"] if artifact["digest"] == minecraft["artifact"])
        artifact["digest"] = minecraft["artifact"] = digest
        minecraft["version"] = manifest["version"]
        replacements[artifact["path"]] = plugin
    else:
        plugin_path = "extensions/minecraft.rtw"
        template["artifacts"].append({"digest": digest, "path": plugin_path})
        minecraft = {
            "artifact": digest, "enabled": True, "packageId": manifest["id"],
            "slot": "minecraft", "version": manifest["version"],
        }
        template["components"].append(minecraft)
        replacements[plugin_path] = plugin

    if args.chat_web_dir:
        if not (args.chat_web_dir / "index.html").is_file():
            parser.error("--chat-web-dir must contain the built Chat index.html")
        chat = next(component for component in template["components"] if component["packageId"] == "rintawa.rtwkit.chat")
        old_digest = chat["artifact"]
        artifact = next(artifact for artifact in template["artifacts"] if artifact["digest"] == old_digest)
        version = "0.1.6"
        replacement = overlay_extension(source.read(artifact["path"]), version, {}, args.chat_web_dir)
        artifact["digest"] = chat["artifact"] = f"sha256:{sha256(replacement).hexdigest()}"
        chat["version"] = version
        replacements[artifact["path"]] = replacement
        template["name"] = "Text Roleplay + Minecraft Duplex"
        authorities = template["composition"]["authoritativeProviders"]
        authorities[:] = [authority for authority in authorities if authority["point"] != "rinko/minecraft/inbox/v1"]
        authorities.append({
            "point": "rinko/minecraft/inbox/v1",
            "provider": {"slot": minecraft["slot"], "componentId": "backend"},
        })
        authorities[:] = [authority for authority in authorities if authority["point"] != "rinko/minecraft/chat-view/v1"]
        authorities.append({
            "point": "rinko/minecraft/chat-view/v1",
            "provider": {"slot": minecraft["slot"], "componentId": "backend"},
        })
        providers = template["composition"]["preferredProviders"]
        providers[:] = [provider for provider in providers if provider["contractId"] != "dev.rinko.minecraft.inbox"]
        providers.append({
            "contractId": "dev.rinko.minecraft.inbox",
            "contractVersion": 1,
            "provider": {"slot": minecraft["slot"], "componentId": "backend"},
        })
    if args.narrator_wasm:
        if not args.chat_web_dir:
            parser.error("--narrator-wasm requires --chat-web-dir")
        narrator = next(component for component in template["components"] if component["packageId"] == "rintawa.rtwkit.narrator")
        artifact = next(artifact for artifact in template["artifacts"] if artifact["digest"] == narrator["artifact"])
        wasm = args.narrator_wasm.read_bytes()
        replacement = overlay_extension(source.read(artifact["path"]), "0.1.6", {"backend.wasm": wasm})
        artifact["digest"] = narrator["artifact"] = f"sha256:{sha256(replacement).hexdigest()}"
        narrator["version"] = "0.1.6"
        replacements[artifact["path"]] = replacement
        template["name"] = "Text Roleplay + Minecraft AI"
        authorities = template["composition"]["authoritativeProviders"]
        authorities[:] = [authority for authority in authorities if authority["point"] != "rinko/minecraft/actions/v1"]
        authorities.append({
            "point": "rinko/minecraft/actions/v1",
            "provider": {"slot": minecraft["slot"], "componentId": "backend"},
        })
        providers = template["composition"]["preferredProviders"]
        providers[:] = [provider for provider in providers if provider["contractId"] != "dev.rinko.minecraft.actions"]
        providers.append({
            "contractId": "dev.rinko.minecraft.actions",
            "contractVersion": 1,
            "provider": {"slot": minecraft["slot"], "componentId": "backend"},
        })
    if args.ai_provider_wasm:
        ai = next(component for component in template["components"] if component["packageId"] == "rintawa.rtwkit.ai-provider")
        artifact = next(artifact for artifact in template["artifacts"] if artifact["digest"] == ai["artifact"])
        wasm = args.ai_provider_wasm.read_bytes()
        replacement = overlay_extension(source.read(artifact["path"]), "0.1.1", {"backend.wasm": wasm})
        artifact["digest"] = ai["artifact"] = f"sha256:{sha256(replacement).hexdigest()}"
        ai["version"] = "0.1.1"
        replacements[artifact["path"]] = replacement
        if args.ai_provider_output:
            args.ai_provider_output.write_bytes(replacement)
    grants = template["composition"]["requestedGrants"]
    for component, permission in (
        ("backend", "background-task"),
        ("panel", "background-task"),
        ("backend", "http-request"),
    ):
        grant = {"componentId": component, "permission": permission, "slot": minecraft["slot"]}
        if grant not in grants:
            grants.append(grant)
    with ZipFile(output.with_suffix(".tmp"), "w", compression=ZIP_STORED) as target:
        for entry in source.infolist():
            if entry.filename == "template.json":
                data = json.dumps(template, separators=(",", ":")).encode()
            elif entry.filename in replacements:
                data = replacements.pop(entry.filename)
            else:
                data = source.read(entry)
            target.writestr(entry, data)
        for path, data in replacements.items():
            target.writestr(path, data)

output.with_suffix(".tmp").replace(output)
print(output)
