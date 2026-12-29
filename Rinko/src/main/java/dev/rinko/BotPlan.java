package dev.rinko;

import dev.byakushiki.api.BotInventory;
import dev.byakushiki.api.BotJob;
import dev.byakushiki.bot.BotManager;
import dev.byakushiki.bot.BotPlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket.Action;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One bounded, server-thread operation. Never executes command strings. */
final class BotPlan {
    record Step(String action, String value, int count, BlockPos pos) {}
    record Progress(int done, int total, String step, int selectedSlot, String held,
                    int placed, int mined, int transferred, int dropped, BridgeCrossing.Supply bridgeStock) {}

    static List<Step> parse(String source) {
        if (source.length()>1024) throw new IllegalArgumentException("plan-too-long");
        String[] parts=source.toLowerCase(Locale.ROOT).split(";",-1);
        if (parts.length>16) throw new IllegalArgumentException("plan-too-long");
        List<Step> result=new ArrayList<>();
        for (String part:parts) {
            var w=part.trim().split("\\s+");
            String action=w[0];
            int length=switch (action) {
                case "use" -> 1;
                case "slot","equip","pillar" -> 2;
                case "bridge","collect","give","bring","drop" -> 3;
                case "goto","look","mine","place","interact" -> 4;
                default -> throw new IllegalArgumentException("unknown-step");
            };
            if (w.length!=length) throw new IllegalArgumentException("invalid-step");
            String value=length>1?w[1]:"";
            BlockPos pos=length==4?new BlockPos(number(w[1],-29999984,29999984),
                    number(w[2],-2032,2031),number(w[3],-29999984,29999984)):null;
            int count=switch (action) {
                case "slot" -> number(value,1,9);
                case "pillar" -> number(value,1,32);
                case "bridge" -> {
                    if (!List.of("north","south","east","west","look").contains(value))
                        throw new IllegalArgumentException("invalid-direction");
                    yield number(w[2],1,64);
                }
                case "collect","give","bring","drop" -> number(w[2],1,64);
                default -> 0;
            };
            result.add(new Step(action,value,count,pos));
        }
        return List.copyOf(result);
    }

    private static int number(String raw,int min,int max) {
        if (!raw.matches("-?[0-9]{1,8}")) throw new IllegalArgumentException("invalid-step");
        int n=Integer.parseInt(raw);
        if (n<min || n>max) throw new IllegalArgumentException("invalid-step");
        return n;
    }

    private final BotPlayerEntity bot;
    private final ServerPlayerEntity player;
    private final ServerWorld world;
    private final List<Step> steps;
    private final float yaw;
    private int index, placed, mined, transferred, dropped, ticks;
    private BotJob job;
    private boolean finished;
    private String failure;
    private BlockPos mining;
    private float breakProgress;
    private boolean using;
    private Pillar build;
    private BridgeCrossing bridge;

    BotPlan(BotPlayerEntity bot, ServerPlayerEntity player, String source) {
        this.bot=bot;
        this.player=player;
        world=bot.getServerWorld();
        yaw=player.getYaw();
        steps=parse(source);
        // Validate the whole request before interrupting a follow or touching the world.
        for (Step s:steps) {
            if (s.pos!=null && !inside(s.pos)) throw new IllegalArgumentException("target-outside-world");
            switch (s.action) {
                case "collect" -> {
                    if (!adris.altoclef.TaskCatalogue.taskExists(s.value)
                            && !adris.altoclef.TaskCatalogue.taskExists(BotInventory.item(s.value)))
                        throw new IllegalArgumentException("unknown-item");
                }
                case "equip","bring","give","drop" -> BotInventory.item(s.value);
            }
        }
    }

    private boolean inside(BlockPos pos) {
        return !world.isOutOfHeightLimit(pos) && world.getWorldBorder().contains(pos);
    }

    boolean ownsTask() {
        if (BotManager.getBot(bot.getGameProfile().getName())!=bot) return false;
        if (job!=null && !finished) return job.active();
        if (build!=null && build.active()) return build.owns();
        return !BotJob.busy(bot);
    }

    void cancel() {
        if (job!=null) job.cancel();
        if (build!=null && build.active() && build.owns()) bot.getTungstenContext().stopNavigation();
        if (bridge!=null && !BotJob.busy(bot)) bridge.stop();
        if (mining!=null && !BotJob.busy(bot) && bot.getWorld()==world)
            bot.interactionManager.processBlockBreakingAction(mining,Action.ABORT_DESTROY_BLOCK,Direction.DOWN,world.getTopY(),-1);
        if (using && bot.isUsingItem() && !BotJob.busy(bot)) bot.getInputController().stopUsingItemRaw();
    }

