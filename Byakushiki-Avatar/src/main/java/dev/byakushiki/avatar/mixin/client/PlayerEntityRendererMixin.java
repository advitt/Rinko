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
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerEntityRenderer.class)
public abstract class PlayerEntityRendererMixin
        extends LivingEntityRenderer<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> {

    protected PlayerEntityRendererMixin(EntityRendererFactory.Context ctx,
                                        PlayerEntityModel<AbstractClientPlayerEntity> model,
                                        float shadowRadius) {
        super(ctx, model, shadowRadius);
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
