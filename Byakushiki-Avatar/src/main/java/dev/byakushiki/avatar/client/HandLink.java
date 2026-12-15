package dev.byakushiki.avatar.client;

import dev.tungstenbot.api.BotCompanion;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Arm;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public final class HandLink {
    private static HandLink link;
    private final AbstractClientPlayerEntity bot,player;
    private Arm ours,theirs,pendingOurs,pendingTheirs;
    private double height=1.35,length=.62,measuredHeight=height,measuredLength=length;
    private Vec3d joint,shoulder,rest,measuredWrist,contact;
    private final Vector3f goal=new Vector3f();
    private final Matrix4f root=new Matrix4f();
    private float delta,blend,elapsed,weight,swap;
    private long last=System.nanoTime();
    private boolean releasing,joined;
    private double lost,assist;
    private static final double REACH=.62;

    static void register() {
        WorldRenderEvents.AFTER_ENTITIES.register(ctx->{
            if (link!=null && link.weight>0 && !ctx.camera().isThirdPerson() && !Petting.active())
                link.drawPlayer(ctx);
        });
    }

    private final BotCompanion.Grip grip;

    static Arm preferredArm(AbstractClientPlayerEntity player,AbstractClientPlayerEntity bot) {
        Arm free=player.getMainHandStack().isEmpty()?player.getMainArm():player.getMainArm().getOpposite();
        return HandMotion.nearest(bot.getPos().subtract(player.getPos()),player.bodyYaw,free);
    }

    private HandLink(AbstractClientPlayerEntity target,Arm arm,BotCompanion.Grip grip) {
        bot=target;
        player=MinecraftClient.getInstance().player;
        this.grip=grip;
        ours=arm;
        theirs=HandMotion.partner(bot.getPos().subtract(player.getPos()),player.bodyYaw,ours,bot.bodyYaw,null);
    }

    static void start(AbstractClientPlayerEntity bot,Arm arm,BotCompanion.Grip grip) {
        link=new HandLink(bot,arm,grip);
    }
    static void end(boolean immediate) {
        if (immediate) link=null;
        else if (link!=null) link.releasing=true;
    }
    public static Arm occupied(AbstractClientPlayerEntity entity) {
        if (link==null || link.weight<.03f) return null;
        return entity==link.bot?link.theirs:entity==link.player?link.ours:null;
    }

    public static Petting.View update(Camera camera,float delta,boolean third) {
        if (link==null || camera!=MinecraftClient.getInstance().gameRenderer.getCamera()) return null;
        return link.frame(camera,delta,third);
    }

    private static float smooth(double f) {
        float t=(float)Math.clamp(f,0,1);
        return t*t*(3-2*t);
    }

    private Petting.View frame(Camera camera,float delta,boolean third) {
        long now=System.nanoTime();
        float dt=Math.clamp((now-last)/1e9f,0f,.075f);
        last=now; this.delta=delta;
        Vec3d a=player.getLerpedPos(delta),b=bot.getLerpedPos(delta),offset=b.subtract(a);
        float yaw=MathHelper.lerpAngleDegrees(delta,player.prevBodyYaw,player.bodyYaw);
        float byaw=MathHelper.lerpAngleDegrees(delta,bot.prevBodyYaw,bot.bodyYaw);
        Arm pa=HandMotion.nearest(offset,yaw,ours);
        // During approach the partner is still turning out of the face-to-face pose.
        Arm ba=elapsed<.72f?pa.getOpposite():HandMotion.partner(offset,yaw,pa,byaw,theirs);
        if (pa!=ours || ba!=theirs) {
            if (pa!=pendingOurs || ba!=pendingTheirs) swap=0;
            pendingOurs=pa; pendingTheirs=ba;
            swap+=dt;
            if (swap>.48f || blend<.02f) {
                ours=pa; theirs=ba; swap=0; blend=0; measuredWrist=contact=rest=null;
            }
        } else swap=0;
        height+=(measuredHeight-height)*(1-Math.exp(-dt*12));
        length+=(measuredLength-length)*(1-Math.exp(-dt*12));
        shoulder=HandMotion.shoulder(a,yaw,ours,player.isInSneakingPose()?1.12:1.36);
        var other=HandMotion.shoulder(b,byaw,theirs,height);
        double span=shoulder.distanceTo(other);
        // Raise the shared grip into the step, then let the arms settle after landing.
        double rise=Math.abs(offset.y);
        long jump=grip.lastJumpNanos();
        double support=Math.max(jump==0?0:HandMotion.lift((now-jump)*1e-9),smooth((rise-.12)/.65));
        assist+=(support-assist)*(1-Math.exp(-dt*(support>assist?16:6)));
        boolean stepping=joined && rise<1.6 && (support>.01 || assist>.08);
        boolean near=span<REACH+length+(joined?.16:.055)+(stepping?.34*support:0) && offset.horizontalLength()<1.85
                && player.canSee(bot) && !Petting.active();
        if (near) { joined=true; lost=0; elapsed+=dt; }
        else lost+=dt;
        if (!releasing && lost>(joined?2.5:4)) { InteractionPose.release(); return null; }
        var forward=Vec3d.fromPolar(0,yaw);
        double gait=Math.min(1,player.limbAnimator.getSpeed()*3);
        double swing=.19+Math.sin((player.age+delta)*.32)*(.045+.23*gait);
        var next=HandMotion.meet(shoulder,other,REACH,length,forward,
                MathHelper.lerp(assist,swing,.85));
        Vec3d relative=next.subtract(a);
        rest=rest==null?relative:rest.lerp(relative,1-Math.exp(-dt*17));
        // Do not drag the lower wrist through a step while the upper body rises.
        if (stepping) rest=rest.lerp(relative,.52*support);
        joint=a.add(rest);
        // Keep the arm solver independent of its own output. Only the player's hand
        // follows the bot's measured wrist when the rig cannot quite reach the goal.
        Vec3d anchor=measuredWrist==null?joint:b.add(measuredWrist);
        Vec3d correction=anchor.subtract(joint);
        if (correction.lengthSquared()>.22*.22) correction=correction.normalize().multiply(.22);
        Vec3d desired=correction.multiply(smooth((weight-.50f)*2));
        contact=contact==null?desired:contact.lerp(desired,1-Math.exp(-dt*23));
        measuredWrist=null;
        if (!near && joined && lost<.16 && span<REACH+length+.26 && !Petting.active() && player.canSee(bot)) near=true;
        float step=dt/(releasing || !near?.36f:elapsed>.8f?.30f:.64f);
        blend=Math.clamp(blend+(near && !releasing?step:-step),0f,1f);
        weight=smooth(blend)*(1-smooth((swap-.32)/.16));
        if (releasing && weight<=.001f) { link=null; return null; }
        if (third || !joined || elapsed>1.94f || Petting.active()) return null;
        float focus=smooth(elapsed/.55)*smooth((1.94-elapsed)/.88)*smooth(weight*2);
        Vec3d look=joint.subtract(camera.getPos());
        float angle=(float)Math.toDegrees(Math.atan2(-look.x,look.z));
        float pitch=(float)Math.toDegrees(Math.atan2(-look.y,look.horizontalLength()));
        return new Petting.View(camera.getPos(),
                camera.getYaw()+focus*Math.clamp(MathHelper.wrapDegrees(angle-camera.getYaw()),-42f,42f),
                MathHelper.lerp(focus,camera.getPitch(),Math.min(62,pitch-8)));
    }

    /** Save the renderer's actual coordinate system, including camera rotation and translations. */
    public static void begin(AbstractClientPlayerEntity entity,MatrixStack matrices) {
        if (occupied(entity)==null) return;
        Vec3d point=entity==link.player?link.joint.add(link.contact):link.joint;
        Vec3d v=point.subtract(entity.getLerpedPos(link.delta));
        link.root.set(matrices.peek().getPositionMatrix());
        link.root.transformPosition((float)v.x,(float)v.y,(float)v.z,link.goal);
    }

    private Vector3f local(MatrixStack m) {
        Matrix4f mat=m.peek().getPositionMatrix();
        if (Math.abs(mat.determinant())<1e-10f) return null;
        return new Matrix4f(mat).invert().transformPosition(new Vector3f(goal));
    }

    /** Rotate around the animated joint, retaining the model's rest transform and roll. */
    public static void aim(MatrixStack m,float x,float y,float z,float pixels,boolean forearm,float elbow) {
        if (link==null || link.weight<=0) return;
        Vector3f v=link.local(m);
        if (v==null) return;
        v.sub(x,y,z);
        float dist=v.length();
        if (!Float.isFinite(dist) || dist<.01f) return;
        if (!forearm) {
            Matrix4f relative=new Matrix4f(link.root).invert().mul(m.peek().getPositionMatrix());
            var shoulder=relative.transformPosition(new Vector3f(x,y,z));
            link.measuredHeight=Math.clamp(shoulder.y,.7,2.4);
            link.measuredLength=Math.clamp(relative.transformDirection(new Vector3f(0,pixels,0)).length(),.42,.97);
        }
        v.normalize();
        // Two segment Bedrock arms bend towards a pole behind the body.
        // The forearm is aimed again in its own animated parent coordinate system.
        if (elbow>0 && dist<pixels) {
            float lower=pixels-elbow;
            float along=Math.clamp((dist*dist+elbow*elbow-lower*lower)/(2*dist),-elbow,elbow);
            float bend=(float)Math.sqrt(Math.max(0,elbow*elbow-along*along));
            Vector3f pole=new Vector3f(0,-.35f,1);
            pole.fma(-pole.dot(v),v);
            if (pole.lengthSquared()>.0001f) v.mul(along).fma(bend,pole.normalize()).normalize();
        }
        var turn=new Quaternionf().rotateTo(0,-1,0,v.x,v.y,v.z);
        m.translate(x,y,z);
        m.multiply(new Quaternionf().slerp(turn,link.weight));
        m.scale(1,1+link.weight*(Math.clamp(dist/pixels,elbow>0?1f:.8f,1.10f)-1),1);
        m.translate(-x,-y,-z);
        if (elbow==0) {
            var wrist=new Matrix4f(link.root).invert().mul(m.peek().getPositionMatrix())
                    .transformPosition(new Vector3f(x,y-pixels,z));
            if (wrist.isFinite()) link.measuredWrist=new Vec3d(wrist.x,wrist.y,wrist.z);
        }
    }

    /** Capture the animated palm after the child pose and the parent's IK have both been applied. */
    public static void capturePalm(MatrixStack matrices) {
        if (link==null || link.weight<=0) return;
        var point=new Matrix4f(link.root).invert().mul(matrices.peek().getPositionMatrix())
                .transformPosition(new Vector3f());
        if (point.isFinite()) link.measuredWrist=new Vec3d(point.x,point.y,point.z);
    }

    public static void vanilla(AbstractClientPlayerEntity entity,BipedEntityModel<?> model,MatrixStack m) {
        Arm side=occupied(entity);
        if (side==null) return;
        Vector3f v=link.local(m);
        if (v==null) return;
        var arm=side==Arm.RIGHT?model.rightArm:model.leftArm;
        v.mul(16).sub(arm.pivotX,arm.pivotY,arm.pivotZ);
        float len=v.length();
        if (!Float.isFinite(len) || len<.01f) return;
        float w=link.weight;
        arm.yaw*=1-w;
        arm.roll=MathHelper.lerp(w,arm.roll,(float)Math.atan2(-v.x,v.y)+(side==Arm.RIGHT?-.095f:.095f));
        arm.pitch=MathHelper.lerp(w,arm.pitch,(float)Math.asin(Math.clamp(v.z/len,-1,1)));

        if (model instanceof PlayerEntityModel<?> p)
            (side==Arm.RIGHT?p.rightSleeve:p.leftSleeve).copyTransform(arm);
    }

    private void drawPlayer(WorldRenderContext ctx) {
        var mc=MinecraftClient.getInstance();
        var m=ctx.matrixStack();
        if (mc.player!=player || player.isInvisible() || ctx.consumers()==null || m==null
                || !(mc.getEntityRenderDispatcher().getRenderer(player) instanceof PlayerEntityRenderer renderer)) return;
        // AFTER_ENTITIES has this frame's palm. Use the filtered estimate only if the bot was culled.
        var palm=joint.add(contact);
        if (measuredWrist!=null && weight>.5f) {
            var actual=bot.getLerpedPos(delta).add(measuredWrist);
            if (actual.squaredDistanceTo(joint)<.35*.35)
                palm=palm.lerp(actual,smooth((weight-.50)*2));
        }
        var tip=shoulder.add(0,-REACH,0).lerp(HandMotion.gripPoint(shoulder,palm),weight);
        var wrist=tip.subtract(ctx.camera().getPos());
        float yaw=MathHelper.lerpAngleDegrees(delta,player.prevBodyYaw,player.bodyYaw);
        // A camera-relative sleeve enters from below even when looking straight down.
        // Leave the wrist in world space so the hand still meets the partner's.
        var camera=ctx.camera();
        var origin=HandMotion.sleeveOrigin(camera.getYaw(),camera.getPitch(),ours);
        var dir=wrist.subtract(origin);
        if (dir.lengthSquared()<.001) return;
        m.push();
        try {
            m.translate(wrist.x,wrist.y,wrist.z);
            m.multiply(HandMotion.sleeve(dir,yaw));
            // The neutral player arm ends at pixel 12. Keep that face at the contact
            // boundary so the partner's palm remains visible above the player's cuff.
            boolean slim=player.getSkinTextures().model()==net.minecraft.client.util.SkinTextures.Model.SLIM;
            float side=ours==Arm.RIGHT?1:-1;
            m.scale(.72f,(float)Math.clamp(dir.length()/.75,.80,1.34),.72f);
            m.translate(side*(slim?5.5:6)/16,-12.0/16,0);
            int light=WorldRenderer.getLightmapCoordinates(player.getWorld(),player.getBlockPos().up());
            drawArm(player,renderer,m,ctx.consumers(),light,ours==Arm.RIGHT);
        } finally { m.pop(); }
    }

    static void drawArm(AbstractClientPlayerEntity player,PlayerEntityRenderer renderer,MatrixStack m,
                        net.minecraft.client.render.VertexConsumerProvider buffers,int light,boolean right) {
        var model=renderer.getModel();
        var skin=player.getSkinTextures().texture();
        drawPart(right?model.rightArm:model.leftArm,m,buffers.getBuffer(
                net.minecraft.client.render.RenderLayer.getEntitySolid(skin)),light);
        if (player.isPartVisible(right?net.minecraft.entity.player.PlayerModelPart.RIGHT_SLEEVE
                :net.minecraft.entity.player.PlayerModelPart.LEFT_SLEEVE))
            drawPart(right?model.rightSleeve:model.leftSleeve,m,buffers.getBuffer(
                    net.minecraft.client.render.RenderLayer.getEntityTranslucent(skin)),light);
    }

    private static void drawPart(net.minecraft.client.model.ModelPart part,MatrixStack matrices,
                                 net.minecraft.client.render.VertexConsumer vertices,int light) {
        var pose=part.getTransform();
        float sx=part.xScale,sy=part.yScale,sz=part.zScale;
        boolean visible=part.visible;
        try {
            part.resetTransform();
            part.visible=true;
            part.render(matrices,vertices,light,net.minecraft.client.render.OverlayTexture.DEFAULT_UV);
        } finally {
            part.setTransform(pose);
            part.xScale=sx; part.yScale=sy; part.zScale=sz;
            part.visible=visible;
        }
    }
}
