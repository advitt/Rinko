package rinko;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.zip.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

final class Mods {
    static final String MC="1.21.1", LOADER="0.16.14", LOADER_ID="fabric-loader-"+LOADER+"-"+MC;
    static final String VERSION_PATTERN="[0-9][A-Za-z0-9.+-]{0,47}";
    static final Properties config=new Properties();
    static final int LIMIT=32*1024*1024;
    static {
        try(InputStream in=Mods.class.getResourceAsStream("/catalog.properties")) { config.load(in); }
        catch(IOException e){ throw new ExceptionInInitializerError(e); }
    }
    static String text(JsonObject o,String key) {
        JsonElement v=o.get(key);
        return v!=null&&v.isJsonPrimitive()?v.getAsString():"";
    }
    static JsonObject obj(JsonObject o,String key) {
        return o.has(key)&&o.get(key).isJsonObject()?o.getAsJsonObject(key):new JsonObject();
    }
    static JsonArray array(JsonObject o,String key) {
        return o.has(key)&&o.get(key).isJsonArray()?o.getAsJsonArray(key):new JsonArray();
    }
    static JsonObject json(byte[] bytes) throws IOException {
        try {return JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject();}
        catch(RuntimeException e){throw new IOException("Не удалось прочитать JSON.",e);}
    }
    static byte[] read(InputStream stream,int max) throws IOException {
        try(InputStream in=stream; ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[32768];
            int n;
            while((n=in.read(buf))!=-1){
                if(n>max-out.size())throw new IOException("Файл слишком большой.");
                out.write(buf,0,n);
            }
            return out.toByteArray();
        }
    }
    static JsonObject json(Path file) throws IOException {
        return json(read(Files.newInputStream(file,NOFOLLOW_LINKS),4194304));
    }
    static String sha(byte[] bytes) {
        try {
            StringBuilder s=new StringBuilder();
            for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))s.append(String.format("%02x",b&255));
            return s.toString();
        } catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static String sha(Path file) throws IOException {return sha(read(Files.newInputStream(file,NOFOLLOW_LINKS),LIMIT));}
    static byte[] get(String url,int max,boolean redirect) throws IOException {
        HttpURLConnection h=(HttpURLConnection)new URL(url).openConnection();
        h.setInstanceFollowRedirects(false);
        h.setConnectTimeout(12000);
        h.setReadTimeout(30000);
        h.setRequestProperty("User-Agent","Rinko-Setup");
        try {
            int code=h.getResponseCode();
            if(redirect && code==302) {
                String next=h.getHeaderField("Location");
                if(next!=null && next.startsWith("https://release-assets.githubusercontent.com/"))
                    return get(next,max,false);
            }
            if(code!=200 || h.getContentLengthLong()>max)throw new IOException("Не удалось скачать файл. HTTP "+code);
            return read(h.getInputStream(),max);
        } finally {h.disconnect();}
    }
    static class Item {
        final String id,version,name,digest;
        final byte[] bytes;
        Item(String id,String version,String digest,byte[] bytes) throws IOException {
            this.id=id;this.version=version;this.name=id+"-"+version+".jar";this.digest=digest;this.bytes=bytes;
            if(!sha(bytes).equals(digest))throw new IOException("Не совпала контрольная сумма "+name);
            JsonObject meta=null;
            try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(bytes))){
                ZipEntry e;
                while((e=zip.getNextEntry())!=null){
                    if(e.getName().equals("fabric.mod.json")){meta=json(read(zip,1048576));break;}
                }
            }
            if(meta==null||!text(meta,"id").equals(id)||!text(meta,"version").equals(version)||
                (id.equals("rinko")&&!obj(meta,"depends").has("byakushiki")))
                throw new IOException("Проверьте версию и зависимости "+name);
        }
    }
    static List<Item> download(String version,Consumer<String> progress) throws IOException {
        if(!version.matches(VERSION_PATTERN))throw new IOException("Проверьте версию Rinko.");
        List<Item> items=new ArrayList<>();
        for(String id:Arrays.asList("rinko","byakushiki","fabric-api")){
            String v=id.equals("rinko")?version:config.getProperty(id+".version");
            String name=id+"-"+v+".jar", hash=config.getProperty(id+".sha256"), tag="v"+v;
            progress.accept(id+" "+v);
            if(id.equals("rinko")&&!v.equals(config.getProperty("rinko.version"))){
                hash="";
                String api="https://api.github.com/repos/advitt/Rinko/releases?per_page=50";
                JsonArray rows=JsonParser.parseString(new String(get(api,1048576,false),StandardCharsets.UTF_8)).getAsJsonArray();
                for(JsonElement row:rows){
                    JsonObject release=row.getAsJsonObject();
                    String t=text(release,"tag_name"),branch=text(release,"target_commitish");
                    if(!"false".equals(text(release,"draft"))||!(t.equals(v)||t.equals("v"+v))
                        ||!branch.matches("main|dev|[0-9a-fA-F]{40}"))continue;
                    for(JsonElement element:array(release,"assets")){
                        JsonObject asset=element.getAsJsonObject();
                        String d=text(asset,"digest");
                        if(text(asset,"name").equals(name)&&text(asset,"state").equals("uploaded")&&d.matches("sha256:[a-f0-9]{64}")){
                            tag=t;hash=d.substring(7);
                        }
                    }
                }
                if(hash.isEmpty())throw new IOException("Версия недоступна на GitHub.");
            }
            String url=id.equals("fabric-api")?"https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/"+v+"/"+name:
                "https://github.com/advitt/"+(id.equals("rinko")?"Rinko":"Byakushiki")+"/releases/download/"+tag+"/"+name;
            items.add(new Item(id,v,hash,get(url,LIMIT,!id.equals("fabric-api"))));
        }
        return items;
    }

    static void checkPath(Path p) throws IOException {
        for(Path here=p.toAbsolutePath().normalize();here!=null;here=here.getParent())
            if(Files.isSymbolicLink(here))throw new IOException("Выберите путь без символических ссылок. "+here);
    }
    static final class Plan {
        final Path mods;
        final List<Path> old=new ArrayList<>();
        final List<Item> add=new ArrayList<>();
        final List<String> changes=new ArrayList<>();
        final Map<Path,String> snapshot=new TreeMap<>();
        final Launchers.Instance instance;
        final boolean verified;
        final List<Item> items;
        Plan(Launchers.Instance instance,List<Item> items) throws IOException {
            this.instance=instance;this.items=items;
            mods=instance.game.resolve("mods");
            checkPath(mods);
            verified=instance.validate();
            if(!verified)changes.add("Версию сборки определить не удалось. Проверьте, что выбраны Minecraft "+MC+" и Fabric Loader 0.16.7 или новее.");
            Map<String,List<Path>> existing=new HashMap<>();
            if(Files.exists(mods,NOFOLLOW_LINKS))try(DirectoryStream<Path> paths=Files.newDirectoryStream(mods)){
                for(Path path:paths) {
                    if(!path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))continue;
                    if(!Files.isRegularFile(path,NOFOLLOW_LINKS))throw new IOException("Проверьте файл "+path.getFileName());
                    try(ZipFile zip=new ZipFile(path.toFile())){
                        ZipEntry e=zip.getEntry("fabric.mod.json");
                        if(e==null)continue;
                        JsonObject meta=json(read(zip.getInputStream(e),1048576));
                        String id=text(meta,"id");
                        if(id.equals("tungstenbot"))id="byakushiki";
                        if(!Arrays.asList("byakushiki","rinko","fabric-api").contains(id))continue;
                        if(id.equals("fabric-api")&&!text(meta,"version").endsWith("+"+MC))throw new IOException("Нужен Fabric API для "+MC);
                        snapshot.put(path,sha(path));
                        existing.computeIfAbsent(id,k->new ArrayList<>()).add(path);
                    } catch(ZipException e){throw new IOException("Повреждён JAR "+path.getFileName());}
                }
            }
            for(Item item:items){
                List<Path> found=existing.getOrDefault(item.id,Collections.emptyList());
                Path dest=mods.resolve(item.name);
                if(Files.exists(dest,NOFOLLOW_LINKS)&&!found.contains(dest))throw new IOException("Имя занято другим файлом. "+item.name);
                if(item.id.equals("fabric-api")&&found.size()>1)throw new IOException("Оставьте одну версию Fabric API.");
                Path keep=null;
                for(Path p:found){
                    if(keep==null&&(item.id.equals("fabric-api")||item.digest.equals(snapshot.get(p)))){
                        keep=p;changes.add("Оставить    "+p.getFileName());
                    } else {old.add(p);changes.add("В копию    "+p.getFileName());}
                }
                if(keep==null){add.add(item);changes.add("Установить    "+item.name);}
            }
        }
        boolean needed(){return !add.isEmpty()||!old.isEmpty();}
        Path apply() throws IOException {
            if(!needed())return null;
            Path game=mods.getParent();
            checkPath(game.resolve("rinko-backups"));
            Plan current=new Plan(instance,items);
            if(current.verified!=verified||!current.snapshot.equals(snapshot)||!current.old.equals(old)||!current.add.equals(add))
                throw new IOException("Состав сборки изменился. Обновите список и проверьте изменения.");
            Files.createDirectories(mods);
            Path temp=Files.createTempDirectory(game,".rinko-");
            Path backup=null;
            List<Path> moved=new ArrayList<>(),written=new ArrayList<>();
            try {
                for(Item item:add) {
                    Path stage=temp.resolve(item.name);
                    Files.write(stage,item.bytes,CREATE_NEW);
                    if(!sha(stage).equals(item.digest))throw new IOException("Не удалось проверить "+item.name);
                }
                if(!old.isEmpty())backup=Files.createTempDirectory(Files.createDirectories(game.resolve("rinko-backups")),"copy-");
                for(Path p:old) {
                    if(!snapshot.get(p).equals(sha(p)))throw new IOException("Сборка изменилась.");
                    Files.move(p,backup.resolve(p.getFileName()));moved.add(p);
                }
                for(Item item:add){
                    Path p=mods.resolve(item.name);
                    Files.move(temp.resolve(item.name),p);written.add(p);
                    if(!sha(p).equals(item.digest))throw new IOException("Ошибка записи "+item.name);
                }
                return backup;
            } catch(IOException ex) {
                boolean failed=false;
                for(Path p:written)try{Files.move(p,temp.resolve(p.getFileName()));}catch(IOException e){failed=true;}
                for(Path p:moved)try{Files.move(backup.resolve(p.getFileName()),p);}catch(IOException e){failed=true;}
                if(failed)throw new IOException("Проверьте резервную копию. "+backup,ex);
                throw ex;
            } finally {
                for(Item item:add)Files.deleteIfExists(temp.resolve(item.name));
                Files.deleteIfExists(temp);
            }
        }
    }
}
