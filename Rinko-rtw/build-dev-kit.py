"""Build the pinned upstream Text Roleplay template with External Events on Windows.

Use Rintawa dev.107 (3190d11) and rtwKit fc5566e. See README.md for
the required source checkouts and the --bundled build procedure.
"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import tomllib

root = Path(__file__).resolve().parent
kit = root.parent / "references/rtwKit-fc5566e"
core = Path(os.environ.get("RINTAWA_BINARY") or Path(os.environ["LOCALAPPDATA"]) / "Programs/Rintawa/rintawa.exe").resolve()
revision = "fc5566e8b3d58702ad111dd8eb95d5af8c0fdce8"
artifacts = kit / "native-dev-artifacts"


def run(*args):
    subprocess.run(args, cwd=kit, check=True)


def build_packages(resume=False):
    # Prefer Git Bash explicitly. Windows may resolve "bash" to WSL instead.
    git = Path(shutil.which("git.exe")).resolve()
    bash = git.parent.parent / "bin/bash.exe"
    if not bash.is_file():
        raise FileNotFoundError(bash)
    if not resume or not (kit / "node_modules/vite").exists():
        run("npm.cmd", "ci", "--ignore-scripts", "--no-audit", "--no-fund")
    run("cargo", "build", "--locked", "-p", "rtwkit-registry-tool")
    # Package scripts also run cargo, which may relink the active executable.
    builder = kit / "target/registry-builder.exe"
    shutil.copyfile(kit / "target/debug/rtwkit-registry-tool.exe", builder)
    for config in sorted(kit.glob("packages/*/rtwkit.toml")):
        slug = config.parent.name
        if slug == "initiative" or (resume and (artifacts / f"{slug}.rtw").is_file()):
            continue
        text = config.read_text(encoding="utf-8")
        version = tomllib.loads(text)["package"]["version"]
        patched = text.replace('command = ["bash",', f'command = ["{bash.as_posix()}",')
        try:
            if text != patched:
                config.write_text(patched, encoding="utf-8", newline="")
            with tempfile.TemporaryDirectory(dir=artifacts) as stage:
                run(builder, "build-package", kit, slug, stage, "local/development",
                    f"pkg-{slug}-v{version}", revision)
                for file in Path(stage).iterdir():
                    file.replace(artifacts / file.name)
        finally:
            if text != patched:
                config.write_text(text, encoding="utf-8", newline="")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--resume", action="store_true", help="reuse complete packages from an interrupted build of this revision")
    parser.add_argument("--template-only", action="store_true", help="reuse built upstream packages")
    parser.add_argument("--bundled", action="store_true",
                        help="use the official RTWs next to RINTAWA_BINARY, including the exact host prerequisites")
    args = parser.parse_args()
    if subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=kit, text=True).strip() != revision:
        sys.exit(f"Expected rtwKit {revision} in {kit}")
    if not core.is_file():
        sys.exit(f"Build Core first: {core}")
    patch = root / "rtwkit-dev-windows.patch"
    if subprocess.run(["git", "apply", "--reverse", "--check", patch], cwd=kit,
                      stderr=subprocess.DEVNULL).returncode:
        run("git", "apply", patch)
    artifacts.mkdir(exist_ok=True)
    if args.bundled:
        for slug in ("web-runtime", "web-ui", "settings-ui", "package-manager", "ai-provider",
                     "character", "chat", "narrator", "tavern", "translator", "execution", "world-ui",
                     "narrative-policy", "narrative-direction", "world-atlas", "memory", "scenes", "events"):
            name = slug + ".rtw"
            shutil.copyfile(core.parent / name, artifacts / name)
    elif not args.template_only:
        build_packages(args.resume)
    with tempfile.TemporaryDirectory(dir=artifacts) as stage:
        template = Path(stage) / "TextRoleplay.rtw"
        run(sys.executable, kit / "scripts/build-roleplay-template.py", "--artifacts", artifacts,
            "--output", template, "--world-atlas", "--memory", "--scenes", "--events", "--core", core)
        template.replace(artifacts / template.name)
