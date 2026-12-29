package dev.rinko;

import dev.byakushiki.bot.BotPlayerEntity;
import kaptainwutax.tungsten.path.PlaceRules;
import kaptainwutax.tungsten.path.RouteHazards;
import net.minecraft.block.Blocks;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.List;

/** A surveyed crossing. Positions are floor blocks. Every step has a face-connected predecessor. */
final class BridgeRoute {
    record Tile(BlockPos floor, List<BlockPos> fill) {}
    private final BotPlayerEntity bot;
    private final ServerWorld world;
    private final BlockPos start;
    private final int range;

    BridgeRoute(BotPlayerEntity bot,int range) {
        this.bot=bot;
        this.world=bot.getServerWorld();
        this.start=bot.getBlockPos().down();
        this.range=range;
    }

    // Traverse grid boundaries in the order a horizontal ray intersects them.
    // A corner needs two steps, otherwise diagonal blocks have no shared face.
    static List<BlockPos> line(BlockPos origin,double yaw,int distance) {
        double angle=Math.toRadians(yaw);
        double dx=-Math.sin(angle), dz=Math.cos(angle);
        int x=0,z=0;
        var path=new ArrayList<BlockPos>();
        while (true) {
            if ((Math.abs(x)+0.5)*Math.abs(dz)<=(Math.abs(z)+0.5)*Math.abs(dx)) x+=dx>0?1:-1;
            else z+=dz>0?1:-1;
            if (x*x+z*z>distance*distance) return path;
            path.add(origin.add(x,0,z));
        }
    }

    List<Tile> find(String heading,float yaw) {
        if (!safeFloor(start)) throw new IllegalArgumentException("no-footing");
        if (!heading.equals("look")) return survey(line(start,Direction.byName(heading).asRotation(),range));
        IllegalArgumentException first=null;
        // The automatic full survey can look for a nearby bank when the
        // original bearing ends in the valley. Keep shorter routes narrow.
        for (int angle:new int[]{0,-5,5,-10,10,-15,15,-20,20,-25,25}) {
            if (range<64 && Math.abs(angle)>10) break;
            try {
                return survey(line(start,yaw+angle,range));
            } catch (IllegalArgumentException error) {
                if (first==null) first=error;
            }
        }
        throw first;
    }

    private List<Tile> survey(List<BlockPos> path) {
        var route=new ArrayList<Tile>();
        BlockPos last=start;
        int gap=0;
        // On a sloping approach, walk down existing steps before spending blocks.
        for (;gap<path.size();gap++) {
            var p=path.get(gap).withY(last.getY());
            if (!safeFloor(p)) {
                if (!open(p) || !safeFloor(p.down()) || !approachesDrop(path,gap,p)) break;
                p=p.down();
            }
            append(route,last,p,List.of());
            last=p;
        }
        if (gap==path.size()) throw new IllegalArgumentException("no-gap");
        int level=last.getY();
        int lower=-1;
        for (int i=gap;i<path.size();i++) {
            BlockPos floor=path.get(i).withY(level);
            if (!available(floor)) break;
            if (!open(floor)) {
                if (i==gap) throw new IllegalArgumentException("path-blocked");
                int rise=0;
                while (rise<=Math.min(8,i-gap+1) && safeFloor(floor.up(rise+1))) rise++;
                if (rise>Math.min(8,i-gap+1) || !safeFloor(floor.up(rise)))
                    throw new IllegalArgumentException("path-blocked");
                // Each ascending step can be placed against the previous side,
                // then topped from above before the bot jumps onto it.
                for (int j=gap;j<i;j++) {
                    var side=path.get(j).withY(last.getY());
                    var top=side.withY(Math.max(level,level+rise-(i-j)));
                    append(route,last,top,top.equals(side)?List.of(side):List.of(side,top));
                    last=top;
                }
                append(route,last,floor.up(rise),List.of());
                return route;
            }
            if (i>gap && lower<0 && depth(floor)>0 && depth(path.get(i-1).withY(level))<0) lower=i;
            // Prefer a level exit just beyond the lip over building stairs.
            if (lower>=0 && i-lower>=2) break;
        }
        if (lower<0) throw new IllegalArgumentException("no-landing");
        for (int j=gap;j<lower;j++) {
            var floor=path.get(j).withY(level);
            append(route,last,floor,List.of(floor));
            last=floor;
        }
        // Build the descent from existing ground upwards. Never try to click
        // the hidden underside of a floating block or jump down into space.
        for (int j=lower;j<path.size() && j<lower+3;j++) {
            var floor=path.get(j).withY(last.getY());
            int drop=depth(floor);
            if (drop<1) throw new IllegalArgumentException("no-landing");
            var fill=new ArrayList<BlockPos>();
            for (int d=drop-1;d>=1;d--) fill.add(floor.down(d));
            append(route,last,floor.down(),List.copyOf(fill));
            if (fill.isEmpty()) return route;
            last=floor.down();
        }
        throw new IllegalArgumentException("no-landing");
    }

    private boolean approachesDrop(List<BlockPos> path,int index,BlockPos p) {
        int y=p.getY()-1;
        for (int j=index+1;j<path.size() && j<=index+6;j++) {
            var floor=path.get(j).withY(y);
            if (!open(floor.up())) return false;
            if (safeFloor(floor)) continue;
            if (!open(floor)) return false;
            if (!safeFloor(floor.down())) return true;
            y--;
        }
        return false;
    }

    private int depth(BlockPos pos) {
        for (int d=1;d<=3;d++) {
            var p=pos.down(d);
            if (safeFloor(p)) return d;
            if (!open(p)) break;
        }
        return -1;
    }

    private void append(List<Tile> route,BlockPos previous,BlockPos floor,List<BlockPos> fill) {
        if (fill.isEmpty() && !safeFloor(floor)) throw new IllegalArgumentException("no-landing");
        for (var pos:fill) {
            if (!open(pos) || !world.canPlayerModifyAt(bot,pos) || !PlaceRules.canPlace(world,pos))
                throw new IllegalArgumentException("path-blocked");
        }
        checkClearance(previous,floor);
        route.add(new Tile(floor,fill));
    }

    void checkClearance(BlockPos previous,BlockPos floor) {
        boolean jump=floor.getY()>previous.getY();
        int head=Math.max(previous.getY(),floor.getY())+(jump?3:2);
        for (var base:List.of(previous,floor))
            for (int y=base.getY()+1;y<=head;y++)
                if (!open(base.withY(y))) throw new IllegalArgumentException("path-blocked");
    }

    boolean available(BlockPos pos) {
        return !world.isOutOfHeightLimit(pos) && world.getWorldBorder().contains(pos) && world.isChunkLoaded(pos);
    }

    boolean safeFloor(BlockPos p) {
        if (!available(p)) return false;
        var state=world.getBlockState(p);
        return !state.isIn(net.minecraft.registry.tag.BlockTags.LEAVES)
                && !RouteHazards.hazard(state) && state.getFluidState().isEmpty()
                && !state.isOf(Blocks.CAMPFIRE) && !state.isOf(Blocks.SOUL_CAMPFIRE)
                && state.isSideSolidFullSquare(world,p,Direction.UP);
    }

    private boolean open(BlockPos p) {
        if (!available(p)) return false;
        var state=world.getBlockState(p);
        return !RouteHazards.hazard(state) && state.getFluidState().isEmpty() && !RouteHazards.blocksBody(state,world,p);
    }
}
