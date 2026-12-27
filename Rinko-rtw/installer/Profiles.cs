using System;
using System.IO;
using System.IO.Compression;
using System.Text;
using System.Linq;
using System.Runtime.Serialization.Json;
using System.Text.RegularExpressions;

sealed class Target {
    public string Name, Root, Site, Help, Action, Extension;
    public bool IsPack { get { return Extension!=null; } }
    public bool IsMmc { get { return Name=="Prism" || Name=="MultiMC"; } }
    public bool IsOfficial { get { return Name=="Minecraft Launcher"; } }
    public override string ToString() { return Name; }
}

static partial class Setup {
    public const string LoaderVersion = "0.16.14";
    const string LoaderId = "fabric-loader-" + LoaderVersion + "-" + Minecraft;
    static readonly Encoding Utf8 = new UTF8Encoding(false);

    public static Target[] Targets(string app) {
        var home = Home(app);
        string downloads = Path.Combine(home,"Downloads");
        string games = Path.Combine(home,"Rinko");
        string import = "После создания откройте в лаунчере импорт сборки из файла и выберите ";
        string folder = "Моды будут в отдельной папке. В лаунчере укажите её как каталог игры и выберите Fabric 1.21.1.";
        string mmc = "Закройте лаунчер. Сборка появится в списке при следующем запуске. Для переносной версии укажите её папку instances.";
        var targets = new[] {
            new Target { Name="Prism", Site="https://prismlauncher.org/download/windows/" },
            new Target { Name="Minecraft Launcher", Root=Path.Combine(app,".minecraft"), Site="https://www.minecraft.net/download",
                Help="Полностью закройте лаунчер. Установщик создаст профиль с отдельной папкой игры и сохранит копию списка профилей." },
            new Target { Name="Modrinth", Extension=".mrpack", Site="https://modrinth.com/app", Help=import+"полученный .mrpack." },
            new Target { Name="CurseForge", Extension=".zip", Site="https://www.curseforge.com/download/app", Help=import+"полученный ZIP." },
            new Target { Name="Legacy Launcher" },
            new Target { Name="MultiMC", Site="https://multimc.org/" },
            new Target { Name="ATLauncher", Site="https://atlauncher.com/downloads", Extension=".zip", Help=import+"полученный ZIP формата CurseForge." },
            new Target { Name="Другой лаунчер" }
        };
        foreach (var t in targets) {
            if (t.IsMmc) {
                var root = Path.Combine(app,t.Name=="Prism"?"PrismLauncher":t.Name);
                t.Root = Path.Combine(root,"instances");
                Attempt(()=>t.Root=Instances(root,t.Name));
                t.Help = mmc;
            }
            if (t.Root==null) t.Root=t.IsPack?downloads:games;
            t.Action = t.IsPack ? "Создать "+t.Extension : t.Help==null ? "Создать папку" : "Создать сборку";
            if (t.Help==null) t.Help=folder;
        }
        return targets;
    }
    static string Encode<T>(T obj) {
        using (var stream=new MemoryStream()) {
            new DataContractJsonSerializer(typeof(T)).WriteObject(stream,obj);
            return Utf8.GetString(stream.ToArray());
        }
    }
    public static string Destination(Target target,string root,string name) {
        root=Local(root);
        if (name.Length>64 || name.Trim()!=name || Regex.IsMatch(name,@"^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\.|$)",RegexOptions.IgnoreCase) ||
            (target.IsMmc && (name.StartsWith("@") || name.IndexOfAny(new[]{',',';','='})>=0)))
            throw new IOException("Укажите простое имя сборки длиной до 64 символов.");
        if (target.IsOfficial) root=Path.Combine(root,"instances");
        string path=Child(root,name)+target.Extension;
        if (Directory.Exists(path) || File.Exists(path))
            throw new IOException("Такое имя уже занято. Выберите другое.");
        for (var dir=new DirectoryInfo(root);dir!=null;dir=dir.Parent)
            if (dir.Exists && IsLink(dir.FullName)) throw new IOException("Выберите путь без перенаправления.");
        return path;
    }

