package dev.byakushiki.avatar.mixin.client;

import dev.byakushiki.avatar.client.Petting;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.render.VertexConsumerProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(HeldItemRenderer.class)
abstract class PetHandMixin {
    @Inject(method="renderFirstPersonItem",at=@At("HEAD"),cancellable=true)
    private void avatar$hideLinked(net.minecraft.client.network.AbstractClientPlayerEntity player,float delta,float pitch,
                                  net.minecraft.util.Hand hand,float swing,net.minecraft.item.ItemStack stack,float equip,
                                  MatrixStack matrices,VertexConsumerProvider buffers,int light,CallbackInfo ci) {
        var side=hand==net.minecraft.util.Hand.MAIN_HAND?player.getMainArm():player.getMainArm().getOpposite();
        if (dev.byakushiki.avatar.client.HugScreen.hideItems(player)
                || dev.byakushiki.avatar.client.HandLink.occupied(player)==side) ci.cancel();
    }

    @Inject(method="renderItem(FLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider$Immediate;Lnet/minecraft/client/network/ClientPlayerEntity;I)V",at=@At("HEAD"),cancellable=true)
    private void avatar$replaceHand(float delta,MatrixStack matrices,VertexConsumerProvider.Immediate consumers,
                                   ClientPlayerEntity player,int light,CallbackInfo ci) {
        float lower=Petting.lowerHand();
        if (lower>=1) ci.cancel();
        else if (lower>0) {
            matrices.push();
            matrices.translate(0,-lower,0);
        }
    }

    @Inject(method="renderItem(FLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider$Immediate;Lnet/minecraft/client/network/ClientPlayerEntity;I)V",at=@At("RETURN"))
    private void avatar$restoreHand(float delta,MatrixStack matrices,VertexConsumerProvider.Immediate consumers,
                                  ClientPlayerEntity player,int light,CallbackInfo ci) {
        float lower=Petting.lowerHand();
        if (lower>0 && lower<1) matrices.pop();
    }
}
