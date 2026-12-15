package dev.byakushiki.avatar.client;

import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.Arm;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

/** One transient view per client. Does not move the player or write to the bot's navigation. */
public final class Petting {
    public record View(Vec3d pos,float yaw,float pitch) {}
    private static Petting session;
    private final AbstractClientPlayerEntity target;
    final PetMotion motion=new PetMotion();
    private final MinecraftClient mc=MinecraftClient.getInstance();
    private final int oldCursor;
    private final boolean bedrock;
    private final boolean originalHudHidden;
    private long last=System.nanoTime(),nextSound;
    private double mouseX,mouseY;
    private float delta,frameTime;
    private Vec3d crown,observed;
    private final Vector3f sample=new Vector3f(),headUp=new Vector3f();
    private boolean sampled;
    private final HairSurface skull=new HairSurface(),hair=new HairSurface();
    private final Vector3f vertex=new Vector3f(),worldUp=new Vector3f();

    static void register() {
        WorldRenderEvents.AFTER_ENTITIES.register(ctx->{
            if (session!=null && ctx.camera()==session.mc.gameRenderer.getCamera()) session.renderArm(ctx);
        });
    }
    Petting(AbstractClientPlayerEntity bot) {
        target=bot;
        bedrock=BotModels.bedrock(bot)!=null;
        originalHudHidden=mc.options.hudHidden;
        var window=mc.getWindow().getHandle();
        oldCursor=GLFW.glfwGetInputMode(window,GLFW.GLFW_CURSOR);
        GLFW.glfwSetInputMode(window,GLFW.GLFW_CURSOR,GLFW.GLFW_CURSOR_HIDDEN);
        mouseX=mc.mouse.getX(); mouseY=mc.mouse.getY();
        session=this;
    }
    void dispose() {
        if (session!=this) return;
        session=null;
        mc.options.hudHidden=originalHudHidden;
        GLFW.glfwSetInputMode(mc.getWindow().getHandle(),GLFW.GLFW_CURSOR,oldCursor);
    }
    public static float lowerHand() {
        return session==null?0:Math.min(1,session.motion.camera*4);
    }
    public static boolean active() { return session!=null; }
    public static boolean touching(AbstractClientPlayerEntity bot) {
        var motion=forBot(bot);
        return motion!=null && motion.touching();
    }

    public static boolean rejected(AbstractClientPlayerEntity bot) {
        var motion=forBot(bot);
        return motion!=null && motion.rejected;
    }

    static PetMotion forBot(AbstractClientPlayerEntity bot) {
        return session!=null && session.target==bot ? session.motion:null;
    }

    /** Sample the actual animated head transform, including all parent bones. */
    public static void sampleHead(MatrixStack m,float x,float y,float z) {
        if (session==null || session.sampled) return;
        m.peek().getPositionMatrix().transformPosition(x,y+8,z,session.sample);
        m.peek().getPositionMatrix().transformDirection(0,1,0,session.headUp);
        session.sampled=true;
    }
    public static boolean hair(String name) {
        return name.contains("hair") || name.contains("bang") || name.contains("fringe")
                || name.contains("волос") || name.contains("髪");
    }
    static boolean scalp(String key) {
        // Outer skin layers often have a mostly transparent top (Teto, Typbon).
        return !decoration(key) && !key.equals("layer") && !key.equals("hatlayer");
    }
    static boolean decoration(String key) {
        return key.contains("ribbon") || key.contains("bow") || key.contains("horn") || key.contains("accessory");
    }
    public static void hairVertex(Matrix4f matrix,float x,float y,float z,boolean soft) {
        if (session!=null && session.sampled) (soft?session.hair:session.skull).vertex(matrix,x,y,z);
    }
    public static Vector3f compressed(Matrix4f matrix,float x,float y,float z) {
        var s=session;
        var v=matrix.transformPosition(x,y,z,s.vertex);
        if (!s.sampled) return v;
        float pressure=Math.clamp((s.motion.reach-.75f)*4,0f,1f);
        return v.fma(-pressure*s.hair.depression(v,s.sample),s.worldUp);
    }
    public static void soften(MatrixStack m) {
        if (session==null) return;
        var motion=session.motion;
        m.translate(motion.hair()*.044f,-motion.drop()*5,0);
    }
    public static View view(Camera camera,float delta) {
        if (session==null || session.mc.gameRenderer.getCamera()!=camera) return null;
        return session.update(camera,delta);
    }
    private View update(Camera camera,float delta) {
        if (mc.player==null || mc.world!=target.getWorld() || target.isRemoved()) return null;
        this.delta=delta;
        sampled=false;
        hair.clear();
        skull.clear();
        long now=System.nanoTime();
        float dt=Math.clamp((now-last)/1e9f,0f,.075f);
        last=now; frameTime=dt;
        double mx=mc.mouse.getX(),my=mc.mouse.getY();
        float unit=5f/Math.max(1,mc.getWindow().getHeight());
        boolean wasRejected=motion.rejected;
        motion.advance(dt,(float)(mx-mouseX)*unit,(float)(my-mouseY)*unit);
        mouseX=mx; mouseY=my;
        mc.options.hudHidden=originalHudHidden || motion.camera>.32f;
        if (!wasRejected && motion.rejected)
            mc.player.playSound(SoundEvents.ENTITY_CAT_HISS,.17f,1.14f);
        else if (now>nextSound && motion.sound()) {
            mc.player.playSound(SoundEvents.ENTITY_CAT_PURR,.14f,1.05f+motion.comfort*.11f);
            nextSound=now+1_350_000_000L;
        }
        Vec3d pos=target.getLerpedPos(delta);
        Vec3d fallback=new Vec3d(0,target.getEyeHeight(target.getPose())+.27,0);
        Vec3d anchor=observed==null?fallback:observed;
        crown=crown==null?anchor:crown.lerp(anchor,1-Math.exp(-dt*(motion.camera<.6f?16:3.4)));
        Vec3d top=pos.add(crown);
        Vec3d source=camera.getPos();
        Vec3d away=source.subtract(top).multiply(1,0,1).normalize();
        double distance=Math.clamp(.67/Math.tan(Math.toRadians(mc.options.getFov().getValue()*.5)),.88,1.52);
        Vec3d dest=top.add(away.multiply(distance)).add(0,-.145,0);
        var hit=mc.world.raycast(new RaycastContext(source,dest,RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,mc.player));
        if (hit.getType()!=HitResult.Type.MISS) {
            motion.leave();
            dest=hit.getPos().lerp(source,.12);
        }
        float blend=motion.camera;
        Vec3d at=source.lerp(dest,blend);
        Vec3d aim=top.add(0,-.185,0).subtract(at);
        float yaw=(float)Math.toDegrees(Math.atan2(-aim.x,aim.z));
        float pitch=(float)Math.toDegrees(Math.atan2(-aim.y,aim.horizontalLength()));
        return new View(at,MathHelper.lerpAngleDegrees(blend,camera.getYaw(),yaw),
                MathHelper.lerp(blend,camera.getPitch(),pitch));
    }

