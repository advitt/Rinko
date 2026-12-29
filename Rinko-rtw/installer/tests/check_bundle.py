"""Check the exact desktop downloads from a built Rinko extension and template."""
import base64
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import subprocess
import sys
from zipfile import ZipFile


def check(extension, template, windows, linux, standalone=None):
    if template is not None:
        with ZipFile(template) as world:
            assert world.testzip() is None
            assert world.read("extensions/minecraft.rtw") == extension.read_bytes()
    with ZipFile(extension) as panel:
        assert panel.testzip() is None
        html = panel.read("web/index.html")
        assert b'__SETUP_VERSION__' not in html and b'id="launch-installer"' in html
        assert b'file-access' in panel.read("manifest.toml") and b'id="open-installer"' in html
        if standalone:
            with ZipFile(standalone) as hub:
                assert hub.testzip() is None
                assert hub.read("manifest.toml") == panel.read("manifest.toml").replace(b', "file-access"', b'')
                page = hub.read("web/index.html")
                assert b'id="open-installer"' not in page and b'data-i18n="guideFolder"' not in page
                assert b'id="launch-installer"' in page and b'id="save-installer"' in page
                assert b'file-access' not in hub.read("web/main.js")
                for name in ("web/windows-installer.js", "web/linux-installer.js"):
                    assert hub.read(name) == panel.read(name)
        for platform, path, magic in (("windows", windows, b"MZ"), ("linux", linux, b"PK")):
            module = panel.read(f"web/{platform}-installer.js")
            # Parse the JavaScript without running it. Catch broken module syntax
            # even if the embedded bytes have the correct checksum.
            subprocess.run(["node", "--input-type=module", "--check"], input=module, check=True)
            assert module.startswith(b"export default ") and module.endswith(b";\n")
            payload = json.loads(module[len(b"export default "):-2])
            binary = base64.b64decode(payload["base64"], validate=True)
            assert binary.startswith(magic) and binary == path.read_bytes()
            assert len(binary) == payload["size"]
            assert "sha256:" + sha256(binary).hexdigest() == payload["digest"]
            if platform == "linux":
                with ZipFile(BytesIO(binary)) as app:
                    assert app.testzip() is None
                    assert b"Main-Class: rinko.Installer" in app.read("META-INF/MANIFEST.MF")
                    assert "rinko/Installer.class" in app.namelist()
            print(platform, len(binary), payload["digest"])


if __name__ == "__main__":
    check(*(Path(arg) for arg in sys.argv[1:]))
