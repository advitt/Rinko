package dev.rinko.client;

import dev.byakushiki.avatar.client.AvatarIntegration;
import dev.byakushiki.avatar.client.BotModels;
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
    @Override public String emotion(UUID bot, long tick) { return AvatarSignals.emotion(bot,tick); }
    @Override public void tick(MinecraftClient client) { Presence.tick(client); }
    @Override public boolean offersGift() { return true; }
    @Override public void gift(AbstractClientPlayerEntity bot) { Presence.send(bot,"gift"); }
    @Override public void highFive(AbstractClientPlayerEntity bot) { Presence.send(bot,"high_five"); }
}
