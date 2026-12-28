// Window-only loopback integration for the Rinko Windows kit.
// The handler never accepts a command, executable, file, directory or installation plan.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Runtime.Serialization;
using System.Runtime.Serialization.Json;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Text.RegularExpressions;
using System.Linq;
using System.Windows;

[DataContract] sealed class OpenWindow {
    [DataMember(IsRequired=true)] public string version { get; set; }
    [DataMember(IsRequired=true)] public string colors { get; set; }
    [DataMember] public bool check_only { get; set; }
}

static class PanelHost {
    const int Port=18765;
    static Installer active;
    static volatile bool stopping;
    static readonly TcpListener Local=new TcpListener(IPAddress.Loopback,Port);

#if ONLINE
    // Only the running window listens. No background application, startup
    // entry or process launching, and no installation through this endpoint.
    internal static bool Listen(Application app,Installer window) {
        active=window;
        try {
            Local.ExclusiveAddressUse=true;
            Local.Start(4);
        } catch (SocketException) { return false; }
        window.Shell.Closed+=delegate { stopping=true; Local.Stop(); };
        new Thread(()=>Serve(app)) { IsBackground=true, Name="Rinko window requests" }.Start();
        return true;
    }
    static int Request(Application app, OpenWindow request) {
        if (request.version!=Catalog.Version) return 409;
        if (request.check_only) return 200;
        return app.Dispatcher.Invoke(new Func<int>(() => {
            if (stopping || !active.Shell.IsLoaded) return 503;
            active.RestoreWindow(request.colors);
            return 200;
        }));
    }
#else
    internal static void Run(Application app,string[] args) {
        if (args.Length==0) {
            if (Open(new OpenWindow { version=Catalog.Version,colors="" })==200) app.Run();
            else MessageBox.Show("Не удалось подготовить моды. Проверьте папку временных файлов.","Rinko");
            return;
        }
        int pid;
        if (args.Length!=2 || args[0]!="--panel" || !Int32.TryParse(args[1],out pid)) return;
        app.ShutdownMode=ShutdownMode.OnExplicitShutdown;
        try {
            using (var owner=Process.GetProcessById(pid)) {
                Local.ExclusiveAddressUse=true;
                Local.Start(4);
                owner.Exited+=delegate {
                    stopping=true;
                    Local.Stop();
                    app.Dispatcher.BeginInvoke(new Action(()=>{
                        if (active==null) app.Shutdown();
                        else app.ShutdownMode=ShutdownMode.OnLastWindowClose;
                    }));
                };
                owner.EnableRaisingEvents=true;
                var thread=new Thread(()=>Serve(app)) { IsBackground=true,Name="Rinko window requests" };
                thread.Start();
                app.Run();
            }
        } catch (ArgumentException) { /* The launcher has exited. */ }
          catch (SocketException) { /* Another Windows kit already owns the port. */ }
        finally { stopping=true; Local.Stop(); }
    }

