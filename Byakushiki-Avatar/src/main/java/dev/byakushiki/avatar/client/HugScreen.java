package dev.byakushiki.avatar.client;

import dev.tungstenbot.api.BotInteractions;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Objects;
import java.util.Properties;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.option.Perspective;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.text.Text;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

/** The player keeps their first-person viewpoint. Only the partner's visual pose moves. */
public final class HugScreen extends Screen {
    private static HugScreen current;
    private static HugMotion.Variant lastVariant;
    private final AbstractClientPlayerEntity bot;
    private final AvatarIntegration integration;
    private final String key;
    private final MotionProfile style;
    private final HugRig rig=new HugRig();
    private final ContactSurface mesh=new ContactSurface();
    private final ContactHand leading=new ContactHand(),following=new ContactHand();
    private boolean playing,drawing,capturing,completed;
    private final float trust;
    private float hp,botHp,delta,dt,yaw;
    private final boolean oldHud;
    private Perspective oldView;
    private double started,last,cancel=-1;
    private Vec3d axis,body,origin,initial;
    private HugMotion.Pose pose;
    private HugMotion.Variant variant;

    private HugScreen(MinecraftClient mc,AbstractClientPlayerEntity target) {
        super(Text.literal("Объятие"));
        bot=target;
        integration=BotModels.integration(bot);
        key=identity();
        style=BotModels.motion(bot);
        oldHud=mc.options.hudHidden;
        trust=integration.trust(bot.getUuid())+legacyTrust();
    }
    private String identity() {
        return bot.getUuid()+"."+Objects.toString(integration.identity(bot.getUuid()),"local")+"."+BotModels.modelKey(bot);
    }
    // Older profiles may carry an earned trust bonus. No configuration is required.
    private float legacyTrust() {
        var path=FabricLoader.getInstance().getConfigDir().resolve(integration.id()).resolve("contact.properties");
        if(!Files.isRegularFile(path)) return 0;
        try(var r=Files.newBufferedReader(path)) {
            var p=new Properties();
            p.load(r);
            float gain=Float.parseFloat(p.getProperty(key+".gain","0"));
            return Float.isFinite(gain)?Math.max(0,gain):0;
        } catch(IOException | IllegalArgumentException ignored) { return 0; }
    }
    static void open(MinecraftClient mc,AbstractClientPlayerEntity target) {
        var screen=new HugScreen(mc,target);
        mc.setScreen(screen);
        // Shift+G can leave the player crouched until the next input tick.
        if(!mc.player.isSneaking()) screen.start();
    }
    @Override public boolean shouldPause() { return false; }
    @Override public void renderBackground(DrawContext c,int x,int y,float partial) {}
    @Override public void render(DrawContext c,int x,int y,float partial) {
        if(!playing) c.drawCenteredTextWithShadow(textRenderer,"Отпусти Shift",width/2,height-18,0xffeeeaf4);
        else if(last-started<1.6 && cancel<0)
            c.drawCenteredTextWithShadow(textRenderer,"Esc · отпустить",width/2,height-18,0xffeeeaf4);
    }

