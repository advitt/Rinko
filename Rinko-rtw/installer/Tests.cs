using System;
using System.IO;
using System.Linq;

class Tests {
    static void Check(bool ok, string name) {
        if (!ok) throw new Exception(name);
        Console.WriteLine("OK  " + name);
    }
    static void Reject(Action run, string name) {
        try { run(); } catch (IOException) { Check(true,name); return; }
        throw new Exception("Expected refusal: " + name);
    }
    static void CheckLaunchers(string root,string source) {
        var app=Path.Combine(root,"test");
        var items=Setup.Find(app);
        var moved=items.Single(i=>i.Name=="Modrinth  /  Сосны");
        Check(moved.Loader=="0.16.14" && moved.Minecraft=="1.21.1" && moved.Game.Contains("Custom"),"Modrinth SQLite active content and custom dir");
        Check(items.Any(i=>i.Name=="CurseForge  /  Test" && i.Problem==null && !i.Unverified),"CurseForge Fabric");
        Check(items.Single(i=>i.Name=="CurseForge  /  Neo").Problem!=null,"NeoForge blocked");
        Check(items.Single(i=>i.Name=="CurseForge  /  Old").Problem!=null,"old Fabric blocked");
        Check(items.Single(i=>i.Name.StartsWith("Legacy Launcher")).Loader=="0.17.0","Legacy custom directory");
        Check(items.Any(i=>i.Name=="ATLauncher  /  Islands" && i.Loader=="0.17.0"),"ATLauncher instance");
        Check(!items.Any(i=>i.Game.Contains("Excluded")),"unlisted launcher not discovered");
        var main=Path.Combine(app,".minecraft");
        var config=Path.Combine(main,"launcher_profiles.json");
        var original=File.ReadAllText(config);
        var local=items.Single(i=>i.Name=="Minecraft Launcher  /  Local");
        Check(local.Game.EndsWith("Separate") && local.Loader=="0.19.5","official custom game directory");
        var preview=Setup.Preview(moved,source,Catalog.Files);
        Setup.Install(moved,source,Catalog.Files,preview);
        Check(Setup.Preview(moved,source,Catalog.Files).Add.Count==0,"install to moved profile");
        var other=Setup.Preview(local,source,Catalog.Files);
        File.WriteAllText(config,original.Replace("Separate","Separate2"));
        Reject(()=>Setup.Install(local,source,Catalog.Files,other),"revalidate destination");
        File.WriteAllText(config,original);
        var targets=Setup.Targets(app);
        Check(targets.Where(t=>t.Site!=null).All(t=>new[]{"Prism","Minecraft Launcher","Modrinth","CurseForge","ATLauncher","MultiMC"}.Contains(t.Name)),"download allowlist");
        Check(targets.All(t=>t.Name!="TLauncher"),"unlisted launcher not offered");
        foreach (var target in targets) {
            var name="Новый "+target.Name;
            var path=Setup.Create(target,target.Root,name,source);
            Reject(()=>Setup.Create(target,target.Root,name,source),"duplicate "+target.Name);
            if (target.IsPack) {
                Check(File.Exists(path),"export "+target.Name);
            } else if (target.IsMmc || target.IsOfficial) {
                var item=Setup.Find(app).Single(i=>i.Name.EndsWith("  /  "+name));
                Check(item.Loader==Setup.LoaderVersion && item.Problem==null && Setup.Preview(item,source,Catalog.Files).Add.Count==0,"read new "+target.Name);
            } else {
                Check(Setup.Inspect(path).Unverified && Setup.Preview(Setup.Inspect(path),source,Catalog.Files).Add.Count==0,"separate directory "+target.Name);
            }
        }
        Check(Directory.GetFiles(main,"*.bak").Select(File.ReadAllText).Single()==original,"profile backup byte content");
        Check(File.ReadAllText(config).Contains("\"preferences\":{\"keep\":123}"),"preserve unknown launcher settings");
        var official=targets.Single(t=>t.IsOfficial);
        Reject(()=>Setup.Create(official,main,"Local",source),"duplicate official profile name");
        var created=Setup.Create(official,main,"Second",source);
        Check(Directory.Exists(created) && Directory.GetFiles(main,"*.bak").Length==2,"reuse existing Fabric definition");
        var store=Path.Combine(app,"Store");
        var storeFile=Path.Combine(store,"launcher_profiles_microsoft_store.json");
        Directory.CreateDirectory(store);
        File.WriteAllText(storeFile,"{\"profiles\":{}}");
        Setup.Create(official,store,"Store",source);
        Check(File.ReadAllText(storeFile).Contains("lastVersionId"),"Microsoft Store empty profiles");
        foreach (var invalid in new[]{"","..","CON","file.","bad\\folder","C:temp","bad\nline"})
            Reject(()=>Setup.Destination(official,main,invalid),"invalid name");
    }
    [STAThread] static int Main(string[] args) {
        try { Run(args); return 0; }
        catch (Exception error) { Console.Error.WriteLine(error); return 1; }
    }
    static void PanelRequests() {
        var palette="R1|D"+String.Concat(Enumerable.Repeat("|ABCDEF",12));
        var body="{\"version\":\""+Catalog.Version+"\",\"colors\":\""+palette+"\"}";
        var request="POST /v1/open-installer HTTP/1.1\r\nHost: 127.0.0.1:18765\r\n"+
            "X-Rinko-Bridge: 1\r\nContent-Type: application/json\r\nContent-Length: "+body.Length+"\r\n\r\n"+body;
        Func<string,OpenWindow> read=text=>{
            using (var stream=new MemoryStream(System.Text.Encoding.ASCII.GetBytes(text)))
                return PanelHost.Read(stream);
        };
        var open=read(request);
        Check(open!=null && open.version==Catalog.Version && open.colors==palette,"panel passes version and palette");
        Check(read(request.Replace("ABCDEF","XXXXXX"))==null,"invalid panel colors ignored");
        Check(read(request.Replace("X-Rinko-Bridge: 1\r\n",""))==null,"panel header required");
        Check(read(request.Replace("Host:","Origin: null\r\nHost:"))==null,"panel expects native request");
        Check(read(request.Substring(0,request.Length-1))==null,"incomplete panel request ignored");
    }
    static void CheckOnline(string root,string source) {
        bool night;
        Check(Online.Selection("Rinko-Setup-0.2.83-hug.15_dark (2).exe",out night)=="0.2.83-hug.15" && night,"duplicate installer keeps selection and theme");
        Check(Online.Selection("Rinko-Setup-0.3.0.exe",out night)=="0.3.0" && !night,"main version, light theme");
        Check(Online.Selection("Rinko-Setup_dark.exe",out night)==Online.DefaultVersion && night,"installer without feed");
        Check(Online.Selection("Rinko-Setup-1/foo.exe",out night)==Online.DefaultVersion && !night,"no path from name");
        var files=new System.Collections.Generic.Dictionary<string,string>();
        string path=Path.Combine(root,"staged");
        var jars=new[]{"rinko-","byakushiki-","fabric-api-"}.Select(prefix=>{
            string name=Catalog.Files.Keys.Single(f=>f.StartsWith(prefix));
            return new RemoteJar {Name=name,Digest=Catalog.Files[name],Bytes=File.ReadAllBytes(Path.Combine(source,name))};
        }).ToArray();
        Online.Stage(path,Catalog.Version,jars,files);
        Check(files.Count==3 && files.All(f=>Setup.Digest(Path.Combine(path,f.Key))==f.Value),"three verified JARs");
        Online.Cleanup(path,files);
        Check(!Directory.Exists(path) && files.Count==0,"clean temporary installer files");
        var digest=jars[1].Digest;
        jars[1].Digest=new string('0',64);
        Reject(()=>Online.Stage(path,Catalog.Version,jars,files),"installer rejects changed dependency");
        Online.Cleanup(path,files);
        jars[1].Digest=digest;
        jars[2].Digest=jars[1].Digest;
        jars[2].Bytes=jars[1].Bytes;
        Reject(()=>Online.Stage(path,Catalog.Version,jars,files),"installer rejects wrong dependency ID");
        File.WriteAllText(Path.Combine(path,"keep.txt"),"unrelated");
        Online.Cleanup(path,files);
        Check(Directory.GetFiles(path).Length==1 && File.Exists(Path.Combine(path,"keep.txt")),"retry keeps unrelated files");
    }
    static void Run(string[] args) {
        PanelRequests();
        var root = args[0];
        var source = Path.Combine(root,"kit","mods");
        CheckOnline(root,source);
        var files = Catalog.Files;
        var all = Setup.Find(root);
        var one = all.Single(i => i.Name == "Prism  /  Ринко");
        var mods = Path.Combine(one.Game,"mods");
        var jar = files.Keys.Single(f => f.StartsWith("rinko-"));
        Setup.VerifyRinko(Path.Combine(source,jar),Catalog.Version);
        Reject(() => Setup.VerifyRinko(Path.Combine(source,jar),"0.0.0"), "reject release with mismatched version");
        Reject(() => Setup.VerifyRinko(Path.Combine(source,"wrong.jar"),Catalog.Version), "reject other mod with matching version");
        Reject(() => Setup.VerifyRinko(Path.Combine(root,"old-addon.jar"),Catalog.Version), "reject old base dependency");
        var old = Path.Combine(mods,"custom-name.jar");
        Check(all.Count == 4 && one.Loader == "0.20.1" && one.Minecraft == "1.21.1", "Prism, Modrinth, custom directory");
        foreach (var other in all.Where(i => i.Problem != null))
            Reject(() => Setup.Preview(other, source, files), "reject " + other.Name);
        Check(all.Count(i=>i.Problem!=null)==2, "incompatible Minecraft and missing Fabric");
        Check(Setup.Inspect(Directory.GetParent(one.Game).FullName).Game == Setup.Inspect(mods).Game,"manual profile and mods selection");
        Reject(() => Setup.Inspect(root), "non-game directory");
        string colors=Path.Combine(root,"kit","Rinko.theme");
        bool night;
        File.WriteAllText(colors,"R1|D"+string.Concat(Enumerable.Repeat("|ABCDEF",12)));
        Check(Installer.ReadColors(colors,out night).Length==12 && night,"read palette from download");
        File.WriteAllText(colors,"R1|L"+string.Concat(Enumerable.Repeat("|123X56",12)));
        Check(Installer.ReadColors(colors,out night)==null,"ignore invalid color values");
        if (args.Length > 1) {
            var dialog = new Installer(root,source);
            dialog.Shell.ShowInTaskbar=false;
            dialog.Shell.ShowActivated=false;
            dialog.Shell.Opacity=0;
            dialog.Shell.Show();
            var view=(System.Windows.FrameworkElement)dialog.Shell.Content;
            Action<string> save=path=>{
                dialog.Shell.UpdateLayout();
                var bitmap=new System.Windows.Media.Imaging.RenderTargetBitmap((int)view.ActualWidth,(int)view.ActualHeight,96,96,System.Windows.Media.PixelFormats.Pbgra32);
                bitmap.Render(view);
                var encoder=new System.Windows.Media.Imaging.PngBitmapEncoder();
                encoder.Frames.Add(System.Windows.Media.Imaging.BitmapFrame.Create(bitmap));
                using(var file=File.Create(path)) encoder.Save(file);
            };
            Check(dialog.Shell.WindowStyle==System.Windows.WindowStyle.None && dialog.Shell.AllowsTransparency,"frameless window");
            var grid=(System.Windows.Controls.Grid)((System.Windows.Controls.Viewbox)view).Child;
            Action<string> dropdown=id=>{
                var box=(System.Windows.Controls.ComboBox)grid.FindName(id);
                var idle=System.Windows.Threading.DispatcherPriority.ApplicationIdle;
                box.Dispatcher.Invoke(idle,new Action(()=>{}));
                box.IsDropDownOpen=true;
                box.Dispatcher.Invoke(idle,new Action(()=>{}));
                dialog.Shell.UpdateLayout();
                var popup=(System.Windows.Controls.Primitives.Popup)box.Template.FindName("PART_Popup",box);
                popup.Child.Measure(new System.Windows.Size(700,400));
                popup.Child.UpdateLayout();
                Console.WriteLine(id+" popup open "+popup.IsOpen+" size "+popup.Child.DesiredSize+" visible "+box.IsVisible);
                Check(popup.IsOpen && popup.Child.DesiredSize.Width>100 && popup.Child.DesiredSize.Height>35,"popup "+id);
                box.IsDropDownOpen=false;
            };
            foreach (string id in new[]{"Theme","Minimize","Close","Reload"}) {
                var button=(System.Windows.Controls.Button)grid.FindName(id);
                var glyph=(System.Windows.Shapes.Path)button.Content;
                var middle=glyph.TranslatePoint(new System.Windows.Point(10,10),button);
                Check(Math.Abs(middle.X-button.ActualWidth/2)<.51 &&
                      Math.Abs(middle.Y-button.ActualHeight/2)<.51,"centered icon "+id);
            }
            var mark=(System.Windows.Controls.Viewbox)grid.FindName("Wordmark");
            Check(mark.IsVisible && mark.ActualWidth==74 && mark.ActualHeight==22,"compact Rinko wordmark");
            var browse=(System.Windows.Controls.Button)grid.FindName("Browse");
            var shape=(System.Windows.Controls.Border)browse.Template.FindName("Shape",browse);
            Check(shape.CornerRadius.TopLeft<=browse.ActualHeight/2,"compact folder button radius");
            dropdown("Filter");
            dropdown("Choices");
            var hint=(System.Windows.Controls.TextBlock)grid.FindName("Hint");
            Check(hint.Text.Contains("Закройте игру"),"polite install reminder");
            save(args[1]);
            dialog.Switch(true);
            dialog.Shell.UpdateLayout();
            dropdown("Launcher");
            dialog.SetTheme(true);
            save(args[1]+".new.png");
            dialog.Switch(false);
            save(args[1]+".dark.png");
            var install=(System.Windows.Controls.Button)grid.FindName("Install");
            install.RaiseEvent(new System.Windows.RoutedEventArgs(System.Windows.Controls.Button.ClickEvent));
            Check(((System.Windows.Controls.Grid)grid.FindName("Prompt")).IsVisible,"in-app installation confirmation");
            save(args[1]+".prompt.png");
            dialog.Shell.Close();
        }
        var create = Setup.Preview(one,source,files);
        Check(create.Old.Count==0 && create.Add.Count==3, "fresh profile");
        Setup.Install(one,source,files,create);
        var noop = Setup.Preview(one,source,files);
        Check(noop.Add.Count==0 && noop.Old.Count==0, "no duplicate installation");
        var current = Path.Combine(mods,jar);
        File.Move(current,old);
        File.AppendAllText(old,"older build");
        string before = Setup.Digest(old);
        var upgrade = Setup.Preview(one,source,files);
        Check(upgrade.Old.Single()==old && upgrade.Add.Single()==jar,"recognise renamed JAR by ID");
        Directory.CreateDirectory(current);
        Reject(() => Setup.Install(one,source,files,upgrade), "collision");
        Check(Setup.Digest(old)==before, "restore original after failed move");
        Directory.Delete(current,false);
        string backup = Setup.Install(one,source,files,upgrade);
        Check(Setup.Digest(Path.Combine(backup,"custom-name.jar"))==before && Setup.Digest(current)==files[jar], "upgrade and backup");
        Check(File.ReadAllText(Path.Combine(one.Game,"options.txt"))=="keep","settings preserved");
        var baseJar=files.Keys.Single(f=>f.StartsWith("byakushiki-"));
        var currentBase=Path.Combine(mods,baseJar);
        var legacy=Path.Combine(mods,"renamed-base.jar");
        var unrelated=Path.Combine(mods,"tungsten-bot-other.jar");
        File.Copy(Path.Combine(root,"other.jar"),unrelated);
        File.Move(currentBase,Path.Combine(root,"installed-base.jar"));
        File.Copy(Path.Combine(root,"previous.jar"),legacy);
        var migration=Setup.Preview(one,source,files);
        Check(migration.Old.Single()==legacy && migration.Add.Single()==baseJar,"upgrade legacy base by Fabric ID");
        var saved=Setup.Install(one,source,files,migration);
        Check(!File.Exists(legacy) && Setup.Digest(currentBase)==files[baseJar] &&
            Setup.Digest(Path.Combine(saved,Path.GetFileName(legacy)))==Setup.Digest(Path.Combine(root,"previous.jar")),
            "old base backed up and new base installed");
        File.Copy(Path.Combine(root,"previous.jar"),legacy);
        var duplicates=Setup.Preview(one,source,files);
        Check(duplicates.Add.Count==0 && duplicates.Old.Single()==legacy,"keep new base when both IDs exist");
        Setup.Install(one,source,files,duplicates);
        Check(!File.Exists(legacy) && File.Exists(currentBase) && File.Exists(unrelated) &&
            Setup.Preview(one,source,files).Old.Count==0, "keep unrelated Tungsten, no duplicate bases");
        CheckLaunchers(root,source);
        File.AppendAllText(Path.Combine(source,jar),"corrupted");
        Reject(() => Setup.Preview(one,source,files), "damaged download");
        Check(Setup.Digest(current)==files[jar],"installed JAR unchanged");
    }
}
