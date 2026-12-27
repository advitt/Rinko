"""Exercise the actual installer on disposable profiles only."""
import json
import sqlite3
from contextlib import closing
import sys
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile
from build import build, compile_cs, here, source


def launchers(app):
    def put(name, data):
        file = app / name
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(data if isinstance(data,str) else json.dumps(data, separators=(",",":")), encoding="utf-8")
    for label, kind, loader in [("Test",4,"0.20.1"),("Neo",6,"21.1.1"),("Old",4,"0.15.9")]:
        put(f"Home/curseforge/minecraft/Instances/{label}/minecraftinstance.json",
            dict(gameVersion="1.21.1",name=label,baseModLoader=dict(type=kind,forgeVersion=loader)))
    for label in ["PrismLauncher","MultiMC","Separate","Custom/profiles/Moved","ModrinthApp"]:
        (app / label).mkdir(parents=True,exist_ok=True)
    with closing(sqlite3.connect(app / "ModrinthApp/app.db")) as db:
        db.executescript("""
          CREATE TABLE settings(custom_dir TEXT);
          CREATE TABLE instances(id INTEGER, path TEXT, name TEXT, applied_content_set_id INTEGER);
          CREATE TABLE instance_content_sets(id INTEGER,instance_id INTEGER,game_version TEXT,loader TEXT,loader_version TEXT);
          INSERT INTO instances VALUES(1,'Moved','Сосны',2);
          INSERT INTO instance_content_sets VALUES(1,1,'1.18.1','forge','40.2.0'),(2,1,'1.21.1','fabric','0.16.14');
        """)
        db.execute("INSERT INTO settings VALUES(?)",(str(app/"Custom"),))
        db.commit()
    put(".minecraft/launcher_profiles.json",dict(preferences=dict(keep=123),profiles=dict(a=dict(
        type="custom",name="Local",lastVersionId="fabric-1.21.1-0.19.5",gameDir=str(app/"Separate")))))
    for root, loader in [(".minecraft","0.19.5"),("Legacy","0.17.0"),("Excluded","0.17.0")]:
        name="fabric-1.21.1-"+loader
        put(f"{root}/versions/{name}/{name}.json",dict(id=name,inheritsFrom="1.21.1",
            libraries=[dict(name="net.fabricmc:fabric-loader:"+loader)]))
    put(".tlegacy/legacy.properties","minecraft.gamedir="+str(app/"Legacy").replace("\\","\\\\"))
    put(".tlauncher/tlauncher-2.0.properties","minecraft.gamedir="+str(app/"Excluded"))
    put("ATLauncher/instances/Islands/instance.json",dict(id="1.21.1",launcher=dict(name="Islands"),
        libraries=[dict(name="net.fabricmc:fabric-loader:0.17.0")]))


def verify_exports(app, kit):
    with ZipFile(kit) as archive:
        mods = {"overrides/"+name: archive.read(name) for name in archive.namelist() if name.endswith(".jar")}
    for name in ["Modrinth","CurseForge","ATLauncher"]:
        mr = name=="Modrinth"
        stem = "Новый "+name
        with ZipFile(app/"Home/Downloads"/(stem+(".mrpack" if mr else ".zip"))) as z:
            assert z.testzip() is None and all(z.read(k)==v for k,v in mods.items())
            data=json.loads(z.read("modrinth.index.json" if mr else "manifest.json"))
            assert data["name"]==stem and data["files"]==[]
            if mr:
                assert data["dependencies"]=={"minecraft":"1.21.1","fabric-loader":"0.16.14"}
            else:
                assert data["overrides"]=="overrides" and data["manifestType"]=="minecraftModpack"
                assert data["minecraft"]=={"version":"1.21.1","modLoaders":[{"id":"fabric-0.16.14","primary":True}]}
        print("OK  manifest and all JARs",name)


def check():
    import re
    online = (here / "Online.cs").read_text(encoding="utf-8")
    default = re.search(r'DefaultVersion="([^"]+)"', online)[1].removeprefix("0.2.83-")
    assert "Установщик · " + default + "</span>" in (here.parent / "package/web/index.html").read_text(encoding="utf-8")
    with tempfile.TemporaryDirectory(dir=build) as temp:
        root = Path(temp)
        props = (here.parent.parent / "Rinko/gradle.properties").read_text().splitlines()
        version = next(v.split("=",1)[1] for v in props if v.startswith("mod_version="))
        kit = build / ("Rinko-Fabric-1.21.1-" + version + ".zip")
        with ZipFile(kit) as z:
            for file in z.namelist():
                if file.startswith('mods/') and file.endswith('.jar'):
                    z.extract(file, root / "kit")
        with ZipFile(root/"kit/mods/wrong.jar","w") as wrong:
            wrong.writestr("fabric.mod.json",json.dumps(dict(id="other",version=version)))
        for filename,meta in [
            ("previous.jar",dict(id="tungstenbot",version="0.2.5")),
            ("old-addon.jar",dict(id="rinko",version=version,depends={"tungstenbot":"*"})),
            ("other.jar",dict(id="tungsten",version="1.0")),
        ]:
            with ZipFile(root/filename,"w") as fixture:
                fixture.writestr("fabric.mod.json",json.dumps(meta))
        prism = root / "PrismLauncher"
        prism.mkdir()
        (prism / "prismlauncher.cfg").write_text("InstanceDir=custom")
        for name, game, loader in [("Ринко","1.21.1",True), ("Old","1.20.1",True), ("Vanilla","1.21.1",False)]:
            folder = prism / "custom" / name
            (folder / "minecraft/mods").mkdir(parents=True)
            (folder / "minecraft/options.txt").write_text("keep")
            components = [dict(uid="net.minecraft",version=game)]
            if loader:
                components.append(dict(uid="net.fabricmc.fabric-loader", version="0.20.1"))
            (folder / "mmc-pack.json").write_text(json.dumps(dict(components=components)))
        profile = root / "ModrinthApp/profiles/Home"
        profile.mkdir(parents=True)
        (profile / "profile.json").write_text(json.dumps(dict(game_version="1.21.1",loader="fabric",loader_version="0.17.0")))
        with ZipFile(prism/"custom/Ринко/minecraft/mods/multiline.jar","w") as mod:
            mod.writestr("fabric.mod.json",'{"id":"another_mod","version":"1.0","description":"a\nb"}')
        launchers(root / "test")
        tests = root / "InstallerTests.exe"
        compile_cs(tests, [here / "Tests.cs", here / "Window.cs", here / "PanelHost.cs", here / "RemoteJar.cs", here / "Online.cs",
                           source / "embedded" / "Catalog.cs"], gui=False)
        subprocess.run([tests,root,*sys.argv[1:]], check=True)
        verify_exports(root / "test", kit)


if __name__ == "__main__":
    check()