    // A cold WPF start can exceed the extension query deadline. The listener
    // acknowledges work immediately. Status requests never schedule another window.
    static Task<int> launch;
    static string launchVersion;
    static readonly string Bundled=Catalog.Version;
    static readonly HashSet<string> Embedded=new HashSet<string>(Catalog.Releases.Keys);
    static int Request(Application app,OpenWindow request) {
        if (!Regex.IsMatch(request.version,@"\A[0-9][a-zA-Z0-9.+-]{0,47}\z")) return 422;
        if (launch!=null && !launch.IsCompleted)
            return launchVersion==request.version ? 202 : 409;
        if (request.check_only)
            return launch==null || launchVersion!=request.version ? 503 : launch.Result;
        launchVersion=request.version;
        launch=Task.Run(()=>{
            try {
                // No URL or path from the caller. Only the official public feed can
                // provide a new Rinko jar. Dependencies and the installer stay local.
                RemoteJar jar=null;
                if (!Embedded.Contains(request.version)) {
                    int status=app.Dispatcher.Invoke(new Func<int>(()=>active==null ? 0 : Open(request)));
                    if (status!=0) return status;
                    jar=RemoteJar.Load(request.version);
                }
                return app.Dispatcher.Invoke(new Func<int>(()=>Open(request,jar)));
            } catch (Exception) { return 503; }
        });
        return 202;
    }
#endif
    static void Serve(Application app) {
        while (!stopping) {
            try {
                using (var client=Local.AcceptTcpClient()) {
                    client.SendTimeout=client.ReceiveTimeout=1200;
                    using (var stream=client.GetStream()) {
                        int status=400;
                        try {
                            OpenWindow request=Read(stream);
                            if (request!=null && !stopping)
                                status=Request(app,request);
                        } catch (SerializationException) { }
                          catch (System.Xml.XmlException) { }
                        string message=status==200?"rinko-setup-opened":status==202?"rinko-setup-opening":"not-opened";
                        byte[] response=Encoding.ASCII.GetBytes("HTTP/1.1 "+status+(status==200?" OK":status==202?" Accepted":" Error")+
                            "\r\nContent-Type: text/plain\r\nCache-Control: no-store\r\nConnection: close\r\nContent-Length: "+
                            message.Length+"\r\n\r\n"+message);
                        stream.Write(response,0,response.Length);
                    }
                }
            } catch (IOException) { /* Incomplete request or closed client. */ }
              catch (SocketException) { if (stopping) return; }
              catch (ObjectDisposedException) { return; }
              catch (InvalidOperationException) { if (stopping) return; }
        }
    }
    // Expect the existing Rinko backend's bounded JSON POST. No CORS, browser
    // navigations, form submissions, redirects, forwarded origins or file URLs.
    internal static OpenWindow Read(Stream stream) {
        var watch=Stopwatch.StartNew();
        var data=new byte[4096];
        int length=0;
        for (;;) {
            if (length==data.Length || watch.ElapsedMilliseconds>2000) return null;
            int c=stream.ReadByte();
            if (c<0 || c>127) return null;
            data[length++]=(byte)c;
            if (length>=4 && c==10 && data[length-2]==13 && data[length-3]==10 && data[length-4]==13) break;
        }
        string[] lines=Encoding.ASCII.GetString(data,0,length-4).Split(new[]{"\r\n"},StringSplitOptions.None);
        if (lines[0]!="POST /v1/open-installer HTTP/1.1") return null;
        var headers=new Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
        for (int i=1;i<lines.Length;i++) {
            int sep=lines[i].IndexOf(':');
            if (sep<1) return null;
            string key=lines[i].Substring(0,sep).Trim();
            if (headers.ContainsKey(key)) return null;
            headers.Add(key,lines[i].Substring(sep+1).Trim());
        }
        string value;
        int count;
        if (!headers.TryGetValue("Host",out value) || value!="127.0.0.1:"+Port ||
            !headers.TryGetValue("X-Rinko-Bridge",out value) || value!="1" ||
            !headers.TryGetValue("Content-Type",out value) || value!="application/json" ||
            !headers.TryGetValue("Content-Length",out value) || !Int32.TryParse(value,out count) || count<2 || count>256 ||
            headers.ContainsKey("Transfer-Encoding") || headers.ContainsKey("Origin") || headers.ContainsKey("Sec-Fetch-Site")) return null;
        for (int i=0;i<count;) {
            if (watch.ElapsedMilliseconds>2000) return null;
            int n=stream.Read(data,i,count-i);
            if (n<=0) return null;
            i+=n;
        }
        using (var input=new MemoryStream(data,0,count)) {
            var request=(OpenWindow)new DataContractJsonSerializer(typeof(OpenWindow)).ReadObject(input);
            bool dark;
            if (request==null || request.version==null || request.colors==null ||
                (request.colors!="" && Installer.ParseColors(request.colors,out dark)==null)) return null;
            return request;
        }
    }
#if !ONLINE
    static int Open(OpenWindow request,RemoteJar remote=null) {
        if (stopping) return 503;
        if (active!=null) {
            if (Catalog.Version!=request.version) return 409;
            if (active.Shell.WindowState==WindowState.Minimized) active.Shell.WindowState=WindowState.Normal;
            active.Shell.Activate();
            return 200;
        }
        if (remote!=null) {
            var deps=Catalog.Releases[Bundled].Where(kv=>!kv.Key.StartsWith("rinko-",StringComparison.Ordinal))
                .ToDictionary(kv=>kv.Key,kv=>kv.Value);
            deps.Add(remote.Name,remote.Digest);
            Catalog.Releases[request.version]=deps;
        }
        Catalog.Version=request.version;
        var files=Catalog.Files;
        string dir=Path.Combine(Path.GetTempPath(),"Rinko-"+Guid.NewGuid().ToString("N"));
        try {
            Directory.CreateDirectory(dir);
            foreach (var file in files) {
                string target=Path.Combine(dir,file.Key);
                using (var input=remote!=null && file.Key==remote.Name ? new MemoryStream(remote.Bytes,false)
                        : typeof(PanelHost).Assembly.GetManifestResourceStream("jar."+file.Value))
                using (var output=new FileStream(target,FileMode.CreateNew,FileAccess.Write)) input.CopyTo(output);
                if (Setup.Digest(target)!=file.Value) throw new IOException("Повреждён мод");
            }
            if (remote!=null) Setup.VerifyRinko(Path.Combine(dir,remote.Name),request.version);
            active=new Installer(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),dir,request.colors);
            active.Shell.Closed+=delegate {
                active=null;
                if (!Embedded.Contains(request.version)) Catalog.Releases.Remove(request.version);
                Catalog.Version=Bundled;
                Cleanup(dir,files.Keys);
            };
            active.Shell.Show();
            active.Shell.Activate();
            return 200;
        } catch (Exception) {
            active=null;
            if (remote!=null) Catalog.Releases.Remove(request.version);
            Catalog.Version=Bundled;
            Cleanup(dir,files.Keys);
            return 503;
        }
    }
    static void Cleanup(string directory,IEnumerable<string> names) {
        try {
            foreach (string name in names) File.Delete(Path.Combine(directory,name));
            Directory.Delete(directory,false);
        } catch (IOException) { }
          catch (UnauthorizedAccessException) { }
    }
#endif
}
