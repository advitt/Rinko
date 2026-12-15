package dev.rinko;

import com.google.gson.Gson;
import dev.tungstenbot.bot.BotManager;
import dev.tungstenbot.bot.BotPlayerEntity;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.Vec3d;

import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;

/** One opt-in companion per save. Inventory and health remain in vanilla playerdata. */
final class WorldCompanion {
    private static final Gson JSON=new Gson();
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger("Rinko/World");
    record Link(UUID conversation,UUID bot,String name,String dimension,double x,double y,double z,float yaw,float pitch) {
        static Link capture(UUID conversation,BotPlayerEntity bot) {
            return new Link(conversation,bot.getUuid(),bot.getGameProfile().getName(),
                    bot.getWorld().getRegistryKey().getValue().toString(),bot.getX(),bot.getY(),bot.getZ(),
                    bot.getYaw(),bot.getPitch());
        }
        boolean valid() {
            return bot!=null && conversation!=null && name!=null && name.matches("[a-zA-Z0-9_]{1,16}")
                    && net.minecraft.util.Uuids.getOfflinePlayerProfile(name).getId().equals(bot)
                    && dimension!=null && Identifier.tryParse(dimension)!=null && Double.isFinite(x)
                    && Double.isFinite(y) && Double.isFinite(z) && Float.isFinite(yaw) && Float.isFinite(pitch);
        }
    }

    private Path file;
    private Link link,written;
    private boolean pending;
    Link link() { return link; }

    void open(MinecraftServer server) {
        file=null; link=written=null; pending=false;
        if (!server.isSingleplayer() || server.isRemote()) return;
        file=server.getSavePath(WorldSavePath.ROOT).resolve("data/rinko-companion.json");
        if (!Files.isRegularFile(file)) return;
        try {
            var saved=JSON.fromJson(Files.readString(file),Link.class);
            if (saved==null || !saved.valid()) throw new IOException("Invalid companion");
            link=written=saved;
            pending=true;
        } catch (IOException | RuntimeException e) {
            LOG.warn("Cannot restore companion",e);
        }
    }

    boolean bind(UUID conversation,BotPlayerEntity bot) {
        if (file==null || bot==null || !bot.isAlive()) return false;
        var before=link;
        link=Link.capture(conversation,bot);
        if (!save()) { link=before; return false; }
        pending=false;
        return true;
    }

    boolean forget() {
        if (file==null) return false;
        try {
            Files.deleteIfExists(file);
            link=written=null; pending=false;
            return true;
        } catch (IOException e) {
            LOG.warn("Cannot unlink companion",e);
            return false;
        }
    }

    void tick(MinecraftServer server) {
        if (link==null || server.isRemote()) return;
        var bot=BotManager.getBot(link.name());
        if (pending) {
            if (server.getPlayerManager().getPlayerList().stream().noneMatch(p->!(p instanceof BotPlayerEntity)
                    && server.isHost(p.getGameProfile()))) return;
            pending=false;
            if (bot==null) {
                try {
                    var world=server.getWorld(RegistryKey.of(RegistryKeys.WORLD,Identifier.of(link.dimension())));
                    var pos=new Vec3d(link.x(),link.y(),link.z());
                    if (world==null) { LOG.warn("Companion dimension unavailable"); return; }
                    var result=BotManager.restoreBot(world,pos,link.yaw(),link.pitch(),link.name(),link.bot());
                    if (!result.success()) { LOG.warn("Companion spawn failed: {}",result.error()); return; }
                    bot=result.bot();
                } catch (RuntimeException e) {
                    LOG.warn("Could not spawn companion",e);
                    return;
                }
            }
        }
        if (bot!=null && bot.isAlive() && bot.getUuid().equals(link.bot())) {
            // Cache every tick because Byakushiki removes bots before our shutdown callback.
            link=Link.capture(link.conversation(),bot);
            if (server.getTicks()%600==0) save();
        }
    }

    void close() {
        save();
        file=null;
        link=written=null;
        pending=false;
    }

    private boolean save() {
        if (link==null || link.equals(written)) return true;
        try {
            Files.createDirectories(file.getParent());
            Path tmp=file.resolveSibling("rinko-companion.json.tmp");
            Files.writeString(tmp,JSON.toJson(link));
            Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            written=link;
            return true;
        } catch (IOException e) {
            LOG.warn("Cannot save companion",e);
            return false;
        }
    }
}