    static void Pack(Target target,string path,string name,string source) {
        bool mr = target.Extension==".mrpack";
        string manifest = mr
            ? "{\"formatVersion\":1,\"game\":\"minecraft\",\"versionId\":"+Encode(Catalog.Version)+",\"name\":"+Encode(name)+
              ",\"files\":[],\"dependencies\":{\"minecraft\":\""+Minecraft+"\",\"fabric-loader\":\""+LoaderVersion+"\"}}"
            : "{\"minecraft\":{\"version\":\""+Minecraft+"\",\"modLoaders\":[{\"id\":\"fabric-"+LoaderVersion+"\",\"primary\":true}]},"+
              "\"manifestType\":\"minecraftModpack\",\"manifestVersion\":1,\"name\":"+Encode(name)+",\"version\":"+Encode(Catalog.Version)+
              ",\"author\":\"Rinko\",\"files\":[],\"overrides\":\"overrides\"}";
        string temp=path+"."+Guid.NewGuid().ToString("N")+".tmp";
        try {
            using (var zip=ZipFile.Open(temp,ZipArchiveMode.Create)) {
                using (var writer=new StreamWriter(zip.CreateEntry(mr?"modrinth.index.json":"manifest.json").Open(),Utf8))
                    writer.Write(manifest);
                foreach (string jar in Catalog.Files.Keys)
                    zip.CreateEntryFromFile(Path.Combine(source,jar),"overrides/mods/"+jar,CompressionLevel.NoCompression);
            }
            using (var zip=ZipFile.OpenRead(temp)) {
                foreach (var jar in Catalog.Files)
                    using (var stream=zip.GetEntry("overrides/mods/"+jar.Key).Open())
                        if (Digest(stream)!=jar.Value) throw new IOException("Не удалось проверить содержимое архива.");
            }
            File.Move(temp,path);
        } finally { if (File.Exists(temp)) File.Delete(temp); }
    }

    static void WriteMmc(string path,string name) {
        File.WriteAllText(Path.Combine(path,"instance.cfg"),"[General]\r\nInstanceType=OneSix\r\nname="+name+"\r\n",Utf8);
        File.WriteAllText(Path.Combine(path,"mmc-pack.json"),
            "{\"formatVersion\":1,\"components\":["+
            "{\"uid\":\"net.minecraft\",\"version\":\""+Minecraft+"\",\"important\":true},"+
            "{\"uid\":\"net.fabricmc.intermediary\",\"version\":\""+Minecraft+"\",\"dependencyOnly\":true},"+
            "{\"uid\":\"net.fabricmc.fabric-loader\",\"version\":\""+LoaderVersion+"\"}]}",Utf8);
    }

    // Keep the original text, including launcher settings and unknown fields.
    // Only insert a new member into the profiles object, then verify and replace atomically.
    static Action PrepareOfficial(string root,string game,string name) {
        string file=ProfileFiles(root).OrderByDescending(File.GetLastWriteTimeUtc).FirstOrDefault();
        if (file==null) throw new IOException("Откройте Minecraft Launcher один раз и закройте его. Укажите его папку .minecraft.");
        if (IsLink(file)) throw new IOException("Файл профилей перенаправлен.");
        string before=File.ReadAllText(file,Utf8);
        LaunchFile original;
        using (var s=new MemoryStream(Utf8.GetBytes(before))) original=Json<LaunchFile>(s);
        var matches=Regex.Matches(before,"\"profiles\"\\s*:\\s*\\{");
        var profiles=original.profiles;
        if (profiles==null || matches.Count!=1) throw new IOException("Не удалось определить формат профилей Minecraft Launcher.");
        if (profiles.Values.Any(p=>IgnoreCase.Equals(p.name,name) || IgnoreCase.Equals(p.gameDir,game)))
            throw new IOException("С таким именем или каталогом уже есть установка. Укажите другое имя.");
        string id=Guid.NewGuid().ToString("N");
        string versions=Path.Combine(root,"versions");
        string folder=Path.Combine(versions,LoaderId);
        string versionFile=Path.Combine(folder,LoaderId+".json");
        foreach (var dir in new[]{versions,folder,versionFile})
            if ((File.Exists(dir)||Directory.Exists(dir)) && IsLink(dir)) throw new IOException("Папка версии перенаправлена.");
        string loader;
        using (var s=typeof(Setup).Assembly.GetManifestResourceStream("fabric.json"))
        using (var reader=new StreamReader(s)) loader=reader.ReadToEnd();
        Profile spec;
        using (var s=new MemoryStream(Utf8.GetBytes(loader))) spec=Json<Profile>(s);
        if (spec.id!=LoaderId || spec.inheritsFrom!=Minecraft || Fabric(spec)!=LoaderVersion)
            throw new IOException("Неверное описание Fabric.");
        bool exists=File.Exists(versionFile);
        if (exists) {
            var installed=Read<Profile>(versionFile);
            if (installed.id!=LoaderId || installed.inheritsFrom!=Minecraft || Fabric(installed)!=LoaderVersion)
                throw new IOException("Конфликт версии Fabric. Проверьте "+versionFile);
        }
        var entry=new LaunchProfile { type="custom", name=name, gameDir=game, lastVersionId=LoaderId };
        string after=before.Insert(matches[0].Index+matches[0].Length,Encode(id)+":"+Encode(entry)+(profiles.Count>0?",":""));
        return ()=>{
            string temp=file+"."+id+".tmp";
            string backup=file+".rinko-"+id+".bak";
            bool added=false;
            try {
                using (var stream=new FileStream(temp,FileMode.CreateNew,FileAccess.Write))
                using (var writer=new StreamWriter(stream,Utf8)) writer.Write(after);
                var check=Read<LaunchFile>(temp).profiles;
                if (check.Count!=profiles.Count+1 || check[id].gameDir!=game || !profiles.Keys.All(check.ContainsKey))
                    throw new IOException("Не удалось проверить файл профилей.");
                if (!exists) {
                    Directory.CreateDirectory(folder);
                    using (var stream=new FileStream(versionFile,FileMode.CreateNew,FileAccess.Write)) {
                        added=true;
                        using (var writer=new StreamWriter(stream,Utf8)) writer.Write(loader);
                    }
                }
                if (File.ReadAllText(file,Utf8)!=before) throw new IOException("Список профилей изменился. Закройте лаунчер и повторите попытку.");
                File.Replace(temp,file,backup);
            } catch {
                if (added && File.Exists(versionFile) && File.ReadAllText(versionFile,Utf8)==loader) File.Delete(versionFile);
                throw;
            } finally { if (File.Exists(temp)) File.Delete(temp); }
        };
    }

