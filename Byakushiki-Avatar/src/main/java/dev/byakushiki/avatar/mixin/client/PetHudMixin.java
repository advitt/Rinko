package dev.byakushiki.avatar.mixin.client;

import dev.byakushiki.avatar.client.Petting;
import net.minecraft.client.gui.hud.InGameHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(InGameHud.class)
abstract class PetHudMixin {
    @Inject(method="renderCrosshair",at=@At("HEAD"),cancellable=true)
    private void avatar$hideCrosshair(CallbackInfo ci) {
        if (Petting.active()) ci.cancel();
    }
}
