package dev.byakushiki.avatar.mixin.client;

import dev.byakushiki.avatar.client.BotModels;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.render.entity.model.EntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LivingEntityRenderer.class)
abstract class BotModelMixin {
    // First stored float after the two float arguments is body yaw in 1.21.1.
    // Filter the stored result after Byakushiki and before vanilla computes relative head yaw.
    @org.spongepowered.asm.mixin.injection.ModifyVariable(
            method="render(Lnet/minecraft/entity/LivingEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V",
            at=@At(value="STORE",ordinal=0),ordinal=2)
    private float avatar$bodyTurn(float angle,LivingEntity entity,float yaw,float delta,
                                  MatrixStack matrices,VertexConsumerProvider buffers,int light) {
        return entity instanceof AbstractClientPlayerEntity player ? BotModels.bodyYaw(player,angle,delta) : angle;
    }

    @org.spongepowered.asm.mixin.injection.Inject(
            method="render(Lnet/minecraft/entity/LivingEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V",
            at=@At("HEAD"))
    private void avatar$resetHands(LivingEntity entity,float yaw,float delta,MatrixStack matrices,
                                  VertexConsumerProvider buffers,int light,
                                  org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (entity instanceof AbstractClientPlayerEntity player) {
            BotModels.beginRender(player);
            dev.byakushiki.avatar.client.HandLink.begin(player,matrices);
        }
    }

    @WrapOperation(method = "render(Lnet/minecraft/entity/LivingEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/entity/model/EntityModel;render(Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumer;III)V"))
    private void avatar$draw(EntityModel<?> original, MatrixStack matrices, VertexConsumer vertices,
                            int light, int overlay, int color, Operation<Void> vanilla,
                            @Local(argsOnly = true) LivingEntity entity,
                            @Local(argsOnly = true) VertexConsumerProvider buffers) {
        if (entity instanceof AbstractClientPlayerEntity player && original instanceof BipedEntityModel<?> pose
                && BotModels.render(player, pose, matrices, buffers, light, overlay, color)) return;
        if (entity instanceof AbstractClientPlayerEntity p && original instanceof BipedEntityModel<?> b)
            dev.byakushiki.avatar.client.HandLink.vanilla(p,b,matrices);
        vanilla.call(original,matrices,vertices,light,overlay,color);
    }
}
