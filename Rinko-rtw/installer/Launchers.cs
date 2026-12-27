using System;
using System.IO;
using System.Text;
using System.Linq;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Runtime.Serialization;
using System.Text.RegularExpressions;

[DataContract] sealed class Component {
    [DataMember] public string uid { get; set; }
    [DataMember] public string version { get; set; }
    [DataMember] public string name { get; set; }
}
[DataContract] sealed class Loader {
    [DataMember] public string name { get; set; }
    [DataMember] public string minecraftVersion { get; set; }
    [DataMember] public string forgeVersion { get; set; }
    [DataMember] public int type { get; set; }
}
[DataContract] sealed class Profile {
    [DataMember] public Component[] components { get; set; }
    [DataMember] public Component[] libraries { get; set; }
    [DataMember] public string id { get; set; }
    [DataMember] public string inheritsFrom { get; set; }
    [DataMember] public string game_version { get; set; }
    [DataMember] public string loader { get; set; }
    [DataMember] public string loader_version { get; set; }
    [DataMember] public string name { get; set; }
    [DataMember] public string gameVersion { get; set; }
    [DataMember] public Loader baseModLoader { get; set; }
    [DataMember] public ATInfo launcher { get; set; }
}
[DataContract] sealed class ATInfo {
    [DataMember] public string name { get; set; }
}
[DataContract] sealed class LaunchProfile {
    [DataMember] public string name { get; set; }
    [DataMember] public string lastVersionId { get; set; }
    [DataMember] public string gameDir { get; set; }
    [DataMember] public string type { get; set; }
}
[DataContract] sealed class LaunchFile {
    [DataMember] public Dictionary<string,LaunchProfile> profiles { get; set; }
}

sealed class Instance {
    public string Name, Game, Minecraft, Loader, Problem, Note, Key;
    public Func<Instance> Refresh;
    public bool Unverified { get { return Problem == null && (Loader == null || Minecraft == null); } }
    public override string ToString() {
        return Name + (Minecraft == null ? "" : "   ·   " + Minecraft) +
            (Loader == null ? "" : "   ·   Fabric") + (Problem != null ? "   (не подходит)" : Unverified ? "   (проверьте версию)" : "");
    }
}

