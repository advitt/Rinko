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
    private static KeyBinding key;
    private static final String[] LABELS={"Дать пять","Погладить","Взять за руку","Поговорить"};
    private final AbstractClientPlayerEntity target;
    private WheelComponent wheel;
    private Petting pet;
    private net.minecraft.client.option.Perspective previousView;
    private TextBoxComponent input;

    static void register(String mod) {
        Petting.register();
        HandLink.register();
        key=KeyBindingHelper.registerKeyBinding(new KeyBinding("key."+mod+".actions",
                InputUtil.Type.KEYSYM,GLFW.GLFW_KEY_G,"key.categories.gameplay"));
        ClientPlayConnectionEvents.DISCONNECT.register((handler,mc)->InteractionPose.reset());
        ClientTickEvents.END_CLIENT_TICK.register(mc->{
            InteractionPose.tick(mc);
            BotModels.tick(mc);
            while (key.wasPressed()) {
                if (mc.currentScreen!=null || mc.player==null || mc.getServer()==null) continue;
                if (mc.targetedEntity instanceof AbstractClientPlayerEntity p && valid(mc,p))
                    mc.setScreen(new ActionWheel(p));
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
        wheel=new WheelComponent(this::label,this::choose,integration.offersGift());
        root.child(wheel);
    }

    private String label(int i) {
        if (i==3 && integration.offersGift()) {
            var held=client.player.getMainHandStack();
            if (held.isEmpty()) return "Возьми подарок в руку";
            return "Подарить 1 × "+textRenderer.trimToWidth(held.getName().getString(),110);
        }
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
                if (integration.offersGift()) integration.gift(target);
                else { dialogue(); return; }
            }
        }
        close();
    }

    @Override public void mouseMoved(double x,double y) { wheel.pointerMoved(); }
    @Override public boolean mouseClicked(double x,double y,int button) {
        if (button==1) { close(); return true; }
        if (pet!=null && button==0) { close(); return true; }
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
    }
}
