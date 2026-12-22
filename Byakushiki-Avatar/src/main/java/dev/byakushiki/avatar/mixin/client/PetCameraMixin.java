package dev.byakushiki.avatar.mixin.client;

import dev.byakushiki.avatar.client.Petting;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
abstract class PetCameraMixin {
    @Shadow protected abstract void setRotation(float yaw,float pitch);
    @Shadow protected abstract void setPos(Vec3d pos);

    @Inject(method="update",at=@At("TAIL"))
    private void avatar$approach(BlockView world,Entity entity,boolean third,boolean reverse,float delta,CallbackInfo ci) {
        Camera camera=(Camera)(Object)this;
        var view=dev.byakushiki.avatar.client.HandLink.update(camera,delta,third);
        if (!third && Petting.active()) view=Petting.view(camera,delta);
        var together=dev.byakushiki.avatar.client.HugScreen.view(camera,delta);
        if(together!=null) view=together;
        if (view!=null) {
            setPos(view.pos());
            setRotation(view.yaw(),view.pitch());
        }
    }
}
