using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using System.Windows;
using System.Threading.Tasks;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Markup;
using System.Windows.Media.Imaging;
using System.Windows.Interop;
using Forms = System.Windows.Forms;

sealed partial class Installer {
    internal readonly Window Shell;
    readonly Grid view;
    readonly ComboBox filter, choices, launcher;
    readonly Button site, install;
    readonly TextBlock folder, hint, help, output, directory;
    readonly TextBox nameBox, location;
    readonly CheckBox confirm;
    readonly string source, app;
    string[] palette;
    bool preferDark;
    bool creating, dark, updating;
    int reviewId;
    Setup.Plan plan;
    List<Instance> found;
    Action accept;
    Target SelectedTarget { get { return launcher.SelectedItem as Target; } }
    Instance Selected { get { return choices.SelectedItem as Instance; } }
    T Get<T>(string id) where T:class { return (T)view.FindName(id); }
    Button Btn(string id) { return Get<Button>(id); }
    TextBlock Label(string id) { return Get<TextBlock>(id); }
    void Show(string id,bool visible) {
        Get<FrameworkElement>(id).Visibility=visible?Visibility.Visible:Visibility.Collapsed;
    }
    static readonly string[] Keys = "Background Surface Text Muted Line Accent On Raised Positive Error Hover Selected".Split(' ');
    static readonly string[] Light = "F8F6FD FFFFFF 201D28 686374 E4E0EC 5225C4 FFFFFF FFFFFF 25724C B32638 EFEAF8 E8DFFF".Split(' ');
    static readonly string[] Dark = "17151E 211E2B F3EEFF B9B2CA 393545 CBB9FF 33107D 292637 8DDBB3 FFADB2 39344C 443961".Split(' ');

    // Only RGB values travel with the kit. No styles, URLs, commands or user paths.
    internal static string[] ReadColors(string file,out bool night) {
        night=false;
        if (!File.Exists(file) || new FileInfo(file).Length!=88) return null;
        return ParseColors(File.ReadAllText(file),out night);
    }
    internal static string[] ParseColors(string value,out bool night) {
        night=false;
        if (string.IsNullOrEmpty(value)) return null;
        if (!Regex.IsMatch(value,@"\AR1\|[LD](\|[a-fA-F0-9]{6}){12}\z")) return null;
        night=value[3]=='D';
        return value.Split('|').Skip(2).ToArray();
    }
    static Color Rgb(string hex) { return (Color)ColorConverter.ConvertFromString("#"+hex); }
    static SolidColorBrush Solid(Color color) {
        var brush=new SolidColorBrush(color);
        brush.Freeze();
        return brush;
    }
    internal void RestoreWindow(string colors) {
        bool night;
        var next=ParseColors(colors,out night);
        if(next!=null) {
            palette=next;
            preferDark=night;
            SetTheme(night);
        }
        if (Shell.WindowState==WindowState.Minimized) Shell.WindowState=WindowState.Normal;
        Shell.Show();
        Shell.Activate();
    }
    internal void SetTheme(bool night) {
        dark=night;
        var fromHost=palette!=null && dark==preferDark;
        string[] colors=fromHost?palette:dark?Dark:Light;
        for (int i=0;i<Keys.Length;i++) view.Resources[Keys[i]]=Solid(Rgb(colors[i]));
        var bg=Rgb(colors[1]);
        var accent=Rgb(colors[5]);
        view.Resources["Soft"]=Solid(Color.FromRgb((byte)((9*bg.R+accent.R)/10),(byte)((9*bg.G+accent.G)/10),(byte)((9*bg.B+accent.B)/10)));
        Btn("Theme").ToolTip=(fromHost?"Тема Ринтавы  ·  ":"")+(night?"Включить светлую тему":"Включить тёмную тему");
        Get<System.Windows.Shapes.Path>("ThemeIcon").Data=Geometry.Parse(night?
            "M10 1.7 V3.9 M10 16.1 V18.3 M1.7 10 H3.9 M16.1 10 H18.3 M4.1 4.1 L5.7 5.7 M14.3 14.3 L15.9 15.9 M15.9 4.1 L14.3 5.7 M5.7 14.3 L4.1 15.9 M6.2 10 A3.8 3.8 0 1 1 13.8 10 A3.8 3.8 0 1 1 6.2 10":
            "M10 1.8 A8.1 8.1 0 1 0 18.2 10 A7.25 7.25 0 0 1 10 1.8 Z");
    }
    void Buttons() {
        foreach (var button in new[]{Btn("Existing"),Btn("New")}) {
            bool selected=button==(creating?Btn("New"):Btn("Existing"));
            button.SetResourceReference(Control.BackgroundProperty,selected?"Accent":"Background");
            button.SetResourceReference(Control.ForegroundProperty,selected?"On":"Muted");
        }
    }