    private boolean valid() {
        return client.player!=null && client.getServer()!=null && bot.getWorld()==client.world
                && BotInteractions.canInteract(client.player,bot) && client.getCameraEntity()==client.player
                && !bot.isSleeping() && !client.player.isSleeping() && key.equals(identity());
    }
    private boolean agrees() {
        var mood=integration.emotion(bot.getUuid(),client.world.getTime());
        return trust>=.30f && !"fear".equals(mood) && !"angry".equals(mood);
    }
    private static boolean still(AbstractClientPlayerEntity e) {
        return e.isOnGround() && !e.hasVehicle() && !e.isUsingItem() && !e.isSwimming()
                && !e.isInvisible() && !e.isSneaking() && e.getVelocity().horizontalLength()<.09 && e.hurtTime==0;
    }
    private static double now() { return System.nanoTime()*1e-9; }
    private void refuse(String reason) {
        super.close();
        client.player.sendMessage(Text.literal(reason),true);
    }
    private void start() {
        if(!valid()) { super.close(); return; }
        if(!agrees()) { refuse("Давай в другой раз"); return; }
        var p=client.player;
        origin=p.getPos();
        initial=bot.getPos();
        axis=initial.subtract(origin).multiply(1,0,1).normalize();
        if(!still(p) || !still(bot) || axis.lengthSquared()<.1 ||
                Math.abs(initial.y-origin.y)>.48 || initial.distanceTo(origin)>2.6) {
            refuse("Встаньте рядом на ровной земле"); return;
        }
        if(blocked(p.getEyePos(),bot.getEyePos())) { refuse("Между вами препятствие"); return; }
        InteractionPose.reset();
        variant=HugMotion.Variant.next(lastVariant,java.util.concurrent.ThreadLocalRandom.current());
        lastVariant=variant;
        oldView=client.options.getPerspective();
        client.options.setPerspective(Perspective.FIRST_PERSON);
        client.options.hudHidden=true;
        hp=p.getHealth(); botHp=bot.getHealth();
        started=last=now();
        playing=true;
        current=this;
    }
    @Override public void tick() {
        if(!valid()) { super.close(); return; }
        if(!playing) {
            if(!client.player.isSneaking()) start();
            return;
        }
        double t=now()-started;
        if(cancel>=0) {
            if(t-cancel>=HugMotion.CANCEL) super.close();
            return;
        }
        var p=client.player;
        if(!still(p) || !still(bot) || p.getHealth()<hp || bot.getHealth()<botHp || !agrees()
                || !client.options.getPerspective().isFirstPerson() || !client.isWindowFocused()
                || origin.distanceTo(p.getPos())>.14 || initial.distanceTo(bot.getPos())>.16) { close(); return; }
        if(t>=HugMotion.END) { completed=true; super.close(); }
    }
    @Override public void close() {
        if(!playing) super.close();
        else if(cancel<0) cancel=now()-started;
    }
    @Override public boolean mouseClicked(double x,double y,int button) {
        if(button==1) { close(); return true; }
        return playing || super.mouseClicked(x,y,button);
    }
    @Override public boolean keyPressed(int code,int scan,int mods) {
        if(code==GLFW.GLFW_KEY_G || code==GLFW.GLFW_KEY_ESCAPE) { close(); return true; }
        return playing || super.keyPressed(code,scan,mods);
    }
    @Override public void removed() {
        if(current!=this) return;
        client.options.hudHidden=oldHud;
        current=null;
        if(client.options.getPerspective().isFirstPerson()) client.options.setPerspective(oldView);
        if(client.world!=null && client.world==bot.getWorld() && key.equals(identity()))
            integration.contact(bot,"pair","hug",completed?"completed":"cancelled");
    }

