package rinko;

import com.formdev.flatlaf.FlatLightLaf;
import java.io.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.swing.SwingUtilities;
import javax.imageio.ImageIO;
import static rinko.Mods.*;
import static rinko.Launchers.*;

public class LinuxTests {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static void fake(Path file,String id,String version) throws Exception {
        try(ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(file))){
            zip.putNextEntry(new ZipEntry("fabric.mod.json"));
            zip.write(("{\"id\":\""+id+"\",\"version\":\""+version+"\"}").getBytes("UTF-8"));
        }
    }
    static void expectFailure(RunnableIO action) throws Exception {
        try{action.run();throw new AssertionError("Refusal expected");}catch(IOException expected){}
    }
    interface RunnableIO { void run() throws Exception; }
    static String request(String version,boolean fromPage) throws Exception {
        try(Socket sock=new Socket("127.0.0.1",WindowBridge.PORT)){
            String body="{\"colors\":\"\",\"version\":\""+version+"\",\"check_only\":false}";
            String req="POST /v1/open-installer HTTP/1.1\r\nHost: 127.0.0.1:"+WindowBridge.PORT+
                "\r\nContent-Type: application/json\r\nX-Rinko-Bridge: 1\r\n"+
                (fromPage?"Origin: https://example.org\r\n":"")+"Content-Length: "+body.length()+"\r\n\r\n"+body;
            sock.setSoTimeout(3000);
            sock.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
            return new String(read(sock.getInputStream(),4096),"UTF-8");
        }
    }
    static Installer ui;
    public static void main(String[] args)throws Exception{
        String version=config.getProperty("rinko.version");
        Path temp=Files.createTempDirectory("rinko-test-"),data=temp.resolve(".local/share");
        Path jars=Paths.get(args[0]);
        List<Item> items=new ArrayList<>();
        for(String id:Arrays.asList("rinko","byakushiki","fabric-api")){
            String v=config.getProperty(id+".version");
            items.add(new Item(id,v,config.getProperty(id+".sha256"),Files.readAllBytes(jars.resolve(id+"-"+v+".jar"))));
        }
        Path prism=Files.createDirectories(data.resolve("PrismLauncher"));
        Files.write(prism.resolve("prismlauncher.cfg"),"InstanceDir=custom\n".getBytes("UTF-8"));
        Path sample=Create.build(PRISM,prism.resolve("custom"),"Лесная поляна",items);
        Create.build(MMC,temp.resolve("MultiMC/instances"),"New",items);
        Create.build(PRISM,temp.resolve(".var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher/instances"),"Flatpak",items);
        Path official=Files.createDirectories(temp.resolve(".minecraft"));
        Path file=official.resolve("launcher_profiles.json");
        Files.write(file,"{\"profiles\":{\"old\":{\"name\":\"untouched\"}},\"settings\":{\"test\":true}}".getBytes("UTF-8"));
        Create.build(OFFICIAL,official,"Новая сборка",items);
        check(obj(json(file),"profiles").size()==2&&obj(json(file),"settings").has("test"));
        expectFailure(()->Create.build(OFFICIAL,official,"Новая сборка",items));
        for(String group:Arrays.asList(MODRINTH,CURSE,AT)){
            Path archive=Create.build(group,temp,group,items);
            try(ZipFile zip=new ZipFile(archive.toFile())){
                check(zip.size()==4&&zip.getEntry(group.equals(MODRINTH)?"modrinth.index.json":"manifest.json")!=null);
            }
        }
        Launchers catalog=new Launchers(temp,data);
        List<Instance> list=catalog.discover();
        check(list.size()==4);
        for(Instance i:list)check(i.validate()&&!new Plan(i,items).needed());
        Path unknown=Files.createDirectories(temp.resolve("unverified/mods"));
        Plan unverified=new Plan(manual(unknown),items);
        check(!unverified.verified&&unverified.changes.get(0).contains("Fabric Loader"));
        Path mods=sample.resolve(".minecraft/mods");
        for(Item item:items)Files.delete(mods.resolve(item.name));
        fake(mods.resolve("one.jar"),"rinko","0.1");
        fake(mods.resolve("two.jar"),"tungstenbot","0.1");
        fake(mods.resolve("third.jar"),"someoneelse","0.1");
        fake(mods.resolve("new-api.jar"),"fabric-api","0.116.19+1.21.1");
        Plan plan=new Plan(manual(mods),items);
        check(plan.old.size()==2&&plan.add.size()==2);
        fake(mods.resolve("one.jar"),"rinko","0.2");
        expectFailure(plan::apply);
        Path copy=new Plan(manual(mods),items).apply();
        check(Files.exists(copy.resolve("one.jar"))&&Files.exists(copy.resolve("two.jar"))&&Files.exists(mods.resolve("third.jar"))
            &&Files.exists(mods.resolve("new-api.jar"))&&!new Plan(manual(mods),items).needed());
        expectFailure(()->Create.build(MMC,temp,"../bad",items));
        System.out.println("PASS Linux profiles, Flatpak, custom Prism root, import formats, stale plan, backup and ID update");
        if(args.length>1) {
            System.setProperty("flatlaf.useNativeLibrary","false");
            SwingUtilities.invokeAndWait(()->{
                FlatLightLaf.setup();ui=new Installer(temp,data,version,false);ui.items=items;ui.mode(false);
                ui.frame.setLocation(-3000,-3000);ui.frame.setVisible(true);
            });
            try(WindowBridge listener=new WindowBridge(version,ui::restore)) {
                Thread.sleep(650);
                SwingUtilities.invokeAndWait(()->{
                    try{
                        BufferedImage img=new BufferedImage(ui.frame.getWidth(),ui.frame.getHeight(),BufferedImage.TYPE_INT_RGB);
                        ui.frame.paint(img.createGraphics());ImageIO.write(img,"png",Paths.get(args[1]).toFile());
                    }catch(Exception e){throw new RuntimeException(e);}
                    ui.frame.setState(java.awt.Frame.ICONIFIED);
                });
                check(request(version,true).contains("400 Error"));
                check(request("1.0",false).contains("409 Error"));
                check(request(version,false).endsWith("rinko-setup-opened"));
                Thread.sleep(350);
                SwingUtilities.invokeAndWait(()->check(ui.frame.getState()==java.awt.Frame.NORMAL));
                System.out.println("PASS Linux Swing, restore minimized window and close listener");
            }finally{SwingUtilities.invokeAndWait(()->ui.close());}
        }
        if(args.length>2){
            List<Item> fetched=download(version,System.out::println);
            check(fetched.size()==3);
            System.out.println("PASS Linux download and integrity");
        }
        try(java.util.stream.Stream<Path> paths=Files.walk(temp)){
            for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(p);
        }
    }
}
