package rinko;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static rinko.Mods.*;
import static rinko.Launchers.*;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

final class Create {
    static String extension(String group){
        return group.equals(MODRINTH)?".mrpack":group.equals(CURSE)||group.equals(AT)?".zip":"";
    }
    static Path destination(String group,Path base,String name) throws IOException {
        if(!name.matches("[\\p{L}\\p{N}_-][\\p{L}\\p{N} ._-]{0,63}")||name.endsWith(".")||name.endsWith(" "))
            throw new IOException("Укажите простое имя сборки до 64 символов.");
        if(!base.isAbsolute()||base.getParent()==null)throw new IOException("Выберите папку.");
        Path dest=(group.equals(OFFICIAL)?base.resolve("instances"):base).resolve(name+extension(group)).normalize();
        checkPath(dest);
        if(Files.exists(dest,LinkOption.NOFOLLOW_LINKS))throw new IOException("Такое имя уже занято.");
        return dest;
    }
    static byte[] jsonBytes(JsonObject obj){return obj.toString().getBytes(StandardCharsets.UTF_8);}
    static void pack(Path dest,String name,List<Item> items) throws IOException {
        boolean mr=dest.toString().endsWith(".mrpack");
        JsonObject doc=new JsonObject();
        doc.addProperty("name",name);doc.add("files",new JsonArray());
        if(mr){
            doc.addProperty("formatVersion",1);doc.addProperty("game","minecraft");doc.addProperty("versionId",items.get(0).version);
            JsonObject deps=new JsonObject();deps.addProperty("minecraft",MC);deps.addProperty("fabric-loader",LOADER);doc.add("dependencies",deps);
        }else{
            doc.addProperty("manifestType","minecraftModpack");doc.addProperty("manifestVersion",1);
            doc.addProperty("overrides","overrides");doc.addProperty("author","Rinko");doc.addProperty("version",items.get(0).version);
            JsonObject mc=new JsonObject();mc.addProperty("version",MC);
            JsonObject loader=new JsonObject();loader.addProperty("id","fabric-"+LOADER);loader.addProperty("primary",true);
            JsonArray arr=new JsonArray();arr.add(loader);mc.add("modLoaders",arr);doc.add("minecraft",mc);
        }
        Path tmp=Files.createTempFile(dest.getParent(),".rinko-",".tmp");
        try {
            try(ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(tmp))){
                zip.putNextEntry(new ZipEntry(mr?"modrinth.index.json":"manifest.json"));
                zip.write(jsonBytes(doc));zip.closeEntry();
                for(Item item:items){
                    zip.putNextEntry(new ZipEntry("overrides/mods/"+item.name));zip.write(item.bytes);zip.closeEntry();
                }
            }
            try(ZipFile zip=new ZipFile(tmp.toFile())){
                for(Item item:items)if(!sha(read(zip.getInputStream(zip.getEntry("overrides/mods/"+item.name)),LIMIT)).equals(item.digest))
                    throw new IOException("Проверка архива не прошла.");
            }
            Files.move(tmp,dest);
        } finally {Files.deleteIfExists(tmp);}
    }
    static void official(Path base,Path dest,String name) throws IOException {
        Path file=profileFile(base);
        checkPath(file);
        if(!Files.isRegularFile(file))throw new IOException("Сначала откройте и закройте Minecraft Launcher.");
        byte[] before=read(Files.newInputStream(file),4194304);
        JsonObject doc=json(before);
        if(!doc.has("profiles")||!doc.get("profiles").isJsonObject())throw new IOException("Проверьте файл профилей Minecraft Launcher.");
        JsonObject entry=new JsonObject();
        entry.addProperty("name",name);entry.addProperty("type","custom");
        entry.addProperty("gameDir",dest.toString());entry.addProperty("lastVersionId",LOADER_ID);
        String id=UUID.randomUUID().toString().replace("-","");
        obj(doc,"profiles").add(id,entry);
        Path spec=base.resolve("versions").resolve(LOADER_ID).resolve(LOADER_ID+".json");
        checkPath(spec);
        boolean create=!Files.exists(spec);
        if(!create){
            JsonObject row=json(spec);
            if(!LOADER_ID.equals(text(row,"id"))||!MC.equals(text(row,"inheritsFrom"))||!LOADER.equals(fabric(row)))
                throw new IOException("Конфликт профиля Fabric.");
        }
        Path tmp=Files.createTempFile(base,".rinko-",".tmp");
        boolean added=false;
        try {
            Files.write(tmp,jsonBytes(doc));
            if(!dest.toString().equals(text(obj(obj(json(tmp),"profiles"),id),"gameDir")))throw new IOException("Не удалось проверить профиль.");
            Files.copy(file,base.resolve(file.getFileName()+".rinko-"+id+".bak"),StandardCopyOption.COPY_ATTRIBUTES);
            if(create){
                Files.createDirectories(spec.getParent());
                byte[] profile=read(Create.class.getResourceAsStream("/fabric-profile.json"),65536);
                Files.write(spec,profile,CREATE_NEW);added=true;
            }
            if(!Arrays.equals(before,Files.readAllBytes(file)))throw new IOException("Список профилей изменился. Закройте лаунчер и повторите попытку.");
            Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } catch(IOException e) {
            if(added)Files.deleteIfExists(spec);
            throw e;
        } finally {Files.deleteIfExists(tmp);}
    }
    static Path build(String group,Path base,String name,List<Item> items) throws IOException {
        Path dest=destination(group,base,name);
        Files.createDirectories(dest.getParent());
        if(!extension(group).isEmpty()){pack(dest,name,items);return dest;}
        boolean mmc=group.equals(PRISM)||group.equals(MMC);
        Path game=mmc?dest.resolve(".minecraft"):dest;
        List<Path> created=new ArrayList<>();
        try {
            Files.createDirectory(dest);created.add(dest);
            if(mmc){
                Files.createDirectory(game);created.add(game);
                Path cfg=dest.resolve("instance.cfg"),pack=dest.resolve("mmc-pack.json");
                Files.write(cfg,("[General]\nInstanceType=OneSix\nname="+name+"\n").getBytes(StandardCharsets.UTF_8),CREATE_NEW);created.add(cfg);
                JsonArray rows=new JsonArray();
                for(String key:Arrays.asList("net.minecraft","net.fabricmc.intermediary","net.fabricmc.fabric-loader")){
                    JsonObject row=new JsonObject();row.addProperty("uid",key);
                    row.addProperty("version",key.endsWith("loader")?LOADER:MC);
                    row.addProperty(key.endsWith("intermediary")?"dependencyOnly":"important",true);rows.add(row);
                }
                JsonObject doc=new JsonObject();doc.addProperty("formatVersion",1);doc.add("components",rows);
                Files.write(pack,jsonBytes(doc),CREATE_NEW);created.add(pack);
            }
            Path mods=game.resolve("mods");
            Files.createDirectory(mods);created.add(mods);
            for(Item item:items){
                Path p=mods.resolve(item.name);
                Files.write(p,item.bytes,CREATE_NEW);created.add(p);
                if(!sha(p).equals(item.digest))throw new IOException("Ошибка записи "+item.name);
            }
            if(group.equals(OFFICIAL))official(base,dest,name);
            return dest;
        } catch(IOException error){
            Collections.reverse(created);
            for(Path p:created)try {Files.deleteIfExists(p);}catch(IOException rollback){error.addSuppressed(rollback);}
            throw error;
        }
    }
}
