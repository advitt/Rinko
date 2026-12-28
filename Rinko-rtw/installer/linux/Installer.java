package rinko;

import com.formdev.flatlaf.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.regex.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import static rinko.Launchers.*;
import static rinko.Mods.*;

public final class Installer {
    static final String ALL="Все лаунчеры";
    final JFrame frame=new JFrame("Rinko · Установка");
    final JPanel content=new JPanel(new BorderLayout(0,16)), title=new JPanel(new BorderLayout(12,0)),
        body=new JPanel(new BorderLayout(0,14)), box=new JPanel(new BorderLayout(0,8)), tabs=new JPanel(new GridLayout(1,2,4,0));
    final JButton theme=button("☾"),oldTab=button("Готовая сборка"),newTab=button("Новая сборка"),
        refresh=button("↻"),browse=button("Другая папка…"),action=button("Установить");
    final JComboBox<String> launcher=new JComboBox<>();
    final JComboBox<Instance> instances=new JComboBox<>();
    final JTextField name=new JTextField("Rinko");
    final JPanel input=clear(new CardLayout());
    final JLabel detail=new JLabel(),heading=new JLabel("Что изменится"),field=new JLabel("Сборка"),subtitle=new JLabel();
    final JTextArea lines=area(),hint=area();
    final Launchers catalog;
    final String version;
    WindowBridge bridge;
    boolean dark,creating,busy,working,updating,failed;
    List<Instance> found=new ArrayList<>();
    List<Item> items;
    Plan plan;
    Path base;
    int sequence;
    Color accent,on,ink,muted,surface,soft;
    static JButton button(String text) {
        JButton b=new JButton(text);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));b.setFocusPainted(false);
        b.setFont(b.getFont().deriveFont(Font.BOLD,14f));b.putClientProperty("JButton.buttonType","roundRect");return b;
    }
    static JTextArea area(){
        JTextArea t=new JTextArea();t.setEditable(false);t.setOpaque(false);t.setLineWrap(true);t.setWrapStyleWord(true);
        t.setFont(UIManager.getFont("Label.font").deriveFont(14f));return t;
    }
    static JPanel clear(LayoutManager layout){
        JPanel p=new JPanel(layout);p.setOpaque(false);return p;
    }
    static JPanel column(JLabel l,JComponent c){
        JPanel p=clear(new BorderLayout(0,6));p.add(l,BorderLayout.NORTH);p.add(c);
        c.setPreferredSize(new Dimension(195,42));return p;
    }
    static BufferedImage block(){
        BufferedImage b=new BufferedImage(54,54,BufferedImage.TYPE_INT_ARGB);
        Graphics2D g=b.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        int[] xs={3,27,51,27};
        g.setColor(new Color(0xA1DA65));g.fillPolygon(xs,new int[]{14,2,14,27},4);
        for(int side=0;side<2;side++){
            int[] x=side==0?new int[]{3,27,27,3}:new int[]{51,27,27,51};
            g.setColor(new Color(side==0?0xB47B52:0x885636));g.fillPolygon(x,new int[]{14,27,52,39},4);
            g.setColor(new Color(side==0?0x80BB50:0x5C9839));g.fillPolygon(x,new int[]{14,27,37,24},4);
            g.fillRect(side==0?9:37,25,6,6);
        }
        g.setColor(new Color(0xC7EA7A));g.fillPolygon(new int[]{12,18,24,18},new int[]{12,9,12,15},4);
        g.dispose();return b;
    }
    Installer(Path home,Path data,String version,boolean night){
        this.version=version;catalog=new Launchers(home,data);
        frame.setUndecorated(true);frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter(){public void windowClosing(WindowEvent e){close();}});
        frame.setIconImage(block());
        content.setBorder(new EmptyBorder(22,27,24,27));
        frame.setContentPane(content);
        title.setOpaque(false);
        title.add(new JLabel(new ImageIcon(block())),BorderLayout.WEST);
        JPanel labels=clear(new GridLayout(2,1));
        JLabel brand=new JLabel("Rinko");brand.setFont(brand.getFont().deriveFont(Font.BOLD,25f));
        labels.add(brand);subtitle.setText("Minecraft "+MC+"   ·   Fabric   ·   "+version);labels.add(subtitle);
        title.add(labels);
        JPanel buttons=clear(new FlowLayout(FlowLayout.RIGHT,5,6));
        JButton minimize=button("−"),exit=button("×");
        for(JButton b:new JButton[]{theme,minimize,exit}){
            b.setPreferredSize(new Dimension(36,36));b.setFont(new Font("Dialog",Font.PLAIN,20));b.setMargin(new Insets(0,0,0,0));
            buttons.add(b);
        }
        theme.setToolTipText("Сменить тему");minimize.setToolTipText("Свернуть");exit.setToolTipText("Закрыть");
        title.add(buttons,BorderLayout.EAST);
        MouseAdapter drag=new MouseAdapter(){
            Point offset;
            public void mousePressed(MouseEvent e){offset=SwingUtilities.convertPoint(title,e.getPoint(),frame);}
            public void mouseDragged(MouseEvent e){if(offset!=null)frame.setLocation(e.getXOnScreen()-offset.x,e.getYOnScreen()-offset.y);}
        };
        title.addMouseListener(drag);title.addMouseMotionListener(drag);
        content.add(title,BorderLayout.NORTH);
        tabs.setBorder(new EmptyBorder(5,5,5,5));
        tabs.putClientProperty("FlatLaf.style","arc: 48");
        tabs.add(oldTab);tabs.add(newTab);tabs.setPreferredSize(new Dimension(500,50));
        JPanel top=clear(new BorderLayout(0,14));top.add(tabs,BorderLayout.NORTH);
        JPanel fields=clear(new BorderLayout(12,0));fields.add(column(new JLabel("Лаунчер"),launcher),BorderLayout.WEST);
        JPanel values=clear(new BorderLayout(10,0));
        input.add(instances,"existing");input.add(name,"create");
        refresh.setPreferredSize(new Dimension(42,42));refresh.setMargin(new Insets(0,0,0,0));
        refresh.setFont(new Font("Dialog",Font.PLAIN,22));refresh.setToolTipText("Обновить сборки");
        values.add(input);values.add(refresh,BorderLayout.EAST);fields.add(column(field,values));
        top.add(fields);
        JPanel path=clear(new BorderLayout(10,0));detail.putClientProperty("html.disable",true);
        path.add(detail);path.add(browse,BorderLayout.EAST);top.add(path,BorderLayout.SOUTH);
        body.setOpaque(false);body.add(top,BorderLayout.NORTH);
        heading.setFont(heading.getFont().deriveFont(Font.BOLD,16f));
        box.setBorder(new EmptyBorder(18,18,18,18));box.putClientProperty("FlatLaf.style","arc: 38");
        box.add(heading,BorderLayout.NORTH);
        JScrollPane scroll=new JScrollPane(lines);
        scroll.setOpaque(false);scroll.getViewport().setOpaque(false);scroll.setBorder(new EmptyBorder(0,0,0,0));box.add(scroll);
        body.add(box);content.add(body);
        JPanel bottom=clear(new BorderLayout(14,0));hint.setRows(3);bottom.add(hint);
        action.setPreferredSize(new Dimension(200,48));bottom.add(action,BorderLayout.EAST);
        content.add(bottom,BorderLayout.SOUTH);
        minimize.addActionListener(e->frame.setState(Frame.ICONIFIED));
        exit.addActionListener(e->close());
        theme.addActionListener(e->applyTheme(!dark,null));
        oldTab.addActionListener(e->mode(false));newTab.addActionListener(e->mode(true));
        launcher.addActionListener(e->{if(!updating)filter();});
        instances.addActionListener(e->{if(!updating)review();});
        browse.addActionListener(e->choose());
        refresh.addActionListener(e->scan());
        name.getDocument().addDocumentListener(new javax.swing.event.DocumentListener(){
            public void insertUpdate(javax.swing.event.DocumentEvent e){review();}
            public void removeUpdate(javax.swing.event.DocumentEvent e){review();}
            public void changedUpdate(javax.swing.event.DocumentEvent e){review();}
        });
        action.addActionListener(e->{if(failed)load();else install();});
        applyTheme(night,null);
        frame.setSize(672,596);frame.setLocationRelativeTo(null);
        try {
            if(GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSPARENT))
                frame.setShape(new java.awt.geom.RoundRectangle2D.Double(0,0,frame.getWidth(),frame.getHeight(),44,44));
        } catch(UnsupportedOperationException ignored){}
        scan();
    }
    void close(){
        if(working)return;
        if(bridge!=null)try{bridge.close();}catch(IOException ignored){}
        frame.dispose();
    }
    void open(){
        frame.setVisible(true);
        try {bridge=new WindowBridge(version,this::restore);}
        catch(IOException e){frame.setTitle("Rinko · Управление из панели недоступно");}
        load();
    }
    void restore(String colors){
        if(!frame.isDisplayable())return;
        if(!colors.isEmpty())applyTheme(colors.charAt(3)=='D',colors.split("\\|"));
        frame.setState(Frame.NORMAL);frame.toFront();frame.requestFocus();
    }
    static void paint(JButton b,Color bg,Color fg){b.setBackground(bg);b.setForeground(fg);}
    void applyTheme(boolean night,String[] host){
        dark=night;
        if(night)FlatDarkLaf.setup();else FlatLightLaf.setup();
        String[] defaults=(night?"17151E 211E2B F3EEFF B9B2CA 393545 CBB9FF 33107D":"F8F6FD FFFFFF 201D28 686374 E4E0EC 5225C4 FFFFFF").split(" ");
        Color[] c=new Color[7];
        for(int i=0;i<7;i++)c[i]=new Color(Integer.parseInt(host==null?defaults[i]:host[i+2],16));
        soft=c[0];surface=c[1];ink=c[2];muted=c[3];accent=c[5];on=c[6];
        UIManager.put("Component.arc",24);UIManager.put("Button.arc",36);UIManager.put("Button.borderWidth",0);UIManager.put("TextComponent.arc",24);
        UIManager.put("Component.focusWidth",1);UIManager.put("Component.borderColor",c[4]);UIManager.put("Component.accentColor",accent);
        UIManager.put("ComboBox.background",soft);UIManager.put("TextField.background",soft);
        UIManager.put("Label.foreground",ink);UIManager.put("Button.background",surface);UIManager.put("Button.foreground",ink);
        SwingUtilities.updateComponentTreeUI(frame);
        lines.setBorder(new EmptyBorder(4,0,0,0));
        theme.setText(night?"☼":"☾");
        content.setBackground(surface);tabs.setBackground(soft);box.setBackground(soft);
        for(JComponent l:new JComponent[]{detail,hint,subtitle})l.setForeground(muted);
        lines.setForeground(ink);
        paint(action,accent,on);paint(refresh,soft,accent);paint(browse,soft,accent);
        colors();
    }
    void colors(){
        paint(creating?newTab:oldTab,accent,on);paint(creating?oldTab:newTab,soft,muted);
    }
    void scan(){
        found=catalog.discover();mode(found.isEmpty()||creating);
    }
    void mode(boolean create){
        creating=create;updating=true;
        colors();field.setText(create?"Название":"Сборка");
        ((CardLayout)input.getLayout()).show(input,create?"create":"existing");refresh.setVisible(!create);
        launcher.removeAllItems();
        if(!create)launcher.addItem(ALL);
        for(String key:catalog.targets.keySet())if(create||found.stream().anyMatch(i->i.launcher.equals(key)))launcher.addItem(key);
        updating=false;filter();
    }
    String group(){return (String)launcher.getSelectedItem();}
    void filter(){
        updating=true;instances.removeAllItems();
        if(creating)base=catalog.targets.get(group());
        else for(Instance i:found)if(ALL.equals(group())||i.launcher.equals(group()))instances.addItem(i);
        updating=false;review();
    }
    void choose(){
        JFileChooser f=new JFileChooser(creating&&base!=null?base.toFile():catalog.home.toFile());
        f.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);f.setFileHidingEnabled(false);
        if(f.showDialog(frame,"Выбрать")!=JFileChooser.APPROVE_OPTION)return;
        Path path=f.getSelectedFile().toPath();
        try{
            if(creating){base=path;review();}
            else {Instance item=manual(path);found.add(item);mode(false);instances.setSelectedItem(item);}
        }catch(Exception ex){error(ex);}
    }
    static <T> void background(Callable<T> work,Consumer<T> success,Consumer<Exception> failure){
        new SwingWorker<T,Void>(){
            protected T doInBackground() throws Exception {return work.call();}
            protected void done(){try{success.accept(get());}catch(Exception e){failure.accept(e.getCause() instanceof Exception?(Exception)e.getCause():e);}}
        }.execute();
    }
    void load(){
        failed=false;busy=true;action.setEnabled(false);action.setText("Подготовка…");
        lines.setText("Получаем моды с GitHub…");
        background(()->download(version,label->SwingUtilities.invokeLater(()->lines.setText("Загрузка и проверка    "+label))),
            downloaded->{items=downloaded;busy=false;review();},e->{
                busy=false;failed=true;action.setEnabled(true);action.setText("Повторить");
                lines.setText("Не удалось загрузить моды. Проверьте подключение к GitHub и Fabric.\n\n"+e.getMessage());
            });
    }
    void error(Exception e){lines.setText(e.getMessage());action.setEnabled(false);}
    void review(){
        if(updating||working)return;
        final int ticket=++sequence;
        final Instance item=(Instance)instances.getSelectedItem();
        Path path=creating?base:item!=null?item.game:null;
        detail.setText(path==null?"Выберите папку игры":path.toString());detail.setToolTipText(detail.getText());
        hint.setText("Закройте игру и лаунчер. Старые версии сохранятся в папке rinko-backups.");
        heading.setText(creating?"Новая сборка":"Что изменится");
        if(busy||failed)return;
        action.setEnabled(false);plan=null;
        if(items==null)return;
        if(creating){
            String ext=Create.extension(group());
            action.setText(ext.isEmpty()?"Создать сборку":"Создать "+ext);
            try {
                Path dest=Create.destination(group(),base,name.getText());
                String note=!ext.isEmpty()?"Импортируйте файл в выбранном лаунчере.":
                    group().equals(PRISM)||group().equals(MMC)||group().equals(OFFICIAL)?
                    "После создания откройте лаунчер. Новая сборка появится в списке.":"Укажите папку в лаунчере и выберите Fabric 1.21.1.";
                lines.setText(dest+"\n\n"+note+"\n\nRinko · Byakushiki · Fabric API");
                action.setEnabled(true);
            }catch(Exception e){error(e);}
        } else {
            action.setText("Установить");
            if(item==null){lines.setText("Выберите сборку или создайте новую.");return;}
            lines.setText("Проверяем сборку…");
            background(()->new Plan(item,items),p->{
                if(ticket!=sequence)return;
                plan=p;lines.setText(String.join("\n\n",p.changes));lines.setCaretPosition(0);
                action.setText(!p.needed()?"Установлено":p.old.isEmpty()?"Установить":"Обновить");
                action.setEnabled(p.needed());
            },e->{if(ticket==sequence)error(e);});
        }
    }
    void install(){
        final boolean create=creating;
        final Plan selection=plan;
        final String group=group(),title=name.getText();
        final Path dest;
        try{dest=create?Create.destination(group,base,title):selection.mods;}
        catch(Exception ex){error(ex);return;}
        JTextArea confirmation=area();confirmation.setColumns(34);confirmation.setLineWrap(true);confirmation.setWrapStyleWord(true);
        confirmation.setRows(9);
        confirmation.setText(create?lines.getText():dest+"\n\n"+String.join("\n\n",selection.changes));
        confirmation.setCaretPosition(0);
        if(JOptionPane.showConfirmDialog(frame,new JScrollPane(confirmation),"Подтвердите установку",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)!=0)return;
        working=true;
        JComponent[] controls={launcher,instances,refresh,browse,oldTab,newTab,action,name};
        for(JComponent c:controls)c.setEnabled(false);
        lines.setText("Установка…");
        Consumer<String> finish=result->{
            working=false;for(JComponent c:controls)c.setEnabled(true);
            review();++sequence;
            lines.setText(result);action.setEnabled(false);
        };
        background(()->{
            if(create){Create.build(group,base,title,items);return "Готово.\n"+dest;}
            Path backup=selection.apply();
            return "Моды установлены.\n"+dest+(backup!=null?"\n\nРезервная копия\n"+backup:"");
        },finish,e->finish.accept("Установка прервана.\n"+e.getMessage()+"\nОбновите список сборок."));
    }
    public static void main(String[] args) throws Exception {
        System.setProperty("flatlaf.useNativeLibrary","false");
        String filename=Paths.get(Installer.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getFileName().toString();
        Matcher m=Pattern.compile("Rinko-Setup(?:-Linux)?(?:-("+VERSION_PATTERN+"))?(_dark)?(?: \\([0-9]+\\))?\\.jar",Pattern.CASE_INSENSITIVE).matcher(filename);
        boolean match=m.matches();
        String v=match&&m.group(1)!=null?m.group(1):config.getProperty("rinko.version");
        boolean night=match&&m.group(2)!=null;
        Path home=Paths.get(System.getProperty("user.home"));
        String xdg=System.getenv("XDG_DATA_HOME");
        Path data=xdg==null||!Paths.get(xdg).isAbsolute()?home.resolve(".local/share"):Paths.get(xdg);
        SwingUtilities.invokeLater(()->{
            if(night)FlatDarkLaf.setup();else FlatLightLaf.setup();
            new Installer(home,data,v,night).open();
        });
    }
}
