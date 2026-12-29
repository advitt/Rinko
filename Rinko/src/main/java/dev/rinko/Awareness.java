package dev.rinko;

import dev.byakushiki.bot.BotManager;
import dev.byakushiki.bot.BotPlayerEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import dev.byakushiki.api.BotInteractions;
import dev.byakushiki.api.BotPerception;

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

    public static void hug(BotPlayerEntity bot,String result) {
        if (result==null || !result.matches("declined|completed|cancelled")) return;
        of(bot).moments.note("hug",result,true,bot.getServer().getTicks());
        Conversation.LOCAL.contact(bot.getUuid(),"pair","hug",result,System.nanoTime());
    }

    public static void interact(MinecraftServer server,UUID playerId,String name,UUID id,String action,
                                String appearance,String playerAppearance) {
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
        if (!BotInteractions.canInteract(player,bot)) return;
        boolean important=true;
        switch (action) {
            case "holding_hands" -> a.holding=true;
            case "petted" -> a.petting=true;
            case "petting_rejected" -> a.petting=false;
            case "released","high_five" -> important=false;
            default -> { return; }
        }
        a.moments.note(action,"",important,server.getTicks());
        Conversation.LOCAL.gesture(id,action,System.nanoTime());
    }

    private static String item(ItemStack stack) {
        return stack.isEmpty()?"empty":Registries.ITEM.getId(stack.getItem()).toString();
    }

    // Sample only on inspection. A single crosshair ray misses even nearby trees.
    static List<Map<String,Object>> visibleLogs(BotPlayerEntity bot) {
        var world=bot.getServerWorld();
        var eye=bot.getEyePos();
        var facing=bot.getRotationVec(1);
        var logs=new ArrayList<Map<String,Object>>();
        int rays=0;
        for (var pos:BlockPos.iterateOutwards(bot.getBlockPos(),12,5,12)) {
            if (!world.isChunkLoaded(pos) || !world.getBlockState(pos).isIn(BlockTags.LOGS)) continue;
            var target=Vec3d.ofCenter(pos);
            var to=target.subtract(eye);
            if (to.lengthSquared()>144 || to.normalize().dotProduct(facing)<=.3) continue;
            if (++rays>32) break;
            var hit=world.raycast(new RaycastContext(eye,target,RaycastContext.ShapeType.OUTLINE,
                    RaycastContext.FluidHandling.NONE,bot));
            if (hit.getType()!=HitResult.Type.BLOCK || !hit.getBlockPos().equals(pos)) continue;
            logs.add(Map.of("block",Registries.BLOCK.getId(world.getBlockState(pos).getBlock()).toString(),
                    "x",pos.getX(),"y",pos.getY(),"z",pos.getZ()));
            if (logs.size()==3) break;
        }
        return logs;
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
        data.put("facing",bot.getHorizontalFacing().asString());
        var hit=bot.raycast(8,1,false);
        if (hit instanceof BlockHitResult block && hit.getType()==HitResult.Type.BLOCK) {
            var pos=block.getBlockPos();
            data.put("lookingAtPosition",Map.of("x",pos.getX(),"y",pos.getY(),"z",pos.getZ(),"face",block.getSide().asString()));
        }
        data.put("visibleLogsWithin12",visibleLogs(bot));
        data.put("self",Map.of("model",a.body,"pose",bot.getPose().name(),"mainHand",item(bot.getMainHandStack()),
                "offHand",item(bot.getOffHandStack()),"onFire",bot.isOnFire(),"inWater",bot.isTouchingWater(),
                "holdingHands",a.holding,"beingPetted",a.petting));
        var player=a.owner==null?null:world.getPlayerByUuid(a.owner);
        if (player!=null && BotPerception.visible(bot,player,24))
            data.put("player",Map.of("distance",Math.round(player.distanceTo(bot)*10)/10.0,
                    "facing",player.getHorizontalFacing().asString(),"x",player.getBlockX(),"y",player.getBlockY(),"z",player.getBlockZ(),
                    "pose",player.getPose().name(),"mainHand",item(player.getMainHandStack()),"model",a.playerBody));
        data.put("recentEvents",a.moments.recent(bot.getServer().getTicks()));
        return data;
    }
}
