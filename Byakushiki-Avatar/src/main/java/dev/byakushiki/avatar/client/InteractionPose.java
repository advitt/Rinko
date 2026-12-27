package dev.byakushiki.avatar.client;

import dev.tungstenbot.api.BotCompanion;
import dev.tungstenbot.bot.BotManager;
import dev.tungstenbot.api.BotInteractions;
import net.minecraft.text.Text;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;

/** Client-only gestures. Never replace or cancel a Byakushiki task. */
public record InteractionPose(float arm,String emotion,PetMotion pet) {
    public static final InteractionPose NONE=new InteractionPose(0,"",null);
    private static AbstractClientPlayerEntity hand, gesture;
    private static BotCompanion.Grip grip;
    private static long request;
    private static long start;

    public static boolean holding(AbstractClientPlayerEntity bot) { return hand==bot && grip!=null && grip.active(); }

    static String heldName() {
        return hand!=null && holding(hand) ? hand.getGameProfile().getName() : null;
    }

    static void toggle(AbstractClientPlayerEntity bot) {
        if (hand==bot) { release(); return; }
        var mc=MinecraftClient.getInstance();
        var server=mc.getServer();
        var player=mc.player;
        if (server==null || player==null) return;
        long ticket=++request;
        var playerId=player.getUuid();
        var botId=bot.getUuid();
        var name=bot.getGameProfile().getName();
        var arm=HandLink.preferredArm(player,bot);
        server.execute(()->{
            var leader=server.getPlayerManager().getPlayer(playerId);
            var entity=BotManager.getBot(name);
            var contact=leader!=null && entity!=null && entity.getServer()==server && entity.getUuid().equals(botId)
                    ?entity.companion().startHoldingHands(leader,arm):null;
            mc.execute(()->{
                if (ticket!=request || mc.getServer()!=server || mc.player!=player
                        || bot.getWorld()!=mc.world || !BotInteractions.inReach(player,bot)) {
                    if (contact!=null) contact.close();
                    return;
                }
                if (contact==null || !contact.active()) {
                    player.sendMessage(Text.literal("Сначала включи сопровождение этого бота"),true);
                    return;
                }
                if (grip!=null) grip.close();
                hand=bot;
                grip=contact;
                HandLink.start(bot,arm,contact);
            });
        });
    }

    static void release() {
        request++;
        if (grip!=null) grip.close();
        grip=null;
        hand=null;
        HandLink.end(false);
    }

    static void reset() { release(); HandLink.end(true); gesture=null; }

    static void tick(MinecraftClient mc) {
        if (hand!=null && (!grip.active() || mc.player==null || hand.getWorld()!=mc.world
                || !BotInteractions.inReach(mc.player,hand))) release();
        if (gesture!=null && (gesture.isRemoved() || System.nanoTime()-start>1_300_000_000L)) gesture=null;
    }
    static void highFive(AbstractClientPlayerEntity bot) {
        gesture=bot; start=System.nanoTime();
    }
    public static InteractionPose get(AbstractClientPlayerEntity bot) {
        var faceCue=HugScreen.expression(bot);
        if(!faceCue.isEmpty()) return new InteractionPose(0,faceCue,null);
        float arm=0;
        var pet=Petting.forBot(bot);
        if (pet!=null) {
            String face=pet.rejected?"angry":pet.irritation>.32f?"fear":pet.comfort>.22f?"happy":"";
            return new InteractionPose(arm,face,pet);
        }
        if (gesture==bot) {
            double t=(System.nanoTime()-start)/1e9;
            float amount=(float)Math.clamp(Math.min(t*5,(1.2-t)*3),0,1);
            arm+=amount*(132-arm);
            return new InteractionPose(arm,"happy",null);
        }
        return hand==bot?new InteractionPose(0,"happy",null):NONE;
    }
}