    Progress progress() {
        return new Progress(index,steps.size(),index==steps.size()?null:steps.get(index).action,
                bot.getInventory().selectedSlot+1,Registries.ITEM.getId(bot.getMainHandStack().getItem()).toString(),
                placed+(bridge==null?0:bridge.placed()),mined,transferred,dropped,bridge==null?null:bridge.supply);
    }

    boolean tick() {
        if (world!=bot.getWorld() || !bot.isAlive() || player.isDisconnected() || !player.isAlive()
                || player.isRemoved() || player.getWorld()!=world) throw new IllegalArgumentException("recipient-unavailable");
        var s=steps.get(index);
        ticks++;
        if (job!=null) {
            if (!finished) return false;
            if (job.transferred()!=null) transferred+=job.transferred();
            if (job.dropped()!=null) dropped+=job.dropped();
            if (failure!=null) throw new IllegalArgumentException(failure);
            job=null;
        } else if (bridge!=null) {
            if (!bridge.tick()) return false;
            placed+=bridge.placed();
            bridge=null;
        } else if (build!=null) {
            if (!build.check()) return false;
            build=null;
        } else {
            var input=bot.getInputController();
            switch (s.action) {
                case "slot" -> input.selectSlot(s.count-1);
                case "equip" -> equip(s.value);
                case "look" -> input.lookAt(Vec3d.ofCenter(s.pos));
                case "goto" -> job=BotJob.move(s.pos);
                case "collect" -> job=BotJob.collect(s.value,s.count);
                case "give" -> job=BotJob.deliver(player,BotInventory.item(s.value),s.count);
                case "bring" -> job=BotJob.bring(player,BotInventory.item(s.value),s.count);
                case "drop" -> {
                    int amount=BotInventory.drop(bot,BotInventory.item(s.value),s.count);
                    dropped+=amount;
                    if (amount!=s.count) throw new IllegalArgumentException("drop-refused");
                }
                case "bridge","pillar" -> {
                    if (!bot.isOnGround()) {
                        if (ticks>40) throw new IllegalArgumentException("no-footing");
                        return false;
                    }
                    if (s.action.equals("bridge")) bridge=new BridgeCrossing(bot,s.value,yaw,s.count);
                    else build=new Pillar(s.count);
                    return false;
                }
                case "mine","place","interact" -> {
                    if (!block(s)) return false;
                }
                case "use" -> {
                    if (!using && !input.tryUseItem(Hand.MAIN_HAND)) throw new IllegalArgumentException("use-refused");
                    using=bot.isUsingItem();
                    if (using && ticks>100) throw new IllegalArgumentException("use-timeout");
                    if (using) return false;
                }
                default -> throw new IllegalArgumentException("unknown-step");
            }
            if (job!=null) {
                startJob();
                return false;
            }
        }
        ticks=0;
        return ++index==steps.size();
    }

    private void startJob() {
        finished=false;
        if (!job.start(bot,reason->{failure=reason;finished=true;})) throw new IllegalArgumentException("unknown-item");
    }

    private void equip(String name) {
        var inventory=bot.getInventory();
        var item=BotInventory.item(name);
        if (bot.getMainHandStack().isOf(item)) return;
        for (int slot=0;slot<inventory.main.size();slot++) {
            if (!inventory.getStack(slot).isOf(item)) continue;
            equipSlot(bot,slot);
            return;
        }
        throw new IllegalArgumentException("not-enough-items");
    }

    static void equipSlot(BotPlayerEntity bot,int slot) {
        if (slot<9) {
            bot.getInputController().selectSlot(slot);
            return;
        }
        if (bot.currentScreenHandler!=bot.playerScreenHandler || !bot.playerScreenHandler.getCursorStack().isEmpty())
            throw new IllegalArgumentException("inventory-busy");
        var inventory=bot.getInventory();
        var held=inventory.getStack(inventory.selectedSlot);
        inventory.setStack(inventory.selectedSlot,inventory.getStack(slot));
        inventory.setStack(slot,held);
        inventory.markDirty();
    }

    private BlockHitResult ray(BlockPos pos) {
        return world.raycast(new RaycastContext(bot.getEyePos(),Vec3d.ofCenter(pos),
                RaycastContext.ShapeType.OUTLINE,RaycastContext.FluidHandling.NONE,bot));
    }

