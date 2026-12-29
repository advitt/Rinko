package dev.rinko.client;

import dev.byakushiki.avatar.client.AvatarIntegration;
import dev.byakushiki.avatar.client.BotModels;
import dev.byakushiki.avatar.client.MotionProfile;
import dev.rinko.AvatarSignals;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import java.util.UUID;

public final class RinkoClient implements ClientModInitializer, AvatarIntegration {
    @Override public void onInitializeClient() {
        Presence.register();
        BotModels.register(this);
    }

    @Override public String id() { return "rinko"; }
    @Override public String modelCommand() { return "rinkomodel"; }
    @Override public String identity(UUID bot) { return AvatarSignals.actor(bot); }
    @Override public void contact(AbstractClientPlayerEntity bot,String zone,String type,String result) {
        var mc=MinecraftClient.getInstance();
        var server=mc.getServer();
        var id=bot.getUuid();
        String actor=AvatarSignals.actor(id);
        if(server==null || mc.player==null || actor==null || !"pair".equals(zone) || !"hug".equals(type)) return;
        var owner=mc.player.getUuid();
        String name=bot.getGameProfile().getName();
        server.execute(()->{
            var b=dev.byakushiki.bot.BotManager.getBot(name);
            var p=server.getPlayerManager().getPlayer(owner);
            if(p!=null && server.isHost(p.getGameProfile()) && b!=null && id.equals(b.getUuid())
                    && actor.equals(AvatarSignals.actor(id)) && dev.byakushiki.api.BotInteractions.inReach(p,b))
                dev.rinko.Awareness.hug(b,result);
        });
    }
    @Override public String emotion(UUID bot, long tick) { return AvatarSignals.emotion(bot,tick); }
    @Override public MotionProfile linkedMotion(UUID bot) {
        var p=AvatarSignals.traits(bot,System.nanoTime());
        return p==null ? null : new MotionProfile(p.energy(),p.shyness(),p.expressiveness(),p.confidence());
    }
    @Override public boolean avertGaze(UUID bot) {
        var cue=AvatarSignals.cue(bot,System.nanoTime());
        return cue!=null && "away".equals(cue.focus());
    }
    @Override public float intensity(UUID bot) {
        var cue=AvatarSignals.cue(bot,System.nanoTime());
        return cue==null ? 1 : cue.intensity();
    }
    @Override public void tick(MinecraftClient client) { Presence.tick(client); }
    @Override public boolean hugInRightSector() { return true; }
    @Override public void highFive(AbstractClientPlayerEntity bot) { Presence.send(bot,"high_five"); }
}
