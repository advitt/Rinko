package dev.byakushiki.avatar.mixin.client;

import dev.byakushiki.avatar.client.BotModels;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.feature.HeldItemFeatureRenderer;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Arm;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(HeldItemFeatureRenderer.class)
abstract class HeldItemMixin {
    @Shadow @Final private HeldItemRenderer heldItemRenderer;

    // Skip the whole feature, including specialized renderers such as the spyglass.
    @Inject(method="render(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;ILnet/minecraft/entity/LivingEntity;FFFFFF)V",
            at=@At("HEAD"),cancellable=true)
    private void avatar$emptyHands(MatrixStack matrices,VertexConsumerProvider buffers,int light,LivingEntity entity,
                                   float angle,float speed,float delta,float progress,float yaw,float pitch,CallbackInfo ci) {
        if (entity instanceof AbstractClientPlayerEntity p && dev.byakushiki.avatar.client.HugScreen.hideItems(p))
            ci.cancel();
    }

    @Inject(method="renderItem",at=@At("HEAD"),cancellable=true)
    private void avatar$attach(LivingEntity entity, ItemStack item, ModelTransformationMode mode, Arm arm,
                              MatrixStack matrices, VertexConsumerProvider buffers, int light, CallbackInfo ci) {
        if (entity instanceof AbstractClientPlayerEntity p && dev.byakushiki.avatar.client.HandLink.occupied(p)==arm) {
            ci.cancel();
            return;
        }
        if (item.isEmpty() || !(entity instanceof AbstractClientPlayerEntity player)
                || !BotModels.pushHand(player,arm,matrices)) return;
        try {
            heldItemRenderer.renderItem(entity,item,mode,arm==Arm.LEFT,matrices,buffers,light);
        } finally {
            matrices.pop();
        }
        ci.cancel();
    }
}