    [STAThread] static void Main(string[] args) {
        var application=new Application();
#if PANEL
        PanelHost.Run(application,args);
#elif ONLINE
        RunOnline(application);
#else
        var installer=new Installer(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
            Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"mods"));
        application.Run(installer.Shell);
#endif
    }
    sealed class Owner : Forms.IWin32Window {
        public IntPtr Handle { get; set; }
    }
    internal Installer(string appData,string mods,string colors=null) {
        app=appData;
        source=mods;
        using (var stream=typeof(Installer).Assembly.GetManifestResourceStream("window.xaml"))
            view=(Grid)XamlReader.Load(stream);
        var bounds=SystemParameters.WorkArea;
        // Scale the whole dialog down on small laptop screens with high display scaling.
        double scale=Math.Min(1,Math.Min(bounds.Width/676,bounds.Height/632));
        view.Width=676;
        view.Height=632;
        Shell=new Window {
            Title="Rinko  ·  Установка",Background=Brushes.Transparent,WindowStyle=WindowStyle.None,
            AllowsTransparency=true,ResizeMode=ResizeMode.CanMinimize,WindowStartupLocation=WindowStartupLocation.CenterScreen,
            Width=676*scale,Height=632*scale,Content=new Viewbox{Child=view}
        };
        choices=Get<ComboBox>("Choices");
        filter=Get<ComboBox>("Filter");
        launcher=Get<ComboBox>("Launcher");
        site=Btn("Site");
        install=Btn("Install");
        folder=Label("Folder");
        hint=Label("Hint");
        help=Label("Help");
        output=Label("Output");
        directory=Label("DirectoryLabel");
        nameBox=Get<TextBox>("NameBox");
        location=Get<TextBox>("Location");
        confirm=Get<CheckBox>("Confirm");
        Label("Version").Text=Catalog.Version;
        palette=colors==null ? ReadColors(Path.Combine(Path.GetDirectoryName(mods),"Rinko.theme"),out preferDark)
            : ParseColors(colors,out preferDark);
        SetTheme(preferDark);
        Get<Grid>("TitleBar").MouseLeftButtonDown+=(sender,e)=>{
            if (e.LeftButton==MouseButtonState.Pressed) Shell.DragMove();
        };
        Shell.Loaded+=delegate {
            var icon=new RenderTargetBitmap(56,56,96,96,PixelFormats.Pbgra32);
            icon.Render(Get<Viewbox>("Logo"));
            Shell.Icon=icon;
#if ONLINE
            LoadOnline();
#else
            Review();
#endif
        };
        Btn("Theme").Click+=delegate { SetTheme(!dark); };
        Btn("Minimize").Click+=delegate { Shell.WindowState=WindowState.Minimized; };
        Btn("Close").Click+=delegate { Shell.Close(); };
        Btn("Existing").Click+=delegate { Switch(false); };
        Btn("New").Click+=delegate { Switch(true); };
        Btn("Reload").Click+=delegate { Reload(); };
        Btn("Pick").Click+=delegate { Browse(); };
        Btn("Browse").Click+=delegate { Browse(); };
        Btn("Cancel").Click+=delegate { CancelPrompt(); };
        Btn("Accept").Click+=delegate {
            var action=accept;
            Dismiss();
            if (action!=null) Run(action);
        };
        Shell.KeyDown+=(sender,e)=>{
            if (e.Key==Key.Escape && Get<Grid>("Prompt").IsVisible) CancelPrompt();
        };
        filter.SelectionChanged+=delegate { if(!updating) ListChoices(); };
        choices.SelectionChanged+=delegate { if(!updating) Review(); };
        confirm.Checked+=delegate { EnableInstall(); };
        confirm.Unchecked+=delegate { EnableInstall(); };
        launcher.SelectionChanged+=delegate {
            var t=SelectedTarget;
            if (t==null) return;
            Show("Site",t.Site!=null);
            directory.Text=t.IsOfficial?"Папка лаунчера (.minecraft)":t.IsMmc?"Каталог сборок (instances)":t.IsPack?"Куда сохранить файл импорта":"Родительская папка";
            Label("NewTitle").Text=t.IsPack?"Импорт в "+t.Name:t.IsOfficial||t.IsMmc?"Отдельная сборка":"Папка с модами";
            help.Text=t.Help;
            location.Text=t.Root;
            location.CaretIndex=location.Text.Length;
            CheckNew();
        };
        nameBox.TextChanged+=delegate { CheckNew(); };
        location.TextChanged+=delegate { CheckNew(); };
        site.Click+=delegate {
            if (SelectedTarget.Site!=null) Run(()=>Process.Start(new ProcessStartInfo(SelectedTarget.Site) { UseShellExecute=true }));
        };
        install.Click+=delegate { Run(AskInstall); };
        var targets=Setup.Targets(app);
        launcher.ItemsSource=targets;
        Reload();
        launcher.SelectedItem=targets.FirstOrDefault(t=>found.Any(i=>Group(i)==t.Name)) ?? targets[0];
        Switch(!found.Any(i=>i.Problem==null));
    }
    internal void Switch(bool fresh) {
        creating=fresh;
        Show("NewView",fresh);
        Show("ExistingView",!fresh);
        Buttons();
        if (fresh) {
            ++reviewId;
            var selected=launcher.Items.Cast<Target>().FirstOrDefault(t=>t.Name==(string)filter.SelectedItem);
            if (selected!=null) launcher.SelectedItem=selected;
            CheckNew();
        } else Review();
    }
    static string Group(Instance i) {
        int p=i.Name.IndexOf("  /  ",StringComparison.Ordinal);
        return p<0?"Своя папка":i.Name.Substring(0,p);
    }
    void Reload() {
        string previous=filter.SelectedItem as string;
        string path=Selected==null?null:Selected.Game;
        found=Setup.Find(app);
        updating=true;
        filter.Items.Clear();
        filter.Items.Add("Все лаунчеры");
        foreach (string label in found.Select(Group).Distinct().OrderBy(s=>s)) filter.Items.Add(label);
        filter.SelectedIndex=previous!=null && filter.Items.Contains(previous)?filter.Items.IndexOf(previous):0;
        updating=false;
        ListChoices(path);
    }
    void ListChoices(string path=null) {
        updating=true;
        choices.Items.Clear();
        foreach (var item in found.Where(i=>filter.SelectedIndex<=0 || Group(i)==(string)filter.SelectedItem))
            choices.Items.Add(item);
        var keep=choices.Items.Cast<Instance>().FirstOrDefault(i=>i.Game==path);
        if (keep!=null) choices.SelectedItem=keep;
        else if (choices.Items.Count>0) choices.SelectedIndex=0;
        updating=false;
        Review();
    }
    void Browse() {
        using (var dialog=new Forms.FolderBrowserDialog { Description=creating?directory.Text:"Укажите папку сборки, игры или mods",ShowNewFolderButton=creating }) {
            if (creating && Directory.Exists(location.Text)) dialog.SelectedPath=location.Text;
            if (dialog.ShowDialog(new Owner {Handle=new WindowInteropHelper(Shell).Handle})!=Forms.DialogResult.OK) return;
            if (creating) { location.Text=dialog.SelectedPath; location.CaretIndex=location.Text.Length; return; }
            try {
                var dir=new DirectoryInfo(dialog.SelectedPath);
                if (Setup.IgnoreCase.Equals(dir.Name,"mods")) dir=dir.Parent;
                if (dir==null) return;
                var known=found.Where(i=>Setup.IgnoreCase.Equals(dir.FullName,i.Game)).ToList();
                var item=known.FirstOrDefault() ?? Setup.Inspect(dialog.SelectedPath);
                updating=true;
                filter.SelectedIndex=0;
                updating=false;
                ListChoices(item.Game);
                if (!choices.Items.Contains(item)) choices.Items.Add(item);
                choices.SelectedItem=item;
            } catch (Exception error) { Prompt("Выбор папки",error.Message); }
        }
    }
    void EnableInstall() {
        install.IsEnabled=plan!=null && plan.Add.Count+plan.Old.Count>0 && (!Selected.Unverified || confirm.IsChecked==true);
    }
    void FileLine(string action,string filename) {
        string ink=action=="Оставить"?"Muted":action=="В копию"?"Text":"Accent";
        var row=new DockPanel { Margin=new Thickness(0,5,0,5),ToolTip=filename };
        var tag=new TextBlock{Text=action,Width=110,FontSize=13,FontWeight=FontWeights.SemiBold,VerticalAlignment=VerticalAlignment.Center};
        tag.SetResourceReference(TextBlock.ForegroundProperty,ink);
        var file=new TextBlock{Text=filename,TextTrimming=TextTrimming.CharacterEllipsis};
        row.Children.Add(tag);
        row.Children.Add(file);
        Get<StackPanel>("Files").Children.Add(row);
    }
    async void Review() {
        if (creating || !Shell.IsLoaded) return;
#if ONLINE
        if (preparing) return;
#endif
        int request=++reviewId;
        var item=Selected;
        plan=null;
        var lines=Get<StackPanel>("Files");
        lines.Children.Clear();
        Get<ScrollViewer>("Scroll").ScrollToHome();
        choices.ToolTip=item==null?null:item.ToString();
        folder.Text=item==null?"Сборок пока нет.":item.Game;
        folder.ToolTip=folder.Text;
        confirm.IsChecked=false;
        Show("Confirm",item!=null && item.Unverified);
        hint.Text="Закройте игру перед установкой. Старые версии сохранятся в папке rinko-backups.";
        install.Content="Установить";
        var title=Label("SummaryTitle");
        title.Text="Что изменится";
        string notice="Укажите папку игры или выберите «Новая сборка».";
        if (item!=null) {
            if (item.Note!=null) hint.Text="Закройте игру. "+item.Note;
            try {
                title.Text="Проверяю моды…";
                install.IsEnabled=false;
                // Offscreen rendering tests have no WPF application or dispatcher loop.
                var next=Application.Current==null ? Setup.Preview(item,source,Catalog.Files)
                    : await Task.Run(()=>Setup.Preview(item,source,Catalog.Files));
                if (request!=reviewId || creating || item!=Selected) return;
                plan=next;
                title.Text="Что изменится";
                foreach (var line in plan.Lines) {
                    var parts=line.Split(new[]{"   "},2,StringSplitOptions.None);
                    FileLine(parts[0],parts[1]);
                }
                if (plan.Add.Count+plan.Old.Count==0) {
                    title.Text="Все моды на месте";
                    install.Content="Уже установлено";
                    hint.Text="Запустите сборку и войдите в мир. Оставьте панель Rinko открытой.";
                } else if (plan.Old.Count>0) install.Content="Обновить";
            } catch (Exception error) {
                if (request!=reviewId || creating || item!=Selected) return;
                plan=null;
                title.Text="Проверьте сборку";
                notice=error.Message;
            }
        }
        if (plan==null) {
            var text=new TextBlock {TextWrapping=TextWrapping.Wrap,Text=notice,Margin=new Thickness(0,4,0,0)};
            text.SetResourceReference(TextBlock.ForegroundProperty,"Muted");
            lines.Children.Add(text);
        }
        EnableInstall();
    }
    void CheckNew() {
        if (!creating || SelectedTarget==null) return;
        var target=SelectedTarget;
        install.Content=target.Action;
        hint.Text="Rinko, Byakushiki и Fabric API\n"+
            (target.IsMmc || target.IsOfficial || target.IsPack?"Fabric Loader "+Setup.LoaderVersion:"Загрузчик выбирается в лаунчере");
        try {
            output.Text=Setup.Destination(target,location.Text,nameBox.Text);
            output.SetResourceReference(TextBlock.ForegroundProperty,"Muted");
            install.IsEnabled=true;
        } catch (Exception error) {
            output.Text=error.Message;
            output.SetResourceReference(TextBlock.ForegroundProperty,"Error");
            install.IsEnabled=false;
        }
    }
    void Prompt(string title,string body,string primary="Понятно",Action next=null) {
        accept=next;
        Label("PromptTitle").Text=title;
        Label("Message").Text=body;
        Btn("Accept").Content=primary;
        Show("Cancel",next!=null);
        Show("Main",false);
        Show("Prompt",true);
        Btn(next==null?"Accept":"Cancel").Focus();
    }
    void CancelPrompt() {
#if ONLINE
        if (preparing) { Shell.Close(); return; }
#endif
        Dismiss();
    }
    void Dismiss() {
        accept=null;
        Show("Prompt",false);
        Show("Main",true);
        install.Focus();
    }
    void Run(Action action) {
        try { action(); }
        catch (Exception error) {
            if (creating) CheckNew(); else Review();
            Prompt("Не удалось завершить действие",error.Message);
        }
    }
    void AskInstall() {
        if (!creating) {
            var item=Selected;
            var expected=plan;
            if (item==null || expected==null) return;
            Prompt(expected.Old.Count>0?"Обновить Rinko?":"Установить Rinko?",
                item.Name+"\n"+item.Game+"\n\n"+expected.Summary+"\n\n"+hint.Text,
                (string)install.Content,()=>{
                    string backup=Setup.Install(item,source,Catalog.Files,expected);
                    Review();
                    Prompt("Rinko установлен","Оставьте панель Rinko в Ринтаве открытой. Запустите сборку и войдите в мир Minecraft."+
                        (backup==null?"":"\n\nРезервная копия\n"+backup),"Готово");
                });
            return;
        }
        var t=SelectedTarget;
        string root=location.Text,name=nameBox.Text;
        string path=Setup.Destination(t,root,name);
        Prompt(t.Action+"?",t.Name+"\n"+path+"\n\n"+t.Help+"\n\n"+hint.Text,t.Action,()=>{
            Setup.Create(t,root,name,source);
            string next=t.IsPack?"Импортируйте файл через "+t.Name+".":t.IsMmc || t.IsOfficial?
                "Откройте лаунчер и выберите «"+name+"».":"Укажите эту папку как каталог игры и выберите Fabric 1.21.1 в лаунчере.";
            Reload();
            output.Text=(t.IsPack?"Файл импорта готов. ":"Сборка создана. ")+path;
            output.SetResourceReference(TextBlock.ForegroundProperty,"Positive");
            install.Content="Готово";
            install.IsEnabled=false;
            Prompt(t.IsPack?"Файл импорта готов":"Сборка создана",next+"\n\n"+path,"Открыть папку",
                ()=>Process.Start("explorer.exe","/select,\""+path+"\""));
        });
    }
}
