package dev.byakushiki.avatar.mixin.client;

import dev.byakushiki.avatar.client.HugScreen;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderDispatcher.class)
abstract class PartnerRenderMixin {
    // Skip the original shadow as well as the avatar. The scene renders its own pose.
    @Inject(method="render",at=@At("HEAD"),cancellable=true)
    private void avatar$skipPartner(Entity entity,double x,double y,double z,float yaw,float delta,
                                    MatrixStack matrices,VertexConsumerProvider vertices,int light,CallbackInfo ci) {
        if(entity instanceof AbstractClientPlayerEntity player && HugScreen.hide(player)) ci.cancel();
    }
}
