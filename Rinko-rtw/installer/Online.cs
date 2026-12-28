using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows;

#if ONLINE
static class Catalog {
    internal static string Version;
    internal static readonly Dictionary<string,string> Files=new Dictionary<string,string>();
}
#endif

// Only the release number and light/dark preference travel in the suggested
// filename. They cannot select another repository, URL, command or destination.
static class Online {
    internal const string DefaultVersion="0.2.83-hug.12";
    const string BaseVersion="0.2.5";
    const string FabricVersion="0.116.9+1.21.1";
    const string RinkoDigest="bdb9d359f1fe11c5f8db4d2ebe13f9691028275a29b7e6cc18d0e3190f51b506";
    const string BaseDigest="84bc616b6e2bc585d91e10252dfbaeabd936b217f95561a29b93a06b3e7efe33";
    const string FabricDigest="462d688976d93e61658d3045e660db20c2a7c2c912b22a6926db22c8c23321ef";

    internal static string Selection(string file,out bool dark) {
        var match=Regex.Match(file,@"\ARinko-Setup(?:-([0-9][a-zA-Z0-9.+-]{0,47}))?(_dark)?(?: \([0-9]+\))?\.exe\z",
            RegexOptions.IgnoreCase|RegexOptions.CultureInvariant);
        dark=match.Success && match.Groups[2].Success;
        return match.Groups[1].Success ? match.Groups[1].Value : DefaultVersion;
    }

    internal static RemoteJar Fetch(string id,string version) {
        string name=id+"-"+version+".jar";
        if (id=="rinko") {
            if (version!=DefaultVersion) return RemoteJar.Load(version);
            return RemoteJar.Pinned(name,"https://github.com/advitt/Rinko/releases/download/v"+DefaultVersion+"/"+name,RinkoDigest);
        }
        if (id=="byakushiki" && version==BaseVersion)
            return RemoteJar.Pinned(name,"https://github.com/advitt/Byakushiki/releases/download/v"+BaseVersion+"/"+name,BaseDigest);
        if (id=="fabric-api" && version==FabricVersion)
            return RemoteJar.Pinned(name,"https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/"+FabricVersion+"/"+name,FabricDigest);
        throw new IOException("Неизвестная зависимость.");
    }

    internal static RemoteJar[] Download(string version,Action<string> progress) {
        progress("Rinko "+version);
        var rinko=Fetch("rinko",version);
        progress("Byakushiki "+BaseVersion);
        var basis=Fetch("byakushiki",BaseVersion);
        progress("Fabric API "+FabricVersion);
        return new[]{rinko,basis,Fetch("fabric-api",FabricVersion)};
    }

    // Persist only after the network operation completes. The caller owns these
    // exact temporary files and can remove them even after a failed verification.
    internal static void Stage(string folder,string version,RemoteJar[] jars,Dictionary<string,string> files) {
        var ids=new[]{"rinko","byakushiki","fabric-api"};
        var versions=new[]{version,BaseVersion,FabricVersion};
        if (jars.Length!=ids.Length || files.Count!=0 || !Regex.IsMatch(version,@"\A[0-9][a-zA-Z0-9.+-]{0,47}\z"))
            throw new IOException("Проверьте версию Rinko.");
        Directory.CreateDirectory(folder);
        for (int i=0;i<jars.Length;i++) {
            var jar=jars[i];
            if (jar.Name!=ids[i]+"-"+versions[i]+".jar") throw new IOException("Неверное имя JAR.");
            string path=Path.Combine(folder,jar.Name);
            using (var file=new FileStream(path,FileMode.CreateNew,FileAccess.Write)) {
                files.Add(jar.Name,jar.Digest);
                file.Write(jar.Bytes,0,jar.Bytes.Length);
            }
            if (Setup.Digest(path)!=jar.Digest) throw new IOException("Не удалось проверить SHA-256 файла "+jar.Name+".");
            if (i==0) Setup.VerifyRinko(path,version);
            else {
                var mod=Setup.ReadMod(path);
                if (mod==null || mod.id!=ids[i] || mod.version!=versions[i])
                    throw new IOException("Не удалось проверить версию "+ids[i]+".");
            }
        }
    }
    internal static void Cleanup(string folder,Dictionary<string,string> files) {
        foreach (string name in files.Keys) {
            try { File.Delete(Path.Combine(folder,name)); }
            catch (IOException) { } catch (UnauthorizedAccessException) { }
        }
        files.Clear();
        try { Directory.Delete(folder,false); }
        catch (IOException) { } catch (UnauthorizedAccessException) { }
    }
}

#if ONLINE
sealed partial class Installer {
    bool preparing=true;
    static void RunOnline(Application application) {
        bool night;
        Catalog.Version=Online.Selection(Path.GetFileName(typeof(Installer).Assembly.Location),out night);
        string folder=Path.Combine(Path.GetTempPath(),"Rinko-"+Guid.NewGuid().ToString("N"));
        try {
            var installer=new Installer(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),folder,"");
            installer.SetTheme(night);
            if(!PanelHost.Listen(application,installer))
                installer.Shell.Title="Rinko · Управление из панели недоступно";
            application.Run(installer.Shell);
        } finally { Online.Cleanup(folder,Catalog.Files); }
    }
    async void LoadOnline() {
        Prompt("Подготовка модов","Подключение к GitHub…");
        Show("Accept",false);
        Btn("Cancel").Content="Закрыть";
        Show("Cancel",true);
        Btn("Cancel").Focus();
        string current="Rinko";
        var progress=new Progress<string>(name=>{
            if (!preparing || !Shell.IsVisible || Btn("Accept").IsVisible) return;
            current=name;
            Label("Message").Text="Скачиваю "+name+"…\n\nПосле проверки файлов выберите сборку или создайте новую.";
        });
        try {
            var jars=await Task.Run(()=>Online.Download(Catalog.Version,((IProgress<string>)progress).Report));
            if (!Shell.IsVisible) return;
            Online.Stage(source,Catalog.Version,jars,Catalog.Files);
        } catch (Exception error) {
            Online.Cleanup(source,Catalog.Files);
            if (!Shell.IsVisible) return;
            Show("Accept",true);
            string reason=error is WebException ? "Проверьте подключение к GitHub и maven.fabricmc.net." : error.Message;
            Prompt("Не удалось подготовить моды",current+"\n"+reason+"\n\nВаша сборка не изменилась.","Повторить",LoadOnline);
            return;
        }
        preparing=false;
        Show("Accept",true);
        Btn("Cancel").Content="Назад";
        Dismiss();
        Review();
    }
}
#endif