    private boolean block(Step s) {
        var pos=s.pos;
        var input=bot.getInputController();
        if (!world.isChunkLoaded(pos) || !bot.canInteractWithBlockAt(pos,0) || !world.canPlayerModifyAt(bot,pos))
            throw new IllegalArgumentException("block-unreachable");
        var state=world.getBlockState(pos);
        if (s.action.equals("place")) {
            if (!state.isReplaceable() || !(bot.getMainHandStack().getItem() instanceof BlockItem item))
                throw new IllegalArgumentException("cannot-place");
            for (Direction dir:Direction.values()) {
                var support=pos.offset(dir);
                if (!inside(support) || !world.isChunkLoaded(support) || !world.canPlayerModifyAt(bot,support)
                        || !bot.canInteractWithBlockAt(support,0)) continue;
                var hit=ray(support);
                if (hit.getType()!=HitResult.Type.BLOCK || !hit.getBlockPos().equals(support)
                        || !support.offset(hit.getSide()).equals(pos)) continue;
                input.lookAt(hit.getPos());
                var result=bot.interactionManager.interactBlock(bot,world,bot.getMainHandStack(),Hand.MAIN_HAND,hit);
                if (!result.isAccepted() || !world.getBlockState(pos).isOf(item.getBlock()))
                    throw new IllegalArgumentException("placement-refused");
                bot.swingHand(Hand.MAIN_HAND,true);
                placed++;
                return true;
            }
            throw new IllegalArgumentException("no-visible-support");
        }
        var hit=ray(pos);
        if (hit.getType()!=HitResult.Type.BLOCK || !hit.getBlockPos().equals(pos))
            throw new IllegalArgumentException("cannot-aim");
        input.lookAt(hit.getPos());
        if (s.action.equals("interact")) {
            if (!input.tryInteractBlock(hit)) throw new IllegalArgumentException("interaction-refused");
            return true;
        }
        if (state.getHardness(world,pos)<0 || ticks>600
                || bot.isBlockBreakingRestricted(world,pos,bot.interactionManager.getGameMode()))
            throw new IllegalArgumentException("cannot-mine");
        // AltoClef releases controller mining each tick when its own left button is up.
        // Use the vanilla break protocol with a fixed, visible target and vanilla speed.
        bot.swingHand(Hand.MAIN_HAND,true);
        if (mining==null) {
            mining=pos;
            breakProgress=0;
            bot.interactionManager.processBlockBreakingAction(pos,Action.START_DESTROY_BLOCK,hit.getSide(),world.getTopY(),-1);
        } else {
            breakProgress+=state.calcBlockBreakingDelta(bot,world,pos);
            if (breakProgress<1) return false;
            bot.interactionManager.processBlockBreakingAction(pos,Action.STOP_DESTROY_BLOCK,hit.getSide(),world.getTopY(),-1);
        }
        if (world.getBlockState(pos).isOf(state.getBlock())) {
            if (breakProgress>=1) throw new IllegalArgumentException("cannot-mine");
            return false;
        }
        mining=null;
        mined++;
        return true;
    }

    private final class Pillar {
        final BlockPos start=bot.getBlockPos();
        final List<BlockPos> spaces=new ArrayList<>();
        final int before=placed;
        final BlockPos landing;

        Pillar(int height) {
            landing=start.up(height);
            for (int i=0;i<height;i++) {
                var pos=start.up(i);
                checkCell(pos);
                if (!world.getBlockState(pos).isReplaceable()) throw new IllegalArgumentException("path-blocked");
                spaces.add(pos);
            }
            checkCell(landing);
            BridgeCrossing.materials(bot,height).check();
            if (!bot.getTungstenContext().startPillar(landing.getY())) throw new IllegalArgumentException("pillar-refused");
        }

        void checkCell(BlockPos pos) {
            if (!inside(pos) || !inside(pos.up(2)) || !world.isChunkLoaded(pos) || !world.canPlayerModifyAt(bot,pos))
                throw new IllegalArgumentException("block-unreachable");
            for (int i=1;i<=2;i++) {
                var above=pos.up(i);
                if (!world.getBlockState(above).getCollisionShape(world,above).isEmpty())
                    throw new IllegalArgumentException("path-blocked");
            }
        }

        boolean solid(BlockPos pos) {
            return world.isChunkLoaded(pos) && world.getBlockState(pos).isSideSolidFullSquare(world,pos,Direction.UP);
        }

        boolean active() { return bot.getTungstenContext().pillarState().active; }

        boolean owns() {
            var ctx=bot.getTungstenContext();
            return ctx.getAltoClefTask()==null && ctx.pillarState().targetY==landing.getY();
        }

        boolean check() {
            placed=before+(int)spaces.stream().filter(this::solid).count();
            if (active()) return false;
            if (placed-before!=spaces.size() || !bot.isOnGround()
                    || !bot.getBlockPos().equals(landing) || !solid(landing.down()))
                throw new IllegalArgumentException("pillar-incomplete");
            return true;
        }
    }
}
