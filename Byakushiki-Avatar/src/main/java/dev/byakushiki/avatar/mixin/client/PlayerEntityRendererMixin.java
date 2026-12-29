package dev.byakushiki.avatar.mixin.client;

import dev.byakushiki.avatar.client.model.BedrockEntityRenderer;
import dev.byakushiki.avatar.client.BotModels;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerEntityRenderer.class)
public abstract class PlayerEntityRendererMixin
        extends LivingEntityRenderer<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> {

    protected PlayerEntityRendererMixin(EntityRendererFactory.Context ctx,
                                        PlayerEntityModel<AbstractClientPlayerEntity> model,
                                        float shadowRadius) {
        super(ctx, model, shadowRadius);
    }

    // Custom rigs lower their hips locally. Cancel only vanilla's whole-player drop.
    @Inject(method="getPositionOffset(Lnet/minecraft/client/network/AbstractClientPlayerEntity;F)Lnet/minecraft/util/math/Vec3d;",
            at=@At("RETURN"),cancellable=true)
    private void avatar$keepFeetPlanted(AbstractClientPlayerEntity entity,float delta,CallbackInfoReturnable<Vec3d> cir) {
        if (entity.isInSneakingPose() && BotModels.hasModel(entity))
            cir.setReturnValue(cir.getReturnValue().add(0,entity.getScale()/8.0,0));
    }

    @Inject(method="getArmPose",at=@At("HEAD"),cancellable=true)
    private static void avatar$contactPose(AbstractClientPlayerEntity player,net.minecraft.util.Hand hand,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.client.render.entity.model.BipedEntityModel.ArmPose> cir) {
        if (dev.byakushiki.avatar.client.HugScreen.hideItems(player))
            cir.setReturnValue(net.minecraft.client.render.entity.model.BipedEntityModel.ArmPose.EMPTY);
    }

    @Inject(method = "render(Lnet/minecraft/client/network/AbstractClientPlayerEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V",
            at = @At("HEAD"), cancellable = true)
    private void avatar$renderBedrock(AbstractClientPlayerEntity entity, float yaw, float tickDelta,
                                          MatrixStack matrices, VertexConsumerProvider vertexConsumers,
                                          int light, CallbackInfo ci) {
        var customModel = BotModels.bedrock(entity);
        if (customModel == null || customModel.textureId == null) {
            return;
        }

        if (!entity.isInvisible()) {
            var integration=BotModels.integration(entity);
            dev.byakushiki.avatar.client.HugScreen.capture(entity);
            try { BedrockEntityRenderer.render(entity, customModel, integration.expression(entity.getUuid()),
                    integration.pose(entity.getUuid(),entity.getWorld().getTime()), tickDelta, matrices, vertexConsumers, light);
            } finally { dev.byakushiki.avatar.client.HugScreen.capture(null); }
        }
        if (this.hasLabel(entity)) {
            this.renderLabelIfPresent(entity, entity.getDisplayName(), matrices, vertexConsumers, light, tickDelta);
        }
        ci.cancel();
    }
}
