package dev.byakushiki.avatar.client;

import io.wispforest.owo.ui.base.BaseOwoScreen;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.StackLayout;
import io.wispforest.owo.ui.core.OwoUIAdapter;
import dev.tungstenbot.api.BotInteractions;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import io.wispforest.owo.ui.component.Components;
import io.wispforest.owo.ui.component.TextBoxComponent;
import io.wispforest.owo.ui.core.Component;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.Positioning;
import io.wispforest.owo.ui.core.Sizing;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

public final class ActionWheel extends BaseOwoScreen<StackLayout> {
    private final AvatarIntegration integration;
    private final boolean hugSector;
    private static KeyBinding key;
    private static final String[] LABELS={"Дать пять","Погладить","Взять за руку","Поговорить"};
    private final AbstractClientPlayerEntity target;
    private WheelComponent wheel;
    private Petting pet;
    private net.minecraft.client.option.Perspective previousView;
    private TextBoxComponent input;

    static void register(String mod) {
        Petting.register();
        HugScreen.register();
        HandLink.register();
        key=KeyBindingHelper.registerKeyBinding(new KeyBinding("key."+mod+".actions",
                InputUtil.Type.KEYSYM,GLFW.GLFW_KEY_G,"key.categories.gameplay"));
        net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback.EVENT.register((draw,tick)->{
            var mc=MinecraftClient.getInstance();
            var held=InteractionPose.heldName();
            if (held==null || mc.options.hudHidden || mc.currentScreen!=null) return;
            String label=held+" · за руку · "+"Ctrl + "+key.getBoundKeyLocalizedText().getString()+" — отпустить";
            int x=draw.getScaledWindowWidth()-mc.textRenderer.getWidth(label)-10;
            draw.fill(x-4,5,draw.getScaledWindowWidth()-6,20,0xb014101c);
            draw.drawTextWithShadow(mc.textRenderer,label,x,8,0xffeadcff);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler,mc)->InteractionPose.reset());
        ClientTickEvents.END_CLIENT_TICK.register(mc->{
            InteractionPose.tick(mc);
            BotModels.tick(mc);
            while (key.wasPressed()) {
                if (mc.currentScreen!=null || mc.player==null || mc.getServer()==null) continue;
                if (hasControlDown() && InteractionPose.heldName()!=null) {
                    InteractionPose.release();
                    continue;
                }
                if (mc.targetedEntity instanceof AbstractClientPlayerEntity p && valid(mc,p)) {
                    if(hasShiftDown()) HugScreen.open(mc,p);
                    else mc.setScreen(new ActionWheel(p));
                }
                else mc.player.sendMessage(Text.literal("Наведи прицел на бота рядом"),true);
            }
        });
    }

    private static boolean valid(MinecraftClient mc,AbstractClientPlayerEntity p) {
        return mc.getServer()!=null && mc.player!=null && p.getWorld()==mc.world
                && BotInteractions.canInteract(mc.player,p);
    }

    ActionWheel(AbstractClientPlayerEntity target) {
        super(Text.literal("Действия"));
        this.target=target;
        integration=BotModels.integration(target);
        hugSector=integration.hugInRightSector();
    }
    @Override public boolean shouldPause() { return false; }
    @Override public void tick() {
        if (!valid(client,target) || (pet!=null && (pet.motion.done() || !client.options.getPerspective().isFirstPerson()
                || target.isSleeping() || client.player.isSleeping() || client.player.hurtTime>0))) super.close();
    }
    @Override public void close() {
        if (pet!=null && !pet.motion.leaving()) pet.motion.leave();
        else super.close();
    }
    @Override public void removed() {
        if (pet!=null) {
            pet.dispose();
            pet=null;
            if (previousView!=null && client.options.getPerspective().isFirstPerson())
                client.options.setPerspective(previousView);
        }
        if (wheel!=null) wheel.caption.close();
        super.removed();
    }

    @Override protected OwoUIAdapter<StackLayout> createAdapter() {
        return OwoUIAdapter.create(this,Containers::stack);
    }

    @Override protected void build(StackLayout root) {
        wheel=new WheelComponent(this::label,this::choose,hugSector);
        root.child(wheel);
    }

    private String label(int i) {
        if (i==3 && hugSector) return "Обнять";
        if (i==2 && InteractionPose.holding(target)) return "Отпустить";
        return LABELS[i];
    }

    @Override protected void init() {
        super.init();
        if (input!=null) input.horizontalSizing(inputWidth());
    }

