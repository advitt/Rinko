package dev.rinko;

import dev.byakushiki.bot.BotPlayerEntity;
import dev.byakushiki.bot.CompanionSteps;
import dev.byakushiki.tungsten.TungstenRuntime;
import kaptainwutax.tungsten.helpers.BlockPlaceHelper;
import kaptainwutax.tungsten.path.PlaceRules;
import kaptainwutax.tungsten.util.ScaffoldRegistry;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.Map;

/** Cross one surveyed gap using normal player input and main-hand block interactions. */
final class BridgeCrossing {
    private final BotPlayerEntity bot;
    private final BridgeRoute route;
    private final List<BridgeRoute.Tile> steps;
    record Supply(int required,int available) {
        void check() {
            if (available<required) throw new IllegalArgumentException("not-enough-items");
        }
    }
    final Supply supply;
    private BlockPos previous;
    private int index, filled, placed, ticks;

    BridgeCrossing(BotPlayerEntity bot,String heading,float yaw,int range) {
        this.bot=bot;
        previous=bot.getBlockPos().down();
        route=new BridgeRoute(bot,range);
        var context=TungstenRuntime.push(bot.getTungstenContext());
        try {
            steps=route.find(heading,yaw);
            supply=materials(bot,cost(steps));
        } finally {
            TungstenRuntime.pop(context);
        }
    }

    // Read-only estimate for the model. Plan again at execution time because
    // other steps, player movement and construction can invalidate the survey.
    static Map<String,Object> inspect(BotPlayerEntity bot,float yaw) {
        var context=TungstenRuntime.push(bot.getTungstenContext());
        try {
            var plan=new BridgeRoute(bot,64).find("look",yaw);
            var floor=plan.getLast().floor();
            int distance=(int)Math.ceil(Math.sqrt(floor.withY(bot.getBlockY()).getSquaredDistance(bot.getBlockPos())));
            int required=cost(plan), stock=available(bot,bot.getInventory().main.size());
            return Map.of("step","bridge look 64","distance",distance,"heightChange",floor.getY()+1-bot.getBlockY(),
                    "blocksRequired",required,"hotbarBlocks",available(bot,9),"availableBlocks",stock,
                    "missing",Math.max(0,(bot.isCreative()?1:required)-stock));
        } catch (IllegalArgumentException error) {
            return Map.of("unavailable",error.getMessage(),"hotbarBlocks",available(bot,9),
                    "availableBlocks",available(bot,bot.getInventory().main.size()));
        } finally {
            TungstenRuntime.pop(context);
        }
    }

    private static int cost(List<BridgeRoute.Tile> plan) {
        return plan.stream().mapToInt(s->s.fill().size()).sum();
    }

    static Supply materials(BotPlayerEntity bot,int required) {
        return new Supply(bot.isCreative()?1:required,available(bot,bot.getInventory().main.size()));
    }

    private static int available(BotPlayerEntity bot,int slots) {
        int available=0;
        for (int i=0;i<slots;i++) {
            var stack=bot.getInventory().getStack(i);
            if (usable(bot,stack)) available+=stack.getCount();
        }
        return available;
    }

    private static boolean usable(BotPlayerEntity bot,ItemStack stack) {
        var policy=bot.getTungstenContext().canUseScaffoldHook;
        return BlockPlaceHelper.isScaffold(stack) && BlockPlaceHelper.scaffoldRank(stack)<=1
                && (policy==null || policy.test(stack));
    }

    private void equip() {
        if (usable(bot,bot.getMainHandStack())) return;
        int best=-1;
        for (int slot=0;slot<bot.getInventory().main.size();slot++) {
            var stack=bot.getInventory().getStack(slot);
            if (usable(bot,stack) && (best<0 || BlockPlaceHelper.scaffoldRank(stack)
                    < BlockPlaceHelper.scaffoldRank(bot.getInventory().getStack(best)))) best=slot;
        }
        if (best<0) throw new IllegalArgumentException("not-enough-items");
        BotPlan.equipSlot(bot,best);
    }

    int placed() { return placed; }

    void stop() {
        bot.getInputController().clearMovement();
    }