    private void renderArm(WorldRenderContext ctx) {
        var m=ctx.matrixStack();
        var player=mc.player;
        if (m==null || player==null || ctx.consumers()==null || crown==null || target.isRemoved()) return;
        var cam=ctx.camera();
        Vec3d base=target.getLerpedPos(delta).subtract(cam.getPos());
        Vec3d contact=null;
        Matrix4f inverse=null;
        if (sampled) {
            inverse=new Matrix4f(m.peek().getPositionMatrix()).invert();
            Vector3f p=inverse.transformPosition(sample,new Vector3f());
            Vec3d relative=new Vec3d(p.x,p.y,p.z).subtract(base);
            if (relative.y>.4 && relative.y<3.6 && relative.horizontalLength()<1) {
                contact=base.add(relative);
                observed=observed==null?relative:observed.lerp(relative,1-Math.exp(-frameTime*40));
            }
        }
        if (motion.reach<.001f || player.isInvisible()) return;
        if (!(mc.getEntityRenderDispatcher().getRenderer(player) instanceof PlayerEntityRenderer renderer)) return;
        boolean right=player.getMainArm()==Arm.RIGHT;
        float side=right?1:-1;
        float x=motion.x(),z=motion.z(),lift=1-motion.reach;
        Vec3d top=base.add(observed==null?crown:observed);
        float yaw=(float)Math.toRadians(-cam.getYaw());
        // World-space contact on the curved crown, with the forearm entering from the dominant side.
        Vec3d grip=new Vec3d(-x*.232-side*lift*.68,
                (bedrock?.112:.056)-.032*x*x-.024*z*z+lift*.19-lift*lift*.87,
                (bedrock?-.026:-.07)-z*.16-lift*.54).rotateY(yaw);
        boolean slim=player.getSkinTextures().model()==net.minecraft.client.util.SkinTextures.Model.SLIM;
        float heading=yaw+(float)Math.PI+(float)Math.atan2(side*.59f-x*.29f,.94f-z*.13f);
        float tilt=.035f+lift*.48f;
        Vec3d tip=top.add(grip);
        if (contact!=null && motion.reach>.75f) {
            float width=(slim?1.5f:2f)*.81f/16;
            // Match the head's slope along the forearm, limiting the angle on steep poses.
            var up=inverse.transformDirection(headUp,new Vector3f()).rotateY(-heading);
            if (up.y>1e-5f) tilt+=Math.clamp((float)Math.atan2(up.z,up.y),-.14f,.14f)*motion.reach;
            float slope=(float)Math.tan(tilt);
            float surface=skull.support(inverse,sample,(float)grip.x,(float)grip.z,heading,width,slope);
            // On narrow heads the fingertips can cross the silhouette. Use
            // the central scalp as a reference instead of snapping to a hair tip.
            if (!Float.isFinite(surface))
                surface=skull.support(inverse,sample,0,0,heading,width,0);
            if (!Float.isFinite(surface) && Float.isFinite(hair.support(inverse,sample,
                    (float)grip.x,(float)grip.z,heading,width,slope))) surface=-.06f;
            if (Float.isFinite(surface)) {
                m.peek().getPositionMatrix().transformDirection(0,1,0,worldUp);
                surface=hair.cushion(inverse,sample,(float)grip.x,(float)grip.z,heading,width,slope,surface,frameTime);
            } else hair.release();
            if (Float.isFinite(surface)) {
                // The palm is two skin pixels deep on either side of the centre.
                // Allow a small compression of the hair under the sleeve.
                double height=surface+2*.81/16/Math.cos(tilt)-.009;
                var resting=contact.add(grip.x,height+lift*.19-lift*lift*.87,grip.z);
                float blend=Math.clamp((motion.reach-.75f)*4,0f,1f);
                tip=tip.lerp(resting,blend*blend*(3-2*blend));
            }
        }
        m.push();
        try {
            m.translate(tip.x,tip.y,tip.z);
            m.multiply(new Quaternionf().rotateY(heading).rotateX(tilt-(float)Math.PI/2));
            m.scale(.81f,1.41f,.81f);
            m.translate(side*(slim?5.5:6)/16,-.75,0);
            int light=WorldRenderer.getLightmapCoordinates(player.getWorld(),target.getBlockPos().up());
            HandLink.drawArm(player,renderer,m,ctx.consumers(),light,right);
        } finally { m.pop(); }
    }
}