    static void register() {
        WorldRenderEvents.AFTER_ENTITIES.register(ctx->{
            if(current!=null && current.client.currentScreen==current) current.draw(ctx);
        });
    }
    public static void capture(AbstractClientPlayerEntity entity) {
        if(current!=null) current.capturing=current.drawing && current.bot==entity;
    }
    public static boolean tracking() { return current!=null && current.capturing; }
    public static boolean hide(AbstractClientPlayerEntity entity) {
        return current!=null && current.bot==entity && current.pose!=null && !current.drawing;
    }
    public static float paired(AbstractClientPlayerEntity bot) {
        return current!=null && current.bot==bot && current.pose!=null?current.pose.weight():0;
    }
    static String expression(AbstractClientPlayerEntity bot) { return paired(bot)>.44f?"happy":""; }
    public static float blink() { return tracking()?current.pose.blink():0; }
    public static ContactSurface surface() { return tracking()?current.mesh:null; }
    public static void bone(MatrixStack m,String key,Vector3f palm,float elbow) {
        if(tracking()) current.rig.bone(m,key,0,0,0,palm,null,elbow);
    }
    static void bone(MatrixStack m,String key,float x,float y,float z,Vector3f palm,Rig.Bone head) {
        if(tracking()) current.rig.bone(m,key,x,y,z,palm,head,0);
    }
    public static void vanilla(AbstractClientPlayerEntity bot,BipedEntityModel<?> b,MatrixStack m) {
        if(tracking() && current.bot==bot) current.rig.vanilla(b,m,current.mesh);
    }
    private boolean blocked(Vec3d from,Vec3d to) {
        return client.world.raycast(new RaycastContext(from,to,RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,client.player)).getType()!=HitResult.Type.MISS;
    }
    public static Petting.View view(Camera cam,float delta) {
        var a=current;
        if(a==null || a.client.player==null || a.bot.getWorld()!=a.client.world
                || cam!=a.client.gameRenderer.getCamera()) return null;
        return a.camera(cam,delta);
    }
    private Petting.View camera(Camera cam,float partial) {
        delta=partial;
        double t=now();
        dt=(float)Math.clamp(t-last,0,.1);
        last=t;
        var size=rig.size();
        var p=client.player;
        var feet=p.getLerpedPos(delta);
        pose=HugMotion.sample(t-started,cancel,size,p.getEyeHeight(p.getPose()),
                initial.subtract(origin).horizontalLength(),style,variant);
        var right=new Vec3d(-axis.z,0,axis.x);
        body=feet.add(pose.place(bot.getLerpedPos(delta).subtract(feet),axis,right));
        yaw=(float)Math.toDegrees(Math.atan2(-axis.x,axis.z))+180+pose.turn();
        var eye=cam.getPos().add(0,pose.eye(),0);
        var face=body.add(0,size.face()-.055,0);
        if(cancel<0 && (blocked(eye,face) || blocked(cam.getPos(),eye))) close();
        // Keep the eye on the player. Follow the first step, then let the partner
        // move towards the shoulder instead of locking the face to screen centre.
        double down=Math.clamp((size.face()-size.shoulders())*.29,.075,.135)*pose.lean();
        if(variant==HugMotion.Variant.WAIST) {
            // Follow the hands as they arrive, then lift the gaze during the squeeze.
            double belt=Math.clamp(size.face()-.7*size.shoulders(),.45,.95);
            down+=belt*(.54*pose.near()-.12*pose.squeeze());
        }
        // Keep the stride out of the view direction. Only follow a fraction of the
        // final lateral shift so the viewer looks over the shoulder, past the cheek.
        var aim=face.subtract(eye).subtract(right.multiply(pose.side()*pose.weight()-.068*pose.near()))
                .add(0,-down-pose.stepRise(),0);
        float pan=(float)Math.toDegrees(Math.atan2(-aim.x,aim.z));
        float pitch=(float)Math.toDegrees(Math.atan2(-aim.y,aim.horizontalLength()));
        return new Petting.View(eye,MathHelper.lerpAngleDegrees(pose.track(),cam.getYaw(),pan),
                MathHelper.lerp(pose.track(),cam.getPitch(),Math.clamp(pitch,-31f,35f)));
    }
    private void draw(WorldRenderContext ctx) {
        var m=ctx.matrixStack();
        if(pose==null || m==null || ctx.consumers()==null || client.player==null || bot.getWorld()!=client.world) return;
        var relative=body.subtract(ctx.camera().getPos());
        var look=dev.tungstenbot.client.BotLook.sample(bot,delta);
        float actual=look!=null?look.body():MathHelper.lerpAngleDegrees(delta,bot.prevBodyYaw,bot.bodyYaw);
        mesh.clear();
        rig.begin(m,pose,relative,axis,last-started<.31);
        var dispatcher=client.getEntityRenderDispatcher();
        m.push();
        drawing=true;
        try {
            m.translate(relative.x,relative.y,relative.z);
            m.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(MathHelper.wrapDegrees(actual-yaw)*pose.weight()));
            dispatcher.getRenderer(bot).render(bot,bot.getYaw(),delta,m,ctx.consumers(),dispatcher.getLight(bot,delta));
        } finally { drawing=false; capturing=false; m.pop(); }
        rig.finish();
        int light=WorldRenderer.getLightmapCoordinates(client.world,bot.getBlockPos().up());
        leading.draw(ctx,rig.hand(-1),-1,dt,light,mesh,pose);
        following.draw(ctx,rig.hand(1),1,dt,light,mesh,pose);
    }
}