    boolean tick() {
        if (index==0 && ticks==0) supply.check();
        var context=TungstenRuntime.push(bot.getTungstenContext());
        try {
            var tile=steps.get(index);
            var floor=tile.floor();
            if (++ticks>120 || !route.safeFloor(previous) || !route.available(floor)
                    || bot.getY()<Math.min(previous.getY(),floor.getY())+0.95
                    || bot.getPos().squaredDistanceTo(Vec3d.ofBottomCenter(previous.up()))>9)
                throw new IllegalArgumentException("bridge-incomplete");
            route.checkClearance(previous,floor);
            if (filled<tile.fill().size()) {
                if (!CompanionSteps.grounded(bot)) throw new IllegalArgumentException("no-footing");
                if (place(tile.fill().get(filled))) {
                    filled++;
                    placed++;
                }
                return false;
            }
            if (!route.safeFloor(floor)) throw new IllegalArgumentException("bridge-incomplete");
            if (!walk(floor)) return false;
            previous=floor;
            ticks=filled=0;
            index++;
            if (index<steps.size()) return false;
            stop();
            return true;
        } finally {
            TungstenRuntime.pop(context);
        }
    }

    private boolean walk(BlockPos floor) {
        var input=bot.getInputController();
        var delta=Vec3d.ofBottomCenter(floor.up()).subtract(bot.getPos());
        double distance=delta.horizontalLength();
        if (distance<0.15 && Math.abs(delta.y)<0.05 && CompanionSteps.grounded(bot)) {
            input.setMovement(false,false,false,false,false,true,false);
            return true;
        }
        boolean up=delta.y>0.5;
        boolean down=delta.y< -0.5 && previous.getY()>floor.getY();
        // Ease over the lip in sneak before releasing it for a single-block drop.
        boolean drop=down && distance<0.43;
        input.setLook(CompanionSteps.yaw(delta),down?38:12);
        input.setMovement(distance>(drop?0.28:0.1),false,false,false,up && bot.isOnGround(),!drop,false);
        return false;
    }

    private boolean place(BlockPos target) {
        var input=bot.getInputController();
        var world=bot.getServerWorld();
        boolean side=target.getY()==previous.getY();
        var support=side?previous:target.down();
        Direction face=side?Direction.fromVector(target.getX()-previous.getX(),0,target.getZ()-previous.getZ()):Direction.UP;
        if (!route.safeFloor(support) || !world.canPlayerModifyAt(bot,support)
                || !world.canPlayerModifyAt(bot,target) || !PlaceRules.canPlace(world,target))
            throw new IllegalArgumentException("path-blocked");
        // To see the front face, sneak just past the edge. Back up before
        // placing a second block above it so our body is outside that cell.
        var direction=Vec3d.ofCenter(target).subtract(Vec3d.ofCenter(previous)).multiply(1,0,1);
        double offset=side?0.65:target.getY()>previous.getY()?0:0.42;
        var delta=Vec3d.ofCenter(previous).add(direction.multiply(offset)).subtract(bot.getPos());
        if (delta.horizontalLength()>0.09) {
            input.setLook(CompanionSteps.yaw(delta),50);
            input.setMovement(true,false,false,false,false,true,false);
            return false;
        }
        input.setMovement(false,false,false,false,false,true,false);
        var point=Vec3d.ofCenter(support).add(Vec3d.of(face.getVector()).multiply(0.5));
        input.lookAt(point);
        if (!bot.isSneaking() || bot.getTungstenContext().placeState().rightClickTimer>0) return false;
        var hit=bot.raycast(bot.getBlockInteractionRange(),1,false);
        if (!(hit instanceof BlockHitResult block) || hit.getType()!=HitResult.Type.BLOCK
                || !block.getBlockPos().equals(support) || block.getSide()!=face
                || !bot.canInteractWithBlockAt(support,0)) return false;
        equip();
        var stack=bot.getMainHandStack();
        var material=((BlockItem)stack.getItem()).getBlock();
        bot.getTungstenContext().placeState().rightClickTimer=4;
        var action=bot.interactionManager.interactBlock(bot,world,stack,Hand.MAIN_HAND,block);
        if (!action.isAccepted() || !world.getBlockState(target).isOf(material) || !route.safeFloor(target))
            throw new IllegalArgumentException("placement-refused");
        ScaffoldRegistry.record(target);
        bot.swingHand(Hand.MAIN_HAND,true);
        return true;
    }
}
