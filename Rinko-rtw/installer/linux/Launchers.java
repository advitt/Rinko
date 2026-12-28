package rinko;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static rinko.Mods.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

final class Launchers {
    static final String PRISM="Prism Launcher", MMC="MultiMC", OFFICIAL="Minecraft Launcher",
        MODRINTH="Modrinth", CURSE="CurseForge", AT="ATLauncher", LEGACY="Legacy Launcher",
        GD="GDLauncher", FTB="FTB App", OTHER="Другая папка";
    final Path home,data;
    final Map<String,Path> targets=new LinkedHashMap<>();
    private final List<Instance> found=new ArrayList<>();
    private final Set<Path> seen=new HashSet<>();
    Launchers(Path home,Path data){this.home=home;this.data=data;}
    static String property(Path path,String key,String fallback) {
        if(Files.isRegularFile(path,NOFOLLOW_LINKS))try(BufferedReader reader=Files.newBufferedReader(path)){
            String line;
            while((line=reader.readLine())!=null){
                if(line.startsWith(key+"=")){
                    String value=line.substring(key.length()+1).trim().replace("\"","");
                    if(!value.isEmpty())return value;
                }
            }
        }catch(IOException ignored){}
        return fallback;
    }
    static Path game(Path dir){
        for(String folder:Arrays.asList(".minecraft","minecraft","instance"))
            if(Files.isDirectory(dir.resolve(folder),NOFOLLOW_LINKS))return dir.resolve(folder);
        return Files.exists(dir.resolve("mmc-pack.json"))?dir.resolve(".minecraft"):dir;
    }
    static Path profileFile(Path dir){
        Path standard=dir.resolve("launcher_profiles.json");
        return Files.isRegularFile(standard,NOFOLLOW_LINKS)?standard:dir.resolve("launcher_profiles_microsoft_store.json");
    }
    static boolean compatible(String v) {
        String[] parts=v.split("[+-]")[0].split("\\.");
        try {
            if(parts.length!=3)return false;
            int a=Integer.parseInt(parts[0]),b=Integer.parseInt(parts[1]),c=Integer.parseInt(parts[2]);
            return a>0 || (a==0 && (b>16||b==16&&c>=7));
        } catch(NumberFormatException e){return false;}
    }
    static String fabric(JsonObject profile){
        String prefix="net.fabricmc:fabric-loader:";
        for(JsonElement lib:array(profile,"libraries")){
            String n=text(lib.getAsJsonObject(),"name");
            if(n.startsWith(prefix))return n.substring(prefix.length());
        }
        return "";
    }
    static class Instance {
        final String launcher,name;
        final Path game,root;
        final String officialKey;
        Instance(String launcher,String name,Path root,Path game,String key){
            this.launcher=launcher;this.name=name;this.root=root;this.game=game;this.officialKey=key;
        }
        public String toString(){return launcher+"  /  "+name;}
        boolean validate() throws IOException {
            checkPath(root);
            if(!Files.isDirectory(root,NOFOLLOW_LINKS))throw new IOException("Папка сборки недоступна.");
            String mc="",loader="";
            if(officialKey!=null) {
                JsonObject item=obj(obj(json(profileFile(root)),"profiles"),officialKey);
                String ver=text(item,"lastVersionId");
                if(!game.equals(root.resolve(text(item,"gameDir")).normalize())||!ver.matches("[a-zA-Z0-9._+-]+"))
                    throw new IOException("Профиль изменился. Обновите список.");
                Path file=root.resolve("versions").resolve(ver).resolve(ver+".json");
                checkPath(file);
                if(Files.exists(file)){
                    JsonObject j=json(file);mc=text(j,"inheritsFrom");loader=fabric(j);
                } else if(ver.startsWith("fabric-loader-") && ver.endsWith("-"+MC)){
                    mc=MC;loader=ver.substring(14,ver.length()-MC.length()-1);
                }
            } else if(Files.isRegularFile(root.resolve("mmc-pack.json"),NOFOLLOW_LINKS)){
                for(JsonElement row:array(json(root.resolve("mmc-pack.json")),"components")){
                    JsonObject entry=row.getAsJsonObject();
                    if("net.minecraft".equals(text(entry,"uid")))mc=text(entry,"version");
                    if("net.fabricmc.fabric-loader".equals(text(entry,"uid")))loader=text(entry,"version");
                }
            } else if(Files.isRegularFile(game.resolve("minecraftinstance.json"),NOFOLLOW_LINKS)){
                JsonObject j=json(game.resolve("minecraftinstance.json")),l=obj(j,"baseModLoader");
                mc=text(j,"gameVersion");if(mc.isEmpty())mc=text(l,"minecraftVersion");
                String type=text(l,"name");
                if(type.startsWith("fabric-"))loader=type.split("-")[1];
                else if(text(l,"type").equals("4"))loader=text(l,"forgeVersion");
            } else if(Files.isRegularFile(game.resolve("profile.json"),NOFOLLOW_LINKS)){
                JsonObject j=json(game.resolve("profile.json"));
                mc=text(j,"game_version");
                if("fabric".equalsIgnoreCase(text(j,"loader")))loader=text(j,"loader_version");
            } else if(launcher.equals(AT)&&Files.isRegularFile(game.resolve("instance.json"),NOFOLLOW_LINKS)){
                JsonObject j=json(game.resolve("instance.json"));
                mc=text(j,"inheritsFrom"); if(mc.isEmpty())mc=text(j,"id");
                loader=fabric(j);
            } else if(launcher.equals(PRISM)||launcher.equals(MMC)){
                throw new IOException("Не найден mmc-pack.json. Выберите папку сборки.");
            } else {
                if(!Files.isDirectory(game.resolve("mods"))&&!Files.exists(game.resolve("options.txt"))&&
                    !Files.isDirectory(game.resolve("saves"))&&!Files.isDirectory(game.resolve("versions")))
                    throw new IOException("Выберите каталог игры или его папку mods.");
                return false;
            }
            if(!MC.equals(mc)||!compatible(loader))throw new IOException("Нужна сборка Minecraft "+MC+" с Fabric Loader 0.16.7 или новее.");
            return true;
        }
    }
    static Instance manual(Path path) throws IOException {
        Path root=path.toAbsolutePath().normalize();
        if(root.endsWith("mods"))root=root.getParent();
        if(root!=null && root.getParent()!=null && (root.endsWith(".minecraft")||root.endsWith("minecraft")) &&
            Files.exists(root.getParent().resolve("mmc-pack.json")))root=root.getParent();
        if(root==null||root.getParent()==null)throw new IOException("Выберите папку игры.");
        String group=Files.exists(root.resolve("mmc-pack.json"))?PRISM:Files.exists(root.resolve("instance.json"))?AT:OTHER;
        return new Instance(group,root.getFileName().toString(),root,game(root),null);
    }
    void scan(String group,Path dir){
        if(!Files.isDirectory(dir))return;
        try(DirectoryStream<Path> dirs=Files.newDirectoryStream(dir)){
            for(Path root:dirs)try{
                if(!Files.isDirectory(root,NOFOLLOW_LINKS)||root.endsWith("rinko-backups"))continue;
                Path game=game(root);
                String name=property(root.resolve("instance.cfg"),"name",root.getFileName().toString());
                for(String file:Arrays.asList("profile.json","minecraftinstance.json","instance.json")){
                    if(!Files.isRegularFile(game.resolve(file),NOFOLLOW_LINKS))continue;
                    JsonObject j=json(game.resolve(file));
                    String title=text(group.equals(AT)?obj(j,"launcher"):j,"name");
                    if(!title.trim().isEmpty())name=title;
                    break;
                }
                if(seen.add(game))found.add(new Instance(group,name,root,game,null));
            }catch(IOException|RuntimeException ignored){}
        }catch(IOException ignored){}
    }
    void mmc(String group,Path root){
        Path base=root.resolve(property(root.resolve(group.equals(PRISM)?"prismlauncher.cfg":"multimc.cfg"),"InstanceDir","instances")).normalize();
        if(!targets.containsKey(group)||!Files.exists(targets.get(group))&&Files.isDirectory(base))targets.put(group,base);
        scan(group,base);
    }
    void official(Path dir){
        Path file=profileFile(dir);
        if(!Files.isRegularFile(file,NOFOLLOW_LINKS))return;
        if(!Files.exists(profileFile(targets.get(OFFICIAL))))targets.put(OFFICIAL,dir);
        try{
            for(Map.Entry<String,JsonElement> pair:obj(json(file),"profiles").entrySet()){
                JsonObject p=pair.getValue().getAsJsonObject();
                Path folder=dir.resolve(text(p,"gameDir")).normalize();
                String version=text(p,"lastVersionId"),name=text(p,"name");
                if(!version.toLowerCase(Locale.ROOT).contains("fabric"))continue;
                found.add(new Instance(OFFICIAL,(name.isEmpty()?version:name)+(folder.equals(dir)?" · .minecraft/mods":""),dir,folder,pair.getKey()));
                seen.add(folder);
            }
        }catch(IOException|RuntimeException ignored){}
    }
    List<Instance> discover(){
        targets.clear();found.clear();seen.clear();
        Path flat=home.resolve(".var/app"),downloads=home.resolve("Downloads");
        mmc(PRISM,data.resolve("PrismLauncher"));
        mmc(PRISM,flat.resolve("org.prismlauncher.PrismLauncher/data/PrismLauncher"));
        mmc(PRISM,home.resolve(".PrismLauncher"));
        mmc(MMC,data.resolve("multimc"));mmc(MMC,home.resolve("MultiMC"));mmc(MMC,home.resolve(".multimc"));
        targets.put(OFFICIAL,home.resolve(".minecraft"));
        official(home.resolve(".minecraft"));official(flat.resolve("com.mojang.Minecraft/.minecraft"));
        for(String group:Arrays.asList(MODRINTH,CURSE,AT))targets.put(group,downloads);
        for(String path:Arrays.asList("ModrinthApp","com.modrinth.theseus","Modrinth App")) {
            scan(MODRINTH,data.resolve(path+"/profiles"));
            scan(MODRINTH,flat.resolve("com.modrinth.ModrinthApp/data/"+path+"/profiles"));
        }
        scan(CURSE,home.resolve("curseforge/minecraft/Instances"));scan(CURSE,home.resolve("CurseForge/minecraft/Instances"));
        scan(AT,data.resolve("ATLauncher/instances"));scan(AT,home.resolve(".local/share/ATLauncher/instances"));
        scan(AT,flat.resolve("com.atlauncher.ATLauncher/data/ATLauncher/instances"));
        scan(FTB,home.resolve(".ftba/instances"));
        scan(GD,data.resolve("gdlauncher_carbon/data/instances"));scan(GD,data.resolve("gdlauncher_next/instances"));
        Path legacy=home.resolve(".tlegacy/Minecraft");
        if(Files.isDirectory(legacy)&&seen.add(legacy))found.add(new Instance(LEGACY,"Minecraft",legacy,legacy,null));
        for(String group:Arrays.asList(FTB,GD,LEGACY,OTHER))targets.put(group,home.resolve("Rinko"));
        found.sort(Comparator.comparing(i->i.toString().toLowerCase(Locale.ROOT)));
        return new ArrayList<>(found);
    }
}