    private Sizing inputWidth() { return Sizing.fixed(Math.clamp(width/3,164,252)); }

    private void dialogue() {
        input=Components.textBox(inputWidth());
        input.setMaxLength(220);
        input.setSuggestion("Сообщение для "+target.getGameProfile().getName());
        input.onChanged().subscribe(s->input.setSuggestion(s.isEmpty()?"Сообщение":null));
        input.positioning(Positioning.relative(50,100)).margins(Insets.bottom(31));
        var root=uiAdapter.rootComponent;
        root.queue(()->{
            root.removeChild(wheel).child(input);
            root.focusHandler().focus(input,Component.FocusSource.MOUSE_CLICK);
        });
    }

    private void choose(int i) {
        if (i<0 || !valid(client,target)) { close(); return; }
        switch (i) {
            case 0 -> {
                integration.highFive(target);
                InteractionPose.highFive(target);
                client.player.swingHand(net.minecraft.util.Hand.MAIN_HAND);
                client.player.playSound(SoundEvents.ENTITY_PLAYER_ATTACK_NODAMAGE,.45f,1.4f);
            }
            case 1 -> {
                if (client.getCameraEntity()!=client.player || client.player.isInvisible() || target.isSleeping()) {
                    close();
                    return;
                }
                if (InteractionPose.holding(target)) InteractionPose.release();
                previousView=client.options.getPerspective();
                if (!previousView.isFirstPerson())
                    client.options.setPerspective(net.minecraft.client.option.Perspective.FIRST_PERSON);
                pet=new Petting(target);
                return;
            }
            case 2 -> InteractionPose.toggle(target);
            case 3 -> {
                if (hugSector) HugScreen.open(client,target);
                else dialogue();
                return;
            }
        }
        close();
    }

    @Override public void mouseMoved(double x,double y) { wheel.pointerMoved(); }
    @Override public boolean mouseClicked(double x,double y,int button) {
        if (button==1) { close(); return true; }
        if (pet!=null && button==0) { close(); return true; }
        if (!hugSector && input==null && pet==null && button==0) {
            var l=WheelLayout.fit(width,height);
            if(Math.hypot(l.localX(x),l.localY(y))<=46) { HugScreen.open(client,target); return true; }
        }
        return super.mouseClicked(x,y,button);
    }
    @Override public boolean keyPressed(int code,int scan,int mods) {
        if (input!=null) {
            if (code==GLFW.GLFW_KEY_ENTER || code==GLFW.GLFW_KEY_KP_ENTER) {
                String s=input.getText().strip();
                if (!s.isEmpty() && valid(client,target)) {
                    String name=target.getGameProfile().getName();
                    client.getNetworkHandler().sendChatCommand(integration.dialogue(name,s));
                    close();
                }
                return true;
            }
            return super.keyPressed(code,scan,mods);
        }
        if (pet==null && code==GLFW.GLFW_KEY_R) { HugScreen.open(client,target); return true; }
        if (key.matchesKey(code,scan)) { close(); return true; }
        if (code==GLFW.GLFW_KEY_RIGHT || code==GLFW.GLFW_KEY_LEFT) {
            wheel.step(code==GLFW.GLFW_KEY_RIGHT?1:-1);
            return true;
        }
        if (pet==null && code==GLFW.GLFW_KEY_ENTER) { wheel.confirm(); return true; }
        return super.keyPressed(code,scan,mods);
    }

    @Override public void render(DrawContext c,int mx,int my,float delta) {
        if (pet!=null) return;
        super.render(c,mx,my,delta);
        if(hugSector || input!=null) return;
        var l=WheelLayout.fit(width,height);
        int x=Math.round(l.centerX()),y=Math.round(l.centerY());
        boolean hover=Math.hypot(l.localX(mx),l.localY(my))<=46;
        int ink=hover?0xff24162d:0xfff4f0fb;
        int tile=hover?0xffd1bcff:0xf3000000;
        var matrix=c.getMatrices();
        matrix.push();
        matrix.translate(x,y,0);
        float unit=l.scale()*3;
        matrix.scale(unit,unit,1);
        for(int row=-14;row<14;row++) {
            int edge=(int)Math.round(Math.sqrt(196-(row+.5)*(row+.5)));
            c.fill(-edge,row,edge,row+1,tile);
        }
        WheelComponent.hugIcon(c,ink);
        matrix.pop();
        if(hover || !wheel.captionVisible())
            c.drawCenteredTextWithShadow(textRenderer,"R · Обнять",x,y-Math.round(64*l.scale())-10,0xfff0e2ff);
    }
}