    public static string Create(Target target,string root,string name,string source) {
        root=Local(root);
        string path=Destination(target,root,name);
        foreach (var jar in Catalog.Files)
            if (Digest(Path.Combine(source,jar.Key))!=jar.Value) throw new IOException("Повреждён комплект. Проверьте "+jar.Key);
        if (target.IsMmc && !Directory.Exists(root) && !Directory.Exists(Path.GetDirectoryName(root)))
            throw new IOException("Укажите каталог instances установленного лаунчера.");
        Action register=target.IsOfficial ? PrepareOfficial(root,path,name) : null;
        string parent=Path.GetDirectoryName(path);
        Directory.CreateDirectory(parent);
        if (target.IsPack) {
            Pack(target,path,name,source);
            return path;
        }
        string stage=Path.Combine(parent,".rinko-"+Guid.NewGuid().ToString("N"));
        string inner=target.IsMmc ? (target.Name=="Prism"?"minecraft":".minecraft") : "";
        string mods=Path.Combine(stage,inner,"mods");
        Directory.CreateDirectory(mods);
        bool published=false;
        try {
            foreach (var jar in Catalog.Files) {
                var copy=Path.Combine(mods,jar.Key);
                File.Copy(Path.Combine(source,jar.Key),copy);
                if (Digest(copy)!=jar.Value) throw new IOException("Не удалось проверить "+jar.Key);
            }
            if (target.IsMmc) WriteMmc(stage,name);
            else File.WriteAllText(Path.Combine(stage,".rinko-instance"),Catalog.Version,Utf8);
            Directory.Move(stage,path);
            published=true;
            if (register!=null) register();
            return path;
        } catch {
            // Only files created by us. Never recursively remove a launcher directory.
            string created=published?path:stage;
            mods=Path.Combine(created,inner,"mods");
            foreach (string jar in Catalog.Files.Keys) Attempt(()=>File.Delete(Path.Combine(mods,jar)));
            foreach (var file in target.IsMmc?new[]{"mmc-pack.json","instance.cfg"}:new[]{".rinko-instance"})
                Attempt(()=>File.Delete(Path.Combine(created,file)));
            Attempt(()=>Directory.Delete(mods,false));
            if (inner!="") Attempt(()=>Directory.Delete(Path.Combine(created,inner),false));
            Attempt(()=>Directory.Delete(created,false));
            throw;
        }
    }
}
