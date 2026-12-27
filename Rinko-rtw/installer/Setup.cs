using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Runtime.Serialization;
using System.Runtime.Serialization.Json;

[DataContract] sealed class Mod {
    [DataMember] public string id { get; set; }
    [DataMember] public string version { get; set; }
}
[DataContract] sealed class RinkoMetadata {
    [DataMember] public Dictionary<string,object> depends { get; set; }
}
static partial class Setup {
    public const string Minecraft = "1.21.1";
    public static readonly StringComparer IgnoreCase = StringComparer.OrdinalIgnoreCase;
    static T Json<T>(Stream stream) {
        return (T)new DataContractJsonSerializer(typeof(T), new DataContractJsonSerializerSettings { UseSimpleDictionaryFormat = true }).ReadObject(stream);
    }
    public static string Digest(string path) {
        using (var file = File.OpenRead(path)) return Digest(file);
    }
    static string Digest(Stream file) {
        using (var sha = SHA256.Create()) return BitConverter.ToString(sha.ComputeHash(file)).Replace("-","").ToLowerInvariant();
    }
    internal static void VerifyRinko(string path,string version) {
        var mod=ReadMod(path);
        if (mod==null || mod.id!="rinko" || mod.version!=version)
            throw new IOException("Проверьте версию Rinko в выбранном релизе.");
        using (var jar=ZipFile.OpenRead(path))
        using (var stream=jar.GetEntry("fabric.mod.json").Open()) {
            var deps=Json<RinkoMetadata>(stream).depends;
            if (deps==null || !deps.ContainsKey("byakushiki") || deps.ContainsKey("tungstenbot"))
                throw new IOException("Выберите версию Rinko для новой базы Byakushiki.");
        }
    }
    internal static Mod ReadMod(string path) {
        using (var jar = ZipFile.OpenRead(path)) {
            var entry = jar.GetEntry("fabric.mod.json");
            if (entry == null) return null;
            if (entry.Length > 1024 * 1024) throw new IOException("Слишком большое описание мода.");
            try { using (var file = entry.Open()) return Json<Mod>(file); }
            catch (SerializationException) {
                // Some otherwise loadable descriptions contain literal line breaks.
                // Escape controls only inside strings, then let the JSON parser recheck the document.
                string raw;
                using (var reader=new StreamReader(entry.Open(),new UTF8Encoding(false,true))) raw=reader.ReadToEnd();
                bool quoted=false, escaped=false;
                var json=new StringBuilder(raw.Length);
                foreach (char c in raw) {
                    if (quoted && c<' ') json.Append("\\u"+((int)c).ToString("x4"));
                    else json.Append(c);
                    if (!escaped && c=='"') quoted=!quoted;
                    escaped=quoted && !escaped && c=='\\';
                }
                using (var file=new MemoryStream(Encoding.UTF8.GetBytes(json.ToString()))) return Json<Mod>(file);
            }
        }
    }
    internal class Plan {
        public readonly List<string> Old = new List<string>(), Add = new List<string>(), Lines = new List<string>();
        public string Folder;
        public string Summary { get { return string.Join(Environment.NewLine, Lines); } }
    }
    public static Plan Preview(Instance instance, string source, Dictionary<string,string> files) {
        if (instance.Problem != null) throw new IOException(instance.Problem);
        var plan = new Plan { Folder = Path.Combine(instance.Game, "mods") };
        if (IgnoreCase.Equals(Path.GetFullPath(source), plan.Folder)) throw new IOException("Распакуйте установщик отдельно от игры.");
        var existing = new Dictionary<string,List<string>>();
        if (Directory.Exists(plan.Folder)) {
            if (IsLink(plan.Folder)) throw new IOException("Папка mods является ссылкой. Выберите папку без перенаправления.");
            foreach (var path in Directory.GetFiles(plan.Folder,"*.jar")) {
                if (!IgnoreCase.Equals(Path.GetExtension(path), ".jar")) continue;
                if (IsLink(path)) throw new IOException("В mods есть ссылка. Проверьте " + Path.GetFileName(path));
                Mod mod;
                try { mod = ReadMod(path); }
                catch (Exception) { throw new IOException("Не удалось прочитать мод " + Path.GetFileName(path) + ". Проверьте файл."); }
                if (mod == null || mod.id == null) continue;
                // The old base may have any filename, including the new JAR name.
                // Match both generations so duplicate bases also go through backup.
                var id = mod.id == "tungstenbot" ? "byakushiki" : mod.id;
                if (!existing.ContainsKey(id)) existing.Add(id,new List<string>());
                existing[id].Add(path);
            }
        }
        foreach (var pair in files) {
            string name = pair.Key, path = Path.Combine(source, name);
            if (!File.Exists(path) || Digest(path) != pair.Value)
                throw new IOException("Проверьте содержимое архива. Распакуйте весь ZIP, включая mods. Файл " + name);
            var mod = ReadMod(path);
            List<string> old;
            if (!existing.TryGetValue(mod.id, out old)) old = new List<string>();
            string target = Path.Combine(plan.Folder,name);
            if (File.Exists(target) && !old.Contains(target, IgnoreCase))
                throw new IOException("Имя занято другим файлом. Проверьте " + name);
            if (mod.id == "fabric-api" && old.Count > 0) {
                if (old.Count != 1 || !(ReadMod(old[0]).version ?? "").EndsWith("+1.21.1",StringComparison.Ordinal))
                    throw new IOException("Проверьте Fabric API в сборке. Оставьте одну версию для Minecraft 1.21.1.");
                plan.Lines.Add("Оставить   " + Path.GetFileName(old[0]));
                continue;
            }
            string same = old.FirstOrDefault(p => Digest(p) == pair.Value);
            foreach (var prev in old.Where(p => p != same)) {
                plan.Old.Add(prev);
                plan.Lines.Add("В копию   " + Path.GetFileName(prev));
            }
            if (same == null) plan.Add.Add(name);
            plan.Lines.Add((same == null ? "Установить   " : "Оставить   ") + (same == null ? name : Path.GetFileName(same)));
        }
        return plan;
    }
    public static string Install(Instance instance, string source, Dictionary<string,string> files, Plan expected) {
        var current = instance.Refresh == null ? Inspect(instance.Game) : instance.Refresh();
        if (current == null || !IgnoreCase.Equals(current.Game, instance.Game))
            throw new IOException("Папка сборки изменилась. Обновите список.");
        var plan = Preview(current, source, files);
        if (!IgnoreCase.Equals(plan.Folder, expected.Folder) || plan.Summary != expected.Summary || instance.Loader != current.Loader || instance.Minecraft != current.Minecraft)
            throw new IOException("Сборка изменилась. Выберите её заново.");
        if (plan.Old.Count == 0 && plan.Add.Count == 0) return null;
        string backup = Path.Combine(current.Game, "rinko-backups", DateTime.Now.ToString("yyyyMMdd-HHmmss-fff"));
        if (Directory.Exists(Path.GetDirectoryName(backup)) && IsLink(Path.GetDirectoryName(backup)))
            throw new IOException("Папка резервных копий является ссылкой.");
        if (Directory.Exists(backup)) throw new IOException("Не удалось подготовить новую копию.");
        Directory.CreateDirectory(backup);
        var moved = new List<string>();
        var added = new List<string>();
        try {
            foreach (var file in plan.Add) {
                var stage = Path.Combine(backup, file+".pending");
                File.Copy(Path.Combine(source,file),stage);
                if (Digest(stage) != files[file]) throw new IOException("Файл изменился при копировании.");
            }
            Directory.CreateDirectory(plan.Folder);
            foreach (string old in plan.Old) {
                File.Move(old,Path.Combine(backup, Path.GetFileName(old)));
                moved.Add(old);
            }
            foreach (string name in plan.Add) {
                string target = Path.Combine(plan.Folder,name);
                File.Move(Path.Combine(backup,name+".pending"),target);
                added.Add(target);
                if (Digest(target) != files[name]) throw new IOException("Проверка установленного JAR не прошла.");
            }
        } catch (Exception error) {
            var failed = new List<string>();
            foreach (var target in added) {
                try { File.Move(target,Path.Combine(backup,Path.GetFileName(target)+".pending")); }
                catch (IOException) { failed.Add(target); }
            }
            foreach (var path in moved) {
                try { File.Move(Path.Combine(backup, Path.GetFileName(path)),path); }
                catch (IOException) { failed.Add(path); }
            }
            if (failed.Count > 0) throw new IOException("Проверьте резервную копию в " + backup);
            throw new IOException("Установка прервана. Закройте игру и проверьте доступ к папке. " + error.Message);
        }
        if (moved.Count == 0) {
            try { Directory.Delete(backup, false); } catch (IOException) { /* The JARs are in place. */ }
            return null;
        }
        return backup;
    }
}
