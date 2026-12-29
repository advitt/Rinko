package dev.byakushiki.avatar.client;

import dev.byakushiki.api.BotInteractions;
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

/** First-person paired gestures. Both entities stay in their world positions. */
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
    private final int fiveSide;
    private boolean struck;
    private Perspective oldView;
    private double started,last,distance,cancel=-1;
    private Vec3d axis,body,origin,initial;
    private HugMotion.Pose pose;
    private HugMotion.Variant variant;

    private HugScreen(MinecraftClient mc,AbstractClientPlayerEntity target,int fiveSide) {
        super(Text.literal(fiveSide==0 ? "Объятие" : "Дать пять"));
        this.fiveSide=fiveSide;
        bot=target;
        integration=BotModels.integration(bot);
        key=identity();
        style=BotModels.motion(bot);
        oldHud=mc.options.hudHidden;
        trust=fiveSide==0 ? integration.trust(bot.getUuid())+legacyTrust() : 0;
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
        begin(mc,target,0);
    }
    static void highFive(MinecraftClient mc,AbstractClientPlayerEntity target) {
        if (mc.player!=null) begin(mc,target,mc.player.getMainArm()==net.minecraft.util.Arm.RIGHT ? 1 : -1);
    }
    private static void begin(MinecraftClient mc,AbstractClientPlayerEntity target,int side) {
        var screen=new HugScreen(mc,target,side);
        mc.setScreen(screen);
        // Shift+G can leave the player crouched until the next input tick.
        if(!mc.player.isSneaking()) screen.start();
    }
    @Override public boolean shouldPause() { return false; }
    @Override public void renderBackground(DrawContext c,int x,int y,float partial) {}
    @Override public void render(DrawContext c,int x,int y,float partial) {
        if(!playing) c.drawCenteredTextWithShadow(textRenderer,"Отпусти Shift",width/2,height-18,0xffeeeaf4);
        else if(last-started<(fiveSide==0 ? 1.6 : .65) && cancel<0)
            c.drawCenteredTextWithShadow(textRenderer,fiveSide==0 ? "Esc · отпустить" : "Esc · отменить",width/2,height-18,0xffeeeaf4);
    }

    private boolean valid() {
        return client.player!=null && client.getServer()!=null && bot.getWorld()==client.world
                && BotInteractions.canInteract(client.player,bot) && client.getCameraEntity()==client.player
                && !bot.isSleeping() && !client.player.isSleeping() && key.equals(identity());
    }
    private boolean agrees() {
        if (fiveSide!=0) return true;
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
        if(!agrees()) {
            integration.contact(bot,"pair","hug","declined");
            refuse("Давай в другой раз");
            return;
        }
        var p=client.player;
        origin=p.getPos();
        initial=bot.getPos();
        distance=initial.subtract(origin).horizontalLength();
        axis=initial.subtract(origin).multiply(1,0,1).normalize();
        if(!still(p) || !still(bot) || axis.lengthSquared()<.1 ||
                Math.abs(initial.y-origin.y)>.48 || (fiveSide==0 && initial.distanceTo(origin)>2.6)) {
            refuse("Встаньте рядом на ровной земле"); return;
        }
        if(blocked(p.getEyePos(),bot.getEyePos())) { refuse("Между вами препятствие"); return; }
        InteractionPose.reset();
        if (fiveSide==0) {
            variant=HugMotion.Variant.next(lastVariant,java.util.concurrent.ThreadLocalRandom.current());
            lastVariant=variant;
        }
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
            if(t-cancel>=(fiveSide==0 ? HugMotion.CANCEL : HighFiveMotion.cancelDuration(distance))) super.close();
            return;
        }
        var p=client.player;
        if(!still(p) || !still(bot) || p.getHealth()<hp || bot.getHealth()<botHp || !agrees()
                || !client.options.getPerspective().isFirstPerson() || !client.isWindowFocused()
                || origin.distanceTo(p.getPos())>.14 || initial.distanceTo(bot.getPos())>.16) { close(); return; }
        if (fiveSide!=0) t=HighFiveMotion.clock(t,distance);
        if (fiveSide!=0 && !struck && t>=HighFiveMotion.CONTACT) {
            struck=true;
            p.playSound(net.minecraft.sound.SoundEvents.ENTITY_PLAYER_ATTACK_NODAMAGE,.56f,1.26f);
            integration.highFive(bot);
        }
        if(t>=(fiveSide==0 ? HugMotion.END : HighFiveMotion.END)) { completed=true; super.close(); }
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
        if(fiveSide==0 && client.world!=null && client.world==bot.getWorld() && key.equals(identity()))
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
    /** Both participants keep their equipped items. Only the renderers see empty hands. */
    public static boolean hideItems(AbstractClientPlayerEntity entity) {
        var scene=current;
        return scene!=null && scene.playing && scene.client.currentScreen==scene
                && scene.bot.getWorld()==scene.client.world && entity!=null
                && (entity==scene.bot || entity==scene.client.player);
    }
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
        double eyeHeight=p.getEyeHeight(p.getPose());
        pose=fiveSide==0 ? HugMotion.sample(t-started,cancel,size,eyeHeight,distance,style,variant)
                : HighFiveMotion.sample(t-started,cancel,size,eyeHeight,distance,fiveSide,style);
        var right=new Vec3d(-axis.z,0,axis.x);
        body=bot.getLerpedPos(delta);
        yaw=(float)Math.toDegrees(Math.atan2(-axis.x,axis.z))+180;
        var source=cam.getPos();
        var eye=pose.camera(source,feet,body,axis,right);
        var hit=client.world.raycast(new RaycastContext(source,eye,RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,p));
        if (hit.getType()!=HitResult.Type.MISS) {
            // Keep the near plane on the viewer's side even during cancellation.
            double length=eye.distanceTo(source);
            eye=source.lerp(eye,Math.clamp((source.distanceTo(hit.getPos())-.12)/Math.max(.001,length),0,1));
            if (cancel<0) close();
        }
        var face=body.add(0,size.face()-.055,0);
        if(cancel<0 && blocked(eye,face)) close();
        double down=Math.clamp((size.face()-size.shoulders())*.49,.14,.205)*pose.lean();
        if(fiveSide!=0) down+=.08*pose.five().lift();
        if(variant==HugMotion.Variant.WAIST) {
            // Follow the hands as they arrive, then lift the gaze during the squeeze.
            double belt=Math.clamp(size.face()-.7*size.shoulders(),.45,.95);
            down+=belt*(.32*pose.near()-.105*pose.squeeze());
        }
        // Keep part of the face and the near shoulder in view during contact.
        double cheek=Math.clamp(size.radius()*.62,.12,.215)*pose.near();
        var aim=face.subtract(eye).subtract(right.multiply(pose.side()*pose.weight()-cheek))
                .add(0,-down,0);
        if (fiveSide!=0) aim=aim.add(right.multiply(.135*fiveSide*pose.five().lift()));
        float pan=(float)Math.toDegrees(Math.atan2(-aim.x,aim.z));
        float pitch=(float)Math.toDegrees(Math.atan2(-aim.y,aim.horizontalLength()));
        return new Petting.View(eye,MathHelper.lerpAngleDegrees(pose.track(),cam.getYaw(),pan),
                MathHelper.lerp(pose.track(),cam.getPitch(),Math.clamp(pitch,-31f,35f)));
    }
    private void draw(WorldRenderContext ctx) {
        var m=ctx.matrixStack();
        if(pose==null || m==null || ctx.consumers()==null || client.player==null || bot.getWorld()!=client.world) return;
        var relative=body.subtract(ctx.camera().getPos());
        var look=dev.byakushiki.client.BotLook.sample(bot,delta);
        float actual=look!=null?look.body():MathHelper.lerpAngleDegrees(delta,bot.prevBodyYaw,bot.bodyYaw);
        mesh.clear();
        rig.begin(m,pose,relative,axis,last-started<(fiveSide==0 ? .31 : .17));
        var dispatcher=client.getEntityRenderDispatcher();
        m.push();
        drawing=true;
        try {
            m.translate(relative.x,relative.y,relative.z);
            m.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(MathHelper.wrapDegrees(actual-yaw)*pose.weight()));
            // Rotate about the real foot position. Delegate translation and the ground
            // shadow to the same dispatcher as an ordinary, non-interacting player.
            m.translate(-relative.x,-relative.y,-relative.z);
            dispatcher.render(bot,relative.x,relative.y,relative.z,bot.getYaw(),delta,m,ctx.consumers(),dispatcher.getLight(bot,delta));
        } finally { drawing=false; capturing=false; m.pop(); }
        rig.finish();
        int light=WorldRenderer.getLightmapCoordinates(client.world,bot.getBlockPos().up());
        leading.draw(ctx,rig.hand(-1),-1,dt,light,mesh,pose);
        following.draw(ctx,rig.hand(1),1,dt,light,mesh,pose);
    }
}
