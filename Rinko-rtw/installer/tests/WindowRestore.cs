using System;
using System.IO;
using System.Windows;
using System.Windows.Threading;
class Tests {
    [STAThread] static int Main(string[] args) {
        var app=new Application();
        Catalog.Version=Online.DefaultVersion;
        var ui=new Installer(args[0],Path.Combine(args[0],"staging"),"");
        var window=ui.Shell;
        window.ShowInTaskbar=false;
        window.ShowActivated=false;
        window.WindowStartupLocation=WindowStartupLocation.Manual;
        window.Left=-5000;window.Top=-5000;
        window.WindowState=WindowState.Minimized;
        if(!PanelHost.Listen(app,ui))return 2;
        DateTime end=DateTime.UtcNow.AddSeconds(50);
        bool success=false;
        var fields=System.Reflection.BindingFlags.Instance|System.Reflection.BindingFlags.NonPublic;
        var palette=typeof(Installer).GetField("palette",fields);
        var dark=typeof(Installer).GetField("dark",fields);
        var timer=new DispatcherTimer{Interval=TimeSpan.FromMilliseconds(100)};
        timer.Tick+=delegate {
            success=window.WindowState==WindowState.Normal && palette.GetValue(ui)!=null
                && ((bool)dark.GetValue(ui)==(args.Length>1 && args[1]=="night"));
            if(success||DateTime.UtcNow>end){timer.Stop();window.Close();}
        };
        window.Loaded+=delegate {
            window.Dispatcher.BeginInvoke(DispatcherPriority.ApplicationIdle,new Action(delegate{
                window.WindowState=WindowState.Minimized;
                if(window.WindowState!=WindowState.Minimized || palette.GetValue(ui)!=null){window.Close();return;}
                Console.WriteLine("Listening");timer.Start();
            }));
        };
        app.Run(window);
        return success?0:3;
    }
}
