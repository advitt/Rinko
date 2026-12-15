package dev.rinko.chat.mixin;

import dev.rinko.chat.DialogueScreen;

import dev.rinko.Conversation;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.hud.InGameHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftClient.class)
abstract class ChatKeys {
    // At NEW retains Minecraft's restriction checks and both remappable key bindings.
    @Inject(method="openChatScreen",at=@At(value="NEW",target="net/minecraft/client/gui/screen/ChatScreen"),cancellable=true)
    private void rinko$open(String initial,CallbackInfo ci) {
        var mc=MinecraftClient.getInstance();
        if (mc.getServer()!=null && Conversation.LOCAL.enabled()) {
            mc.setScreen(new DialogueScreen(initial));
            ci.cancel();
        }
    }
}

@Mixin(InGameHud.class)
abstract class ChatLayer {
    @Inject(method="renderChat",at=@At("HEAD"),cancellable=true)
    private void rinko$history(CallbackInfo ci) {
        if (MinecraftClient.getInstance().currentScreen instanceof DialogueScreen) ci.cancel();
    }
}
