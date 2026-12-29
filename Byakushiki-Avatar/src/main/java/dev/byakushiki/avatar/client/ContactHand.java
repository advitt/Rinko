package dev.byakushiki.avatar.client;

import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.util.SkinTextures;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;

import static dev.byakushiki.avatar.client.HugMotion.ease;

/** One rigid player arm. Animate the trajectory and roll, leaving the skin geometry untouched. */
final class ContactHand {
    private Vec3d anchor;
    private double reach;
    record Pose(Vec3d tip,Quaternionf rotation,float width,float length) {}

    void reset() { anchor=null; reach=0; }

    Pose solve(Vec3d target,float yaw,float pitch,int sign,float dt,
               ContactSurface surface,boolean slim,HugMotion.Pose frame) {
        if (frame.five()!=null) return highFive(target,yaw,pitch,sign,surface,slim,frame.five());
        float amount=frame.playerArm(sign);
        var variant=frame.variant();
        var forward=Vec3d.fromPolar(pitch,yaw);
        var right=HandMotion.right(yaw);
        var up=right.crossProduct(forward).normalize();
        var out=right.multiply(sign);
        boolean fresh=anchor==null || anchor.squaredDistanceTo(target)>.48;
        anchor=fresh?target:anchor.lerp(target,1-Math.exp(-dt*38));
        double arc=4*amount*(1-amount);
        double settle=ease((amount-.25)/.75);
        // Come up from below the frame in a shallow arc. Leave room between the
        // two pairs of sleeves as one hand goes over and the other under.
        // Looking up at a tall partner lifts the leading elbow above their sleeve.
        boolean over=variant.playerOver(sign);
        double drop=.38+(over?-.15-.36*Math.max(0,forward.y):.15)*settle;
        var source=out.multiply(.435+.075*arc-.037*frame.squeeze())
                .subtract(up.multiply(drop)).subtract(forward.multiply(.045));
        if(over) {
            double height=Math.clamp(anchor.y+.055,-.215,.105);
            source=source.add(0,(height-source.y)*settle,0);
        }
        if(variant==HugMotion.Variant.WAIST) {
            // Looking down must not pull the elbow behind the player's back.
            var elbow=out.multiply(.46+.075*arc-.05*frame.squeeze())
                    .add(0,Math.clamp(anchor.y-.095,-.63,-.44),0);
            source=source.lerp(elbow,settle);
        }
        var rest=source.add(forward.multiply(.19)).subtract(up.multiply(.32));
        double lift=variant==HugMotion.Variant.WAIST?.055:over?.13:.075;
        var desired=rest.lerp(anchor,amount).add(out.multiply(.155*arc))
                .add(up.multiply(lift*arc)).subtract(forward.multiply(.055*arc));
        var direction=desired.subtract(source);
        // Wait for the shoulder to arrive instead of stretching across the gap.
        double distance=Math.min(direction.length(),.86);
        double angle=over?.31:-.29;
        float roll=(float)(sign*(angle*settle-.16*arc+.09*frame.squeeze()*settle-.045*frame.breath()));
        if (sign>0) roll+=.14f*frame.pat();
        var rotation=HandMotion.sleeve(direction,yaw).rotateY(roll);
        // Use the rotated end face of the actual slim or classic sleeve. Stop immediately
        // on contact but ease back towards the target when a moving surface recedes.
        float width=.65f;
        var axis=direction.normalize();
        double span=distance+.048*settle;
        double hit=surface.reach(source,axis.multiply(span),rotation,width,slim);
        double limit=Math.min(distance,span*hit);
        reach=fresh || limit<reach?limit:limit+(reach-limit)*Math.exp(-dt*26);
        var tip=source.add(axis.multiply(Math.max(0,reach-.003)));
        // Extend only the hidden end far enough to clear the near plane.
        return new Pose(tip,rotation,width,(float)Math.max(width,reach/.75));
    }

    private Pose highFive(Vec3d target,float yaw,float pitch,int sign,ContactSurface surface,boolean slim,
                          HighFiveMotion.Beat beat) {
        var forward=Vec3d.fromPolar(pitch,yaw);
        var right=HandMotion.right(yaw);
        var up=right.crossProduct(forward).normalize();
        var out=right.multiply(sign);
        float lift=beat.playerArm(sign), strike=beat.strike();
        var source=out.multiply(.36+.035*lift).subtract(up.multiply(.39-.11*lift))
                .subtract(forward.multiply(.065));
        var rest=source.add(forward.multiply(.16)).subtract(up.multiply(.34));
        var ready=out.multiply(.29+.035*beat.recoil()).add(forward.multiply(.36-.035*beat.recoil()))
                .add(up.multiply(.058+.064*beat.recoil()));
        // Follow the actual animated palm through contact with no frame-rate-dependent lag.
        var desired=rest.lerp(ready,lift).lerp(target,strike);
        var axis=desired.subtract(source).normalize();
        var rotation=HandMotion.sleeve(axis,yaw).rotateY(sign*(.33f*lift-.27f*strike-.14f*beat.recoil()));
        float width=.63f;
        double distance=Math.min(.90,desired.distanceTo(source));
        double span=distance+.044*strike;
        double hit=surface.reach(source,axis.multiply(span),rotation,width,slim);
        double reach=Math.max(0,Math.min(distance,hit*span)-.003);
        return new Pose(source.add(axis.multiply(reach)),rotation,width,(float)Math.max(width,reach/.75));
    }

    void draw(WorldRenderContext ctx,Vec3d target,int sign,float dt,int light,
              ContactSurface surface,HugMotion.Pose frame) {
        if(frame.playerArm(sign)<.025f) { reset(); return; }
        var mc=MinecraftClient.getInstance();
        var player=mc.player;
        var matrices=ctx.matrixStack();
        if(player==null || player.isInvisible() || ctx.consumers()==null || matrices==null ||
                !(mc.getEntityRenderDispatcher().getRenderer(player) instanceof PlayerEntityRenderer renderer)) return;
        var camera=ctx.camera();
        boolean slim=player.getSkinTextures().model()==SkinTextures.Model.SLIM;
        var pose=solve(target,camera.getYaw(),camera.getPitch(),sign,dt,surface,slim,frame);
        matrices.push();
        try {
            matrices.translate(pose.tip.x,pose.tip.y,pose.tip.z);
            matrices.multiply(pose.rotation);
            matrices.scale(pose.width,pose.length,pose.width);
            matrices.translate(sign*(slim?5.5:6)/16,-.75,0);
            HandLink.drawArm(player,renderer,matrices,ctx.consumers(),light,sign>0);
        } finally { matrices.pop(); }
    }
}