static partial class Setup {
    static T Read<T>(string path) {
        using (var s = File.OpenRead(path)) return Json<T>(s);
    }
    static bool IsLink(string path) {
        return (File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0;
    }
    static string Local(string path) {
        if (String.IsNullOrWhiteSpace(path) || !Regex.IsMatch(path, @"^[A-Za-z]:[\\/]"))
            throw new IOException("Выберите локальную папку.");
        return new DirectoryInfo(path).FullName;
    }
    static string Child(string root, string name) {
        if (String.IsNullOrWhiteSpace(name) || name == "." || name == ".." ||
            name.IndexOfAny(Path.GetInvalidFileNameChars()) >= 0 || name.TrimEnd('.',' ') != name)
            throw new IOException("Некорректное имя папки.");
        return Path.Combine(root, name);
    }
    static string Resolve(string root, string path) {
        return Local(Path.IsPathRooted(path) ? path : Path.Combine(root,path));
    }
    static string Property(string path, string key) {
        if (!File.Exists(path)) return null;
        var line = File.ReadLines(path).FirstOrDefault(x => x.StartsWith(key + "=", StringComparison.OrdinalIgnoreCase));
        if (line == null) return null;
        return line.Substring(key.Length + 1).Trim().Trim('"').Replace(@"\:",":").Replace(@"\\",@"\");
    }
    static string Home(string app) {
        return IgnoreCase.Equals(app,Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData))
            ? Environment.GetFolderPath(Environment.SpecialFolder.UserProfile) : Path.Combine(app,"Home");
    }
    internal static string Instances(string root, string launcher) {
        string file = launcher == "Prism" ? "prismlauncher.cfg" : "multimc.cfg";
        return Resolve(root, Property(Path.Combine(root,file),"InstanceDir") ?? "instances");
    }
    static Instance Validate(Instance item, bool known) {
        if (!Directory.Exists(Local(item.Game)) || IsLink(item.Game))
            throw new IOException("Выберите существующую папку без перенаправления.");
        if (item.Minecraft == "") item.Minecraft = null;
        if (item.Loader == "") item.Loader = null;
        if (known && item.Loader == null) item.Problem = "В этой сборке не найден Fabric Loader. Выберите Fabric или создайте новую сборку.";
        if (item.Loader != null) {
            Version version;
            if (!Version.TryParse(item.Loader.Split('+','-')[0],out version)) item.Loader = null;
            else if (version < new Version(0,16,7)) item.Problem = "Обновите Fabric Loader до 0.16.7 или новее.";
        }
        if (item.Minecraft != null && item.Minecraft != Minecraft)
            item.Problem = "У сборки Minecraft " + item.Minecraft + ". Нужна версия " + Minecraft + ".";
        return item;
    }
    static string Fabric(Profile profile) {
        const string prefix = "net.fabricmc:fabric-loader:";
        return (profile.libraries ?? new Component[0]).Where(c => c.name != null && c.name.StartsWith(prefix,StringComparison.Ordinal))
            .Select(c => c.name.Substring(prefix.Length)).FirstOrDefault();
    }
    public static Instance Inspect(string folder, string launcher = null) {
        var dir = new DirectoryInfo(Local(folder));
        bool modsSelected = IgnoreCase.Equals(dir.Name,"mods") && dir.Exists;
        if (modsSelected) dir = dir.Parent;
        if (dir == null || !dir.Exists || dir.Parent == null || IsLink(dir.FullName))
            throw new IOException("Выберите обычную папку игры или сборки.");
        if (File.Exists(Path.Combine(dir.FullName,"mmc-pack.json"))) {
            string child = new[]{"minecraft",".minecraft"}.Select(s=> Path.Combine(dir.FullName,s)).FirstOrDefault(Directory.Exists);
            if (child == null) throw new IOException("Сначала запустите сборку один раз.");
            dir = new DirectoryInfo(child);
        }
        var item = new Instance { Game = dir.FullName, Name = dir.Name };
        var mmc = Path.Combine(dir.Parent.FullName,"mmc-pack.json");
        var modrinth = Path.Combine(dir.FullName,"profile.json");
        var curse = Path.Combine(dir.FullName,"minecraftinstance.json");
        var at = Path.Combine(dir.FullName,"instance.json");
        if (File.Exists(mmc) && (IgnoreCase.Equals(dir.Name,"minecraft") || IgnoreCase.Equals(dir.Name,".minecraft"))) {
            var list = Read<Profile>(mmc).components ?? new Component[0];
            item.Name = (launcher ?? "Prism") + "  /  " + (Property(Path.Combine(dir.Parent.FullName,"instance.cfg"),"name") ?? dir.Parent.Name);
            item.Minecraft = list.Where(c=>c.uid=="net.minecraft").Select(c=>c.version).FirstOrDefault();
            item.Loader = list.Where(c=>c.uid=="net.fabricmc.fabric-loader").Select(c=>c.version).FirstOrDefault();
        } else if (File.Exists(curse)) {
            var p = Read<Profile>(curse);
            item.Name = "CurseForge  /  " + (p.name ?? dir.Name);
            var loader = p.baseModLoader ?? new Loader();
            item.Minecraft = p.gameVersion ?? loader.minecraftVersion;
            if (loader.type == 4 || (loader.name ?? "").StartsWith("fabric-",StringComparison.OrdinalIgnoreCase))
                item.Loader = loader.forgeVersion ?? (loader.name ?? "").Split('-').Skip(1).FirstOrDefault();
        } else if (File.Exists(modrinth)) {
            var p = Read<Profile>(modrinth);
            item.Name = "Modrinth  /  " + (p.name ?? dir.Name);
            item.Minecraft = p.game_version;
            if (IgnoreCase.Equals(p.loader,"fabric")) item.Loader = p.loader_version;
        } else if (File.Exists(at)) {
            var p = Read<Profile>(at);
            item.Name = "ATLauncher  /  " + (p.launcher == null ? dir.Name : p.launcher.name ?? dir.Name);
            item.Minecraft = p.inheritsFrom ?? p.id;
            item.Loader = Fabric(p);
        } else {
            if (!modsSelected && !File.Exists(Path.Combine(dir.FullName,"options.txt")) && !Directory.Exists(Path.Combine(dir.FullName,"versions")) &&
                !(Directory.Exists(Path.Combine(dir.FullName,"mods")) && Directory.Exists(Path.Combine(dir.FullName,"config"))) &&
                !File.Exists(Path.Combine(dir.FullName,".rinko-instance")))
                throw new IOException("Папка Minecraft не найдена. Укажите папку сборки, игры или её mods.");
            if (launcher != null) item.Name = launcher + "  /  " + dir.Name;
            if (modsSelected) item.Refresh=()=>Inspect(folder,launcher);
            return Validate(item,false);
        }
        return Validate(item,true);
    }

    internal static string[] ProfileFiles(string root) {
        return new[]{"launcher_profiles.json","launcher_profiles_microsoft_store.json"}.Select(f=>Path.Combine(root,f)).Where(File.Exists).ToArray();
    }
    static Instance VersionFolder(string root, string game, string id, string name) {
        var file = Path.Combine(Child(Path.Combine(root,"versions"),id),id+".json");
        var item = new Instance { Name=name, Game=game };
        if (File.Exists(file)) {
            var profile = Read<Profile>(file);
            item.Minecraft = profile.inheritsFrom ?? profile.id;
            item.Loader = Fabric(profile);
            return Validate(item,true);
        }
        var match = Regex.Match(id, @"^fabric-loader-([\d.]+)-([\d.]+)$");
        if (match.Success) {
            item.Minecraft = match.Groups[2].Value;
            item.Loader = match.Groups[1].Value;
        } else item.Problem = "У этой установки нет подходящего профиля Fabric. Создайте новую сборку.";
        return Validate(item,false);
    }
    static IEnumerable<string> Folders(string root) {
        try { if (Directory.Exists(root)) return Directory.GetDirectories(root); }
        catch (Exception) { /* Inaccessible launcher directory. */ }
        return new string[0];
    }
    static void Attempt(Action action) {
        try { action(); } catch (Exception) { /* A missing or malformed launcher must not hide the others. */ }
    }

    public static List<Instance> Find(string app) {
        var found = new List<Instance>();
        Action<string,Func<Instance>> add = (key,load) => Attempt(() => {
            if (found.Any(i=>IgnoreCase.Equals(i.Key,key))) return;
            var item = load();
            if (item == null) return;
            item.Key = key;
            item.Refresh = () => Find(app).FirstOrDefault(i=>IgnoreCase.Equals(i.Key,key));
            found.Add(item);
        });
        Action<string,string> scan = (root,label) => {
            foreach (string dir in Folders(root)) {
                var path = dir;
                add(path,()=>{
                    if (label=="GDLauncher" || label=="FTB") {
                        var game = new[]{"instance","minecraft",".minecraft"}.Select(name=>Path.Combine(path,name)).FirstOrDefault(Directory.Exists);
                        if (game!=null) {
                            var nested=Inspect(game,label);
                            nested.Name=label+"  /  "+Path.GetFileName(path);
                            return nested;
                        }
                    }
                    return Inspect(path,label);
                });
            }
        };
        foreach (var launcher in new[]{"Prism","MultiMC"})
            Attempt(()=>scan(Instances(Path.Combine(app,launcher=="Prism"?"PrismLauncher":launcher),launcher),launcher));
        var home = Home(app);
        foreach (var root in new[]{Path.Combine(home,"curseforge","minecraft"),Path.Combine(home,"Documents","Curse","Minecraft"),
            Path.Combine(app,"CurseForge","minecraft")})
            scan(Path.Combine(root,"Instances"),"CurseForge");
        scan(Path.Combine(app,"ATLauncher","instances"),"ATLauncher");
        scan(Path.Combine(home,".ftba","instances"),"FTB");
        scan(Path.Combine(app,"gdlauncher_next","instances"),"GDLauncher");
        scan(Path.Combine(app,"gdlauncher_carbon","data","instances"),"GDLauncher");
        foreach (var launcher in new[]{"ModrinthApp","com.modrinth.theseus"}) {
            string root = Path.Combine(app,launcher);
            string profiles = Path.Combine(root,"profiles");
            Attempt(()=>ModrinthDb.Visit(Path.Combine(root,"app.db"),custom => {
                if (!String.IsNullOrWhiteSpace(custom)) profiles = Path.Combine(Local(custom),"profiles");
            }, row=>{
                var path = Child(profiles,row[0]);
                add(path,()=>Validate(new Instance { Game=path, Name="Modrinth  /  "+(row[1] ?? row[0]), Minecraft=row[2],
                    Loader=IgnoreCase.Equals(row[3],"fabric")?row[4]:null }, row[3]!=null));
            }));
            scan(profiles,"Modrinth");
        }

        var main = Path.Combine(app,".minecraft");
        foreach (var file in ProfileFiles(main)) Attempt(()=>{
            foreach (var entry in Read<LaunchFile>(file).profiles) {
                var p = entry.Value;
                add(file+"|"+entry.Key,()=>{
                    var game = String.IsNullOrWhiteSpace(p.gameDir)?main:Resolve(main,p.gameDir);
                    var item = VersionFolder(main,game,p.lastVersionId,"Minecraft Launcher  /  "+(p.name ?? p.lastVersionId));
                    if (IgnoreCase.Equals(game,main)) item.Note = "Общая папка mods для всех профилей в .minecraft.";
                    return item;
                });
            }
        });
        // An installed Fabric version can exist without a named launcher profile.
        var roots = new Dictionary<string,List<string>>(IgnoreCase);
        Action<string,string> include = (path,label)=>{
            if (!Directory.Exists(path)) return;
            if (!roots.ContainsKey(path)) roots[path] = new List<string>();
            if (label!=null && !roots[path].Contains(label)) roots[path].Add(label);
        };
        include(main,ProfileFiles(main).Length>0?"Minecraft Launcher":null);
        foreach (var config in new[]{@".tlauncher\legacy.properties",@".tlauncher\legacy\Minecraft\tl.properties",
            @".tlegacy\legacy.properties",@".minecraft\legacy.properties"}) Attempt(()=>{
            string path = Path.Combine(app,config);
            if (!File.Exists(path)) return;
            string game = Property(path,"minecraft.gamedir") ?? Property(path,"minecraft.dir") ?? main;
            include(Resolve(app,game),"Legacy Launcher");
        });
        include(Path.Combine(app,".tlegacy","Minecraft"),"Legacy Launcher");
        include(Path.Combine(app,".tlauncher","legacy","Minecraft"),"Legacy Launcher");
        foreach (var entry in roots) {
            var root = entry.Key;
            var labels = entry.Value;
            string label = labels.Count > 0 ? String.Join(" / ",labels.Distinct()) : "Minecraft Launcher";
            foreach (string dir in Folders(Path.Combine(root,"versions"))) {
                string id = Path.GetFileName(dir);
                if (id.IndexOf("fabric",StringComparison.OrdinalIgnoreCase)<0) continue;
                var game = labels.Contains("Legacy Launcher") && Directory.Exists(Path.Combine(dir,"mods")) ? dir : root;
                add(dir,()=>{
                    var item = VersionFolder(root,game,id,label+"  /  "+id);
                    if (game==root) item.Note="Общая папка mods. Проверьте каталог игры в настройках лаунчера.";
                    if (found.Any(i=>i.Game==game && i.Loader==item.Loader && i.Minecraft==item.Minecraft && item.Loader!=null)) return null;
                    return item;
                });
            }
            if (!found.Any(i=>IgnoreCase.Equals(i.Game,root))) add(root,()=>Inspect(root,label));
        }
        return found.OrderBy(i=>i.Problem!=null).ThenBy(i=>i.Unverified).ThenBy(i=>i.Name).ToList();
    }
}

// The Windows SQLite library is optional. Do not write to the launcher's database.
static class ModrinthDb {
    const string Dll = "winsqlite3.dll";
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    [DllImport(Dll,CallingConvention=CallingConvention.Cdecl)] static extern int sqlite3_open_v2(byte[] path,out IntPtr db,int flags,IntPtr vfs);
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    [DllImport(Dll,CallingConvention=CallingConvention.Cdecl)] static extern int sqlite3_close(IntPtr db);
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    [DllImport(Dll,CallingConvention=CallingConvention.Cdecl,CharSet=CharSet.Unicode,ExactSpelling=true)]
    static extern int sqlite3_prepare16_v2(IntPtr db,string sql,int size,out IntPtr statement,IntPtr tail);
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    [DllImport(Dll,CallingConvention=CallingConvention.Cdecl)] static extern int sqlite3_step(IntPtr s);
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    [DllImport(Dll,CallingConvention=CallingConvention.Cdecl)] static extern IntPtr sqlite3_column_text16(IntPtr s,int index);
    [DefaultDllImportSearchPaths(DllImportSearchPath.System32)]
    [DllImport(Dll,CallingConvention=CallingConvention.Cdecl)] static extern int sqlite3_finalize(IntPtr s);
    static IEnumerable<string[]> Rows(IntPtr db,string sql,int count) {
        IntPtr s;
        if (sqlite3_prepare16_v2(db,sql,-1,out s,IntPtr.Zero)!=0) yield break;
        try {
            while (sqlite3_step(s)==100) {
                var row = new string[count];
                for (int i=0;i<count;i++) row[i]=Marshal.PtrToStringUni(sqlite3_column_text16(s,i));
                yield return row;
            }
        } finally { sqlite3_finalize(s); }
    }
    internal static void Visit(string file,Action<string> settings,Action<string[]> instance) {
        if (!File.Exists(file)) return;
        IntPtr db = IntPtr.Zero;
        try {
            if (sqlite3_open_v2(Encoding.UTF8.GetBytes(file+"\0"),out db,1,IntPtr.Zero)!=0) return;
            foreach (var row in Rows(db,"SELECT custom_dir FROM settings LIMIT 1",1)) settings(row[0]);
            foreach (var query in new[]{
                "SELECT i.path,i.name,c.game_version,c.loader,c.loader_version FROM instances i JOIN instance_content_sets c ON c.instance_id=i.id AND c.id=i.applied_content_set_id",
                "SELECT path,name,game_version,mod_loader,mod_loader_version FROM profiles",
                "SELECT path,name,game_version,loader,loader_version FROM profiles"})
                foreach (var row in Rows(db,query,5)) {
                    try { instance(row); } catch (IOException) { /* Invalid or stale profile. */ }
                }
        } finally { if (db!=IntPtr.Zero) sqlite3_close(db); }
    }
}
