package dev.rinko;

import dev.tungstenbot.bot.BotManager;
import dev.tungstenbot.bot.BotPlayerEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import dev.tungstenbot.api.BotInteractions;
import dev.tungstenbot.api.BotPerception;

import java.util.*;

/** Private integrated world only. Client gestures are checked again on the server thread. */
public final class Awareness {
    private static final Map<UUID,Awareness> states=new HashMap<>();
    private final Moments moments=new Moments();
    private UUID owner;
    private boolean close,holding,petting;
    private float health=Float.NaN,playerHealth=Float.NaN;
    private String body="unknown",playerBody="unknown";
    private static Awareness of(BotPlayerEntity bot) {
        return states.computeIfAbsent(bot.getUuid(),ignored->new Awareness());
    }
    static void clear() { states.clear(); }

    static void tick(MinecraftServer server) {
        if (!Conversation.LOCAL.enabled()) return;
        var player=server.getPlayerManager().getPlayerList().stream()
                .filter(p->!(p instanceof BotPlayerEntity) && server.isHost(p.getGameProfile())).findFirst().orElse(null);
        if (player==null) return;
        for (var bot:BotManager.getBots()) of(bot).observe(bot,player,server.getTicks());
    }

    private void observe(BotPlayerEntity bot,ServerPlayerEntity player,long now) {
        owner=player.getUuid();
        boolean same=bot.getWorld()==player.getWorld();
        double d=same?bot.squaredDistanceTo(player):Double.MAX_VALUE;
        boolean visible=BotPerception.visible(bot,player,16);
        if (visible && d<=9 && !close) {
            moments.note("player_nearby","within 3 blocks",false,now);
            close=true;
        } else if (d>36 && close) {
            close=false;
            moments.note("player_moved_away","",false,now);
        }
        if (bot.getHealth()<health) damage(bot,health,"self_hurt",now);
        if (visible && player.getHealth()<playerHealth) damage(player,playerHealth,"player_hurt",now);
        health=bot.getHealth();
        playerHealth=player.getHealth();
        if (!BotInteractions.inReach(player,bot)) { holding=false; petting=false; }
    }

    private void damage(LivingEntity who,float before,String event,long now) {
        float loss=before-who.getHealth();
        var source=who.getRecentDamageSource();
        String cause=source==null?"unknown":source.getName();
        moments.note(event,cause,loss>=3 || who.getHealth()<=6 || who.getHealth()<=who.getMaxHealth()*.3,now);
    }

    public static void interact(MinecraftServer server,UUID playerId,String name,UUID id,String action,
                                ItemStack offered,String appearance,String playerAppearance) {
        var player=server.getPlayerManager().getPlayer(playerId);
        var bot=BotManager.getBot(name);
        if (player==null || !server.isHost(player.getGameProfile()) || bot==null || !id.equals(bot.getUuid())
                || bot.getServer()!=server || bot.getWorld()!=player.getWorld()) return;
        var a=of(bot);
        if (action.equals("appearance")) {
            a.body=appearance; a.playerBody=playerAppearance;
            return;
        }
        if (action.equals("released")) a.holding=false;
        if (action.equals("petting_ended")) { a.petting=false; return; }
        if (!action.equals("gift") && !BotInteractions.canInteract(player,bot)) return;
        String detail="";
        boolean important=true;
        switch (action) {
            case "gift" -> {
                var result=BotInteractions.receiveGift(bot,player,offered,BotInteractions.GiftCost.ALWAYS);
                if (result!=BotInteractions.GiftResult.ACCEPTED) {
                    if (result==BotInteractions.GiftResult.ITEM_CHANGED)
                        player.sendMessage(Text.literal("Возьми подарок в основную руку"),true);
                    if (result==BotInteractions.GiftResult.FULL)
                        player.sendMessage(Text.literal("У бота нет места для подарка"),true);
                    return;
                }
                detail=Registries.ITEM.getId(offered.getItem()).toString();
                player.sendMessage(Text.literal("Подарок для "+name+" · ").append(offered.getName()),true);
            }
            case "holding_hands" -> a.holding=true;
            case "petted" -> a.petting=true;
            case "petting_rejected" -> a.petting=false;
            case "released","high_five" -> important=false;
            default -> { return; }
        }
        a.moments.note(action,detail,important,server.getTicks());
        Conversation.LOCAL.gesture(id,action,System.nanoTime());
    }

    private static String item(ItemStack stack) {
        return stack.isEmpty()?"empty":Registries.ITEM.getId(stack.getItem()).toString();
    }

    static Map<String,Object> snapshot(BotPlayerEntity bot) {
        var a=of(bot);
        var world=bot.getServerWorld();
        var data=new LinkedHashMap<String,Object>();
        var view=BotPerception.observe(bot);
        data.put("timeOfDay",view.timeOfDay());
        data.put("weather",view.weather());
        data.put("skyVisible",view.skyVisible());
        data.put("biome",view.biome());
        data.put("standingOn",view.standingOn());
        if (view.lookingAt()!=null) data.put("lookingAt",view.lookingAt());
        data.put("nearbyVisible",view.nearbyVisible());
        data.put("self",Map.of("model",a.body,"pose",bot.getPose().name(),"mainHand",item(bot.getMainHandStack()),
                "offHand",item(bot.getOffHandStack()),"onFire",bot.isOnFire(),"inWater",bot.isTouchingWater(),
                "holdingHands",a.holding,"beingPetted",a.petting));
        var player=a.owner==null?null:world.getPlayerByUuid(a.owner);
        if (player!=null && BotPerception.visible(bot,player,24))
            data.put("player",Map.of("distance",Math.round(player.distanceTo(bot)*10)/10.0,
                    "pose",player.getPose().name(),"mainHand",item(player.getMainHandStack()),"model",a.playerBody));
        data.put("recentEvents",a.moments.recent(bot.getServer().getTicks()));
        return data;
    }
}
