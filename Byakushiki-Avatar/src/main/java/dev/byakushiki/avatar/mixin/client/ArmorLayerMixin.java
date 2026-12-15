package dev.byakushiki.avatar.mixin.client;

import dev.byakushiki.avatar.client.BotModels;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.feature.ArmorFeatureRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ArmorFeatureRenderer.class)
abstract class ArmorLayerMixin {
    @Inject(method="render(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;ILnet/minecraft/entity/LivingEntity;FFFFFF)V",
            at=@At("HEAD"), cancellable=true)
    private void avatar$hideArmor(MatrixStack matrices, VertexConsumerProvider buffers, int light, LivingEntity entity,
                                 float limbAngle,float limbDistance,float delta,float age,float yaw,float pitch,CallbackInfo ci) {
        if (entity instanceof AbstractClientPlayerEntity player && BotModels.hidden(player,"ARMOR")) ci.cancel();
    }
}
