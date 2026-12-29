package dev.rinko;

import com.google.gson.JsonObject;
import com.google.gson.Gson;
import dev.byakushiki.api.BotJob;
import dev.byakushiki.api.BotCompanion;
import dev.byakushiki.api.BotInteractions;
import net.minecraft.util.Arm;
import dev.byakushiki.bot.BotManager;
import dev.byakushiki.bot.CompanionMode;
import net.minecraft.world.event.GameEvent;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.block.Block;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.block.enums.BlockHalf;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.Direction;
import net.minecraft.item.ItemStack;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Items;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.UUID;

public class PickupGameTest implements FabricGameTest {
    private static String uniqueName() {
        return "Test" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static void floor(TestContext test) {
        for (int x = 0; x < 8; x++)
            for (int z = 0; z < 6; z++) test.setBlockState(x, 0, z, Blocks.STONE);
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "planBridge", tickLimit = 900)
    public void planBridge(TestContext test) {
        floor(test);
        for (int x=2;x<=4;x++) for (int z=0;z<6;z++) test.setBlockState(x,0,z,Blocks.AIR);
        var world=test.getWorld();
        String name=uniqueName();
        var start=test.getAbsolute(new Vec3d(1.5,1,3.5));
        var bot=BotManager.spawnBot(world.getServer(),world,start,-90,0,name).bot();
        var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),uniqueName());
        var data=net.minecraft.server.network.ConnectedClientData.createDefault(profile,false);
        var player=new net.minecraft.server.network.ServerPlayerEntity(world.getServer(),world,profile,data.syncedOptions());
        var connection=new net.minecraft.network.ClientConnection(net.minecraft.network.NetworkSide.SERVERBOUND);
        var channel=new io.netty.channel.embedded.EmbeddedChannel(connection);
        var players=world.getServer().getPlayerManager();
        players.onPlayerConnect(connection,player,data);
        player.refreshPositionAndAngles(start.add(0,0,2),-90,0);
        bot.getInventory().setStack(4,new ItemStack(Items.STICK));
        bot.getInventory().setStack(10,new ItemStack(Items.DIRT,3));
        var tools=new RintawaTools();
        var request=new JsonObject();
        var args=new JsonObject();
        request.addProperty("name","perform_steps");
        request.add("arguments",args);
        args.addProperty("botId",bot.getUuidAsString());
        args.addProperty("player",profile.getName());
        args.addProperty("operationId",UUID.randomUUID().toString());
        test.runAtEveryTick(tools::tick);
        test.runAtTick(6,()->{
            bot.changeGameMode(net.minecraft.world.GameMode.SURVIVAL);
            bot.setYaw(-90);
            bot.setPitch(0);
            test.setBlockState(5,2,3,Blocks.OAK_LOG);
            test.assertTrue(Awareness.visibleLogs(bot).toString().contains("oak_log"),"visible oak missed");
            test.setBlockState(4,2,3,Blocks.STONE);
            test.assertTrue(Awareness.visibleLogs(bot).isEmpty(),"saw oak through stone");
            test.setBlockState(4,2,3,Blocks.AIR);
            test.setBlockState(5,2,3,Blocks.AIR);
            args.addProperty("steps","slot 5; slot 10");
            test.assertTrue(tools.handle(request,true).toString().contains("invalid-step"),"invalid step accepted");
            test.assertTrue(bot.getInventory().selectedSlot==0,"partial mutation");
            args.addProperty("steps","slot 5; equip dirt; bridge look 6; slot 8");
            var reply=tools.handle(request,true);
            test.assertTrue(reply.toString().contains("running"),reply.toString());
            test.assertTrue(tools.handle(request,true).equals(reply),"duplicate operation");
        });
        test.runAtTick(700,()->{
            try {
                test.assertTrue(bot.getInventory().selectedSlot==7 && bot.getInventory().getStack(10).isOf(Items.STICK)
                        && bot.getInventory().count(Items.DIRT)==0,"unexpected inventory "+bot.getPos().subtract(start)+" "+BotJob.status(bot)+" "+tools.results());
                bot.getInventory().setStack(4,new ItemStack(Items.DIRT,3));
                var pos=bot.getBlockPos().north();
                var xyz=pos.getX()+" "+pos.getY()+" "+pos.getZ();
                args.addProperty("steps","equip dirt; place "+xyz+"; mine "+xyz+"; pillar 1");
                args.addProperty("operationId",UUID.randomUUID().toString());
                var result=tools.handle(request,true);
                test.assertTrue(result.toString().contains("running"),result.toString());
            } catch (Throwable error) {
                tools.stopRunning();
                BotManager.despawnBot(name);
                players.remove(player);
                channel.finishAndReleaseAll();
                throw error;
            }
        });
        test.runAtTick(875,()->{
            try {
                for (int x=2;x<=4;x++) test.assertTrue(test.getBlockState(new BlockPos(x,0,3)).isOf(Blocks.DIRT),
                        "Missing bridge at "+x+" delta="+bot.getPos().subtract(start)+" dirt="+bot.getInventory().count(Items.DIRT));
                test.assertTrue(bot.getX()>=start.x+3.5,"didn't cross "+bot.getPos().subtract(start));
                var report=tools.results().toString();
                test.assertTrue(report.contains("completed") && report.contains("placed=3") && report.contains("done=4"),report);
                var second=tools.results().getLast().toString();
                test.assertTrue(second.contains("completed") && second.contains("placed=2") && second.contains("mined=1")
                        && bot.getY()>=start.y+1,second);
            } finally {
                tools.stopRunning();
                BotManager.despawnBot(name);
                players.remove(player);
                channel.finishAndReleaseAll();
            }
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "uphill", tickLimit = 600)
    public void uphillBridge(TestContext test) { crossing(test,2,false,4); }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "downhill", tickLimit = 600)
    public void downhillBridge(TestContext test) { crossing(test,-3,false,6); }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "terrain", tickLimit = 600)
    public void diagonalBridge(TestContext test) { crossing(test,0,true,5); }

    private void crossing(TestContext test,int rise,boolean corner,int cost) {
        for (int x=0;x<8;x++) for (int z=0;z<8;z++) {
            boolean near=corner?x<=1 && z<=1:x<=1;
            boolean far=corner?x>=4 && z>=4:x>=5;
            for (int y=0;y<=10;y++) test.setBlockState(x,y,z,
                    near && y<=4 || far && y<=4+rise?Blocks.STONE:Blocks.AIR);
        }
        var world=test.getWorld();
        String name=uniqueName();
        float yaw=corner?-45:-90;
        var start=test.getAbsolute(new Vec3d(1.5,5,corner?1.5:3.5));
        var bot=BotManager.spawnBot(world.getServer(),world,start,yaw,0,name).bot();
        var finish=test.getAbsolutePos(new BlockPos(corner?4:rise<0?7:5,5+rise,corner?4:3));
        var ref=new java.util.concurrent.atomic.AtomicReference<BotPlan>();
        test.runAtEveryTick(()->{
            if (test.getTick()<6) return;
            try {
                if (ref.get()==null) {
                    bot.changeGameMode(net.minecraft.world.GameMode.SURVIVAL);
                    bot.setYaw(yaw);
                    bot.getInventory().setStack(0,new ItemStack(Items.DIRT,cost-1));
                    // A short search or insufficient supplies must leave both terrain and inventory intact.
                    for (String failure:java.util.List.of("no-landing","not-enough-items")) {
                        try {
                            new BridgeCrossing(bot,"look",yaw,failure.equals("no-landing")?3:7).tick();
                            throw new AssertionError("expected "+failure);
                        } catch (IllegalArgumentException ex) {
                            test.assertTrue(failure.equals(ex.getMessage()),"expected "+failure+", got "+ex);
                        }
                    }
                    test.assertTrue(bot.getInventory().count(Items.DIRT)==cost-1,"preflight spent blocks");
                    bot.getInventory().setStack(0,new ItemStack(Items.DIRT,cost));
                    bot.getInventory().setStack(1,new ItemStack(Items.DIAMOND_BLOCK,2));
                    ref.set(new BotPlan(bot,bot,"bridge look 7; slot 4"));
                }
                if (!ref.get().tick()) {
                    test.assertTrue(test.getTick()<580,"taking too long");
                    return;
                }
                test.assertTrue(bot.getBlockPos().equals(finish) && bot.isOnGround(),"missed landing "+finish);
                test.assertTrue(ref.get().progress().placed()==cost && bot.getInventory().count(Items.DIRT)==0
                        && bot.getInventory().count(Items.DIAMOND_BLOCK)==2,"incorrect material count");
                test.assertTrue(bot.getInventory().selectedSlot==3 && !bot.getInputController().isAnyMovementPressed(),
                        "next step did not resume cleanly");
                BotManager.despawnBot(name);
                test.complete();
            } catch (Throwable e) {
                String detail=" delta="+bot.getPos().subtract(start)+" remaining="+bot.getInventory().count(Items.DIRT)
                        +" yaw="+bot.getYaw()+" pitch="+bot.getPitch()+" tick="+test.getTick();
                if (ref.get()!=null) ref.get().cancel();
                BotManager.despawnBot(name);
                throw new IllegalArgumentException(e+detail,e);
            }
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "ravine", tickLimit = 2400)
    public void slopedRavine(TestContext test) { ravine(test,false); }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "returnRavine", tickLimit = 2400)
    public void returnRavine(TestContext test) { ravine(test,true); }

    private void ravine(TestContext test,boolean returning) {
        // A real approach with three steps down, grass in the way and a rising far bank.
        var world=test.getWorld();
        var start=test.getAbsolute(returning?new Vec3d(5.75,12,5.34):new Vec3d(5.11,12,5.57));
        var origin=BlockPos.ofFloored(start).down();
        var chunks=new java.util.HashSet<net.minecraft.util.math.ChunkPos>();
        for (int x=-36;x<=1;x++) for (int z=-26;z<=1;z++) {
            var chunk=new net.minecraft.util.math.ChunkPos(origin.add(x,0,z));
            if (chunks.add(chunk) && !world.setChunkForced(chunk.x,chunk.z,true)) chunks.remove(chunk);
            for (int y=-7;y<=3;y++) world.setBlockState(origin.add(x,y,z),Blocks.AIR.getDefaultState());
        }
        int[][] terrain=returning?new int[][]{{0,0,0},{-1,-3,0},{-2,-6,0},{-1,-4,-1},
                {-32,-5,-19},{-32,-5,-20},{-33,-5,-20},{-34,-5,-20},
                {-29,-6,-22},{-30,-5,-22},{-31,-4,-22},{-31,-3,-23},{-32,-3,-23},{-32,-3,-24}}
                :new int[][]{{0,0,0},{-1,-1,0},{-1,-2,-1},{-2,-3,-1},{-3,-3,-1},
                {-3,-6,-2},{-31,-6,-19},{-32,-6,-19},{-33,-5,-19},{-33,-3,-20},
                {-34,-6,-16},{-34,-5,-17},{-35,-3,-17}};
        for (var offset:terrain) {
            for (int y=-7;y<=offset[1];y++)
                world.setBlockState(origin.add(offset[0],y,offset[2]),Blocks.GRASS_BLOCK.getDefaultState());
        }
        if (returning) world.setBlockState(origin.add(-34,0,-20),Blocks.OAK_LEAVES.getDefaultState().with(Properties.PERSISTENT,true));
        else world.setBlockState(origin.add(-1,-1,-1),Blocks.SHORT_GRASS.getDefaultState());
        var name=uniqueName();
        float yaw=returning?106.367f:120.617f;
        var bot=BotManager.spawnBot(world.getServer(),world,start,yaw,0,name).bot();
        var task=new java.util.concurrent.atomic.AtomicReference<BotPlan>();
        test.runAtEveryTick(()->{
            if (test.getTick()<6) return;
            boolean done=false;
            try {
                if (task.get()==null) {
                    bot.changeGameMode(net.minecraft.world.GameMode.SURVIVAL);
                    bot.setYaw(yaw);
                    bot.getInventory().setStack(3,new ItemStack(Items.DIRT,returning?45:15));
                    bot.getInventory().setStack(returning?15:4,new ItemStack(Items.COBBLESTONE,returning?20:24));
                    bot.getInventory().setStack(1,new ItemStack(Items.PUMPKIN_PIE,57));
                    bot.getInventory().selectedSlot=returning?1:3;
                    var report=BridgeCrossing.inspect(bot,yaw);
                    if (returning) {
                        test.assertTrue(Integer.valueOf(56).equals(report.get("blocksRequired"))
                                && Integer.valueOf(45).equals(report.get("hotbarBlocks"))
                                && Integer.valueOf(65).equals(report.get("availableBlocks")),report.toString());
                    } else {
                        test.assertTrue(Integer.valueOf(47).equals(report.get("blocksRequired"))
                                && Integer.valueOf(39).equals(report.get("hotbarBlocks"))
                                && Integer.valueOf(8).equals(report.get("missing")),report.toString());
                        bot.getInventory().setStack(4,new ItemStack(Items.COBBLESTONE,32));
                    }
                    var fresh=BridgeCrossing.inspect(bot,yaw);
                    test.assertTrue(fresh.get("missing").equals(0),fresh.toString());
                    task.set(new BotPlan(bot,bot,"bridge look 64"));
                }
                if (!task.get().tick()) {
                    test.assertTrue(test.getTick()<2370,"bridge timed out");
                    return;
                }
                test.assertTrue(bot.isOnGround() && bot.getX()<origin.getX()-31,"did not reach the other side");
                test.assertTrue(task.get().progress().placed()==(returning?56:47) && bot.getInventory().count(Items.DIRT)==0
                                && bot.getInventory().count(Items.COBBLESTONE)==(returning?9:0)
                                && bot.getInventory().count(Items.PUMPKIN_PIE)==57,
                        "material estimate did not match");
                done=true;
                test.complete();
            } catch (Throwable e) {
                done=true;
                throw new IllegalArgumentException(e+" at "+bot.getPos().subtract(start)+" tick="+test.getTick()
                        +" progress="+(task.get()==null?"":task.get().progress()),e);
            } finally {
                if (done) {
                    if (task.get()!=null) task.get().cancel();
                    BotManager.despawnBot(name);
                    for (var chunk:chunks) world.setChunkForced(chunk.x,chunk.z,false);
                }
            }
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "wideBridge", tickLimit = 2100)
    public void wideBridge(TestContext test) {
        // A diagonal span whose bank is just outside the old 32-block example.
        var world=test.getWorld();
        var start=test.getAbsolute(new Vec3d(5.95,5,5.7));
        var origin=BlockPos.ofFloored(start).down();
        var end=origin.add(-21,0,-29);
        var chunks=new java.util.HashSet<net.minecraft.util.math.ChunkPos>();
        for (int x=-17;x<=7;x++) for (int z=-25;z<=7;z++) {
            var chunk=new net.minecraft.util.math.ChunkPos(test.getAbsolutePos(new BlockPos(x,4,z)));
            if (!chunks.contains(chunk) && world.setChunkForced(chunk.x,chunk.z,true)) chunks.add(chunk);
            for (int y=1;y<=7;y++) test.setBlockState(x,y,z,Blocks.AIR);
        }
        world.setBlockState(origin,Blocks.GRASS_BLOCK.getDefaultState());
        world.setBlockState(end,Blocks.GRASS_BLOCK.getDefaultState());
        world.setBlockState(end.east().down(),Blocks.STONE.getDefaultState());
        String name=uniqueName();
        float yaw=144.6f;
        var bot=BotManager.spawnBot(world.getServer(),world,start,yaw,0,name).bot();
        var task=new java.util.concurrent.atomic.AtomicReference<BotPlan>();
        test.runAtEveryTick(()->{
            if (test.getTick()<6) return;
            boolean finished=false;
            try {
                if (task.get()==null) {
                    bot.changeGameMode(net.minecraft.world.GameMode.SURVIVAL);
                    bot.setYaw(yaw);
                    bot.getInventory().setStack(0,new ItemStack(Items.DIRT,15));
                    bot.getInventory().setStack(1,new ItemStack(Items.COBBLESTONE,24));
                    var report=BridgeCrossing.inspect(bot,yaw);
                    test.assertTrue(Integer.valueOf(36).equals(report.get("distance"))
                            && Integer.valueOf(49).equals(report.get("blocksRequired"))
                            && Integer.valueOf(10).equals(report.get("missing")),report.toString());
                    var shortPlan=new BotPlan(bot,bot,"equip dirt; bridge look 64");
                    try {
                        for (int i=0;i<3;i++) shortPlan.tick();
                        throw new AssertionError("stock not checked");
                    } catch (IllegalArgumentException e) {
                        test.assertTrue("not-enough-items".equals(e.getMessage()),"unexpected error "+e);
                        var progress=shortPlan.progress();
                        test.assertTrue(progress.done()==1 && progress.placed()==0
                                && progress.bridgeStock().equals(new BridgeCrossing.Supply(49,39)),progress.toString());
                        shortPlan.cancel();
                    }
                    try {
                        new BridgeCrossing(bot,"look",yaw,32);
                        throw new AssertionError("range exceeded");
                    } catch (IllegalArgumentException e) {
                        test.assertTrue("no-landing".equals(e.getMessage()),"short scan "+e);
                    }
                    bot.getInventory().setStack(1,new ItemStack(Items.COBBLESTONE,34));
                    task.set(new BotPlan(bot,bot,"equip dirt; bridge look 64"));
                }
                if (!task.get().tick()) {
                    test.assertTrue(test.getTick()<2080,"too slow");
                    return;
                }
                test.assertTrue(bot.getBlockPos().equals(end.up()) && bot.isOnGround(),"wrong exit");
                test.assertTrue(task.get().progress().placed()==49 && bot.getInventory().count(Items.DIRT)==0
                        && bot.getInventory().count(Items.COBBLESTONE)==0,"incorrect inventory");
                for (var pos:BridgeRoute.line(origin,yaw,36))
                    test.assertTrue(world.getBlockState(pos).isSideSolidFullSquare(world,pos,Direction.UP),"gap "+pos);
                finished=true;
                test.complete();
            } catch (Throwable error) {
                finished=true;
                throw new IllegalArgumentException(error+" delta="+bot.getPos().subtract(start)+" tick="+test.getTick()
                        +" progress="+(task.get()==null?"":task.get().progress()),error);
            } finally {
                if (finished) {
                    if (task.get()!=null) task.get().cancel();
                    BotManager.despawnBot(name);
                    for (var chunk:chunks) world.setChunkForced(chunk.x,chunk.z,false);
                }
            }
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "sessionJobs", tickLimit = 60)
    public void sessionJobs(TestContext test) {
        floor(test);
        var world=test.getWorld();
        var server=world.getServer();
        var start=test.getAbsolute(new Vec3d(3.5,1,3.5));
        String name=uniqueName(), leader=uniqueName();
        var bot=BotManager.spawnBot(server,world,start,0,0,name).bot();
        // Vanilla's test-mock-player contains hyphens, which are invalid in bridge player names.
        var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),leader);
        var data=net.minecraft.server.network.ConnectedClientData.createDefault(profile,false);
        var player=new net.minecraft.server.network.ServerPlayerEntity(server,world,profile,data.syncedOptions());
        var connection=new net.minecraft.network.ClientConnection(net.minecraft.network.NetworkSide.SERVERBOUND);
        var channel=new io.netty.channel.embedded.EmbeddedChannel(connection);
        server.getPlayerManager().onPlayerConnect(connection,player,data);
        player.refreshPositionAndAngles(start.add(2,0,0),0,0);
        test.runAtTick(5,()->{
            var box=new ChatMailbox();
            var route=new ChatMailbox.Route(UUID.randomUUID(),UUID.randomUUID(),bot.getUuid(),"Rin");
            var follow=new JsonObject();
            follow.addProperty("name","follow_player");
            var args=new JsonObject();
            args.addProperty("player",leader);
            args.addProperty("botId",bot.getUuid().toString());
            follow.add("arguments",args);
            var close=new JsonObject();
            close.addProperty("closeSession",true);
            try {
                box.open(route,UUID.randomUUID(),0);
                for (String mode:new String[]{"follow","side"}) {
                    args.addProperty("operationId",UUID.randomUUID().toString());
                    args.addProperty("mode",mode);
                    var response=box.toolRequest(follow,true,leader,1);
                    test.assertTrue(response.toString().contains("running"),response.toString());
                }
                box.close(); // No status call has reached the game.
                test.assertTrue(!BotJob.busy(bot),"unreported follow survived chat stop");
                var result=new Gson().toJsonTree(box.toolRequest(close,true,leader,2)).getAsJsonObject();
                var jobs=result.getAsJsonArray("operations");
                test.assertTrue(jobs.size()==2 && jobs.asList().stream().allMatch(job ->
                        job.getAsJsonObject().get("state").getAsString().equals("cancelled")),result.toString());
                test.assertTrue(box.toolRequest(follow,true,leader,3).toString().contains("stale-session"),"late action");
                box.open(route,UUID.randomUUID(),4);
                args.addProperty("operationId",UUID.randomUUID().toString());
                test.assertTrue(box.toolRequest(follow,true,leader,5).toString().contains("running"),"restart failed");
                bot.getTungstenContext().stopAllTasks();
                var independent=BotJob.follow(leader);
                test.assertTrue(independent.start(bot,ignored->{}),"independent task");
                args.addProperty("operationId",UUID.randomUUID().toString());
                var busy=box.toolRequest(follow,true,leader,5);
                test.assertTrue(busy.toString().contains("bot-busy") && independent.active(),
                        "new order affected another controller's task: "+busy);
                box.toolRequest(close,true,leader,6);
                box.close();
                test.assertTrue(independent.active(),"stop cancelled a replacement task");
                independent.cancel();
                var action=new JsonObject();
                action.addProperty("name","perform_steps");
                var params=new JsonObject();
                params.addProperty("botId",bot.getUuidAsString());
                params.addProperty("player",leader);
                params.addProperty("operationId",UUID.randomUUID().toString());
                params.addProperty("steps","slot 3; equip dirt; slot 9");
                action.add("arguments",params);
                var plans=new RintawaTools();
                plans.handle(action,true);
                for (int i=0;i<4;i++) plans.tick();
                var partial=plans.results().toString();
                test.assertTrue(partial.contains("not-enough-items") && partial.contains("done=1")
                        && bot.getInventory().selectedSlot==2,partial);
                params.addProperty("steps","slot 7; slot 9");
                params.addProperty("operationId",UUID.randomUUID().toString());
                plans.handle(action,true);
                plans.tick();
                plans.stopRunning();
                plans.tick();
                test.assertTrue(bot.getInventory().selectedSlot==6 && plans.results().toString().contains("cancelled"),
                        plans.results().toString());
                params.addProperty("operationId",UUID.randomUUID().toString());
                params.addProperty("steps","collect dirt 2; slot 1");
                bot.getInventory().setStack(2,new ItemStack(Items.DIRT,2));
                var collect=plans.handle(action,true);
                test.assertTrue(collect.toString().contains("running"),collect.toString());
                plans.tick();
                plans.stopRunning();
                test.assertTrue(!BotJob.busy(bot),"orphan collect job");
                box.open(route,UUID.randomUUID(),7);
                var dig=new JsonObject();
                dig.addProperty("name","collect_item");
                var mining=new JsonObject();
                mining.addProperty("item","minecraft:dirt");
                mining.addProperty("count",10);
                mining.addProperty("operationId",UUID.randomUUID().toString());
                mining.addProperty("botId",bot.getUuidAsString());
                dig.add("arguments",mining);
                var started=box.toolRequest(dig,true,leader,7);
                test.assertTrue(started.toString().contains("running"),started.toString());
                var query=new JsonObject();
                query.addProperty("name","get_bot_state");
                var read=new JsonObject();
                read.addProperty("botId",bot.getUuidAsString());
                query.add("arguments",read);
                var state=new Gson().toJsonTree(box.toolRequest(query,true,leader,7))
                        .getAsJsonObject().getAsJsonObject("result").getAsJsonObject("activeTask");
                test.assertTrue(state.get("tool").getAsString().equals("collect_item")
                        && state.getAsJsonObject("resource").get("target").getAsInt()==10 && BotJob.busy(bot),
                        "inspection must preserve mining");
                args.addProperty("operationId",UUID.randomUUID().toString());
                test.assertTrue(box.toolRequest(follow,true,leader,8).toString().contains("running"),"restart after close");
                var duplicate=box.toolRequest(dig,true,leader,8);
                test.assertTrue(duplicate.toString().contains("cancelled") && BotJob.status(bot).contains("Following player"),
                        "follow must replace mining, and stale requests must not displace follow: "+duplicate);
                box.tick(ChatMailbox.LEASE+7);
                test.assertTrue(!BotJob.busy(bot),"expired session kept running");
            } finally {
                box.close();
                BotManager.despawnBot(name);
                server.getPlayerManager().remove(player);
                channel.finishAndReleaseAll();
            }
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "noticeBehind", tickLimit = 60)
    public void noticeBehind(TestContext test) {
        floor(test);
        var world=test.getWorld();
        String name=uniqueName();
        var start=test.getAbsolute(new Vec3d(3.5,1,4.5));
        var bot=BotManager.spawnBot(world.getServer(),world,start,0,0,name).bot();
        int[] previous={0};
        test.runAtTick(8,()->{
            previous[0]=bot.attention().focusSerial();
            world.emitGameEvent(null,GameEvent.BLOCK_OPEN,bot.getPos().add(1,1,-3));
        });
        test.runAtTick(10,()->{
            test.assertTrue(bot.attention().focusSerial()!=previous[0],"sound did not change focus");
            test.assertTrue(Math.abs(bot.attention().gazeX())>.8 && Math.abs(bot.getYaw())<20,
                    "eyes should lead the head");
        });
        test.runAtTick(33,()->{
            boolean turned=Math.abs(net.minecraft.util.math.MathHelper.wrapDegrees(bot.getYaw()+161.565f))<5;
            boolean still=bot.getPos().distanceTo(start)<.12;
            BotManager.despawnBot(name);
            test.assertTrue(turned && still,"unexpected yaw or displacement after sound");
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "handContact", tickLimit = 90)
    public void handContact(TestContext test) {
        floor(test);
        var world = test.getWorld();
        String name = uniqueName(), leader = uniqueName();
        var start = test.getAbsolute(new Vec3d(3.5, 1, 3.5));
        var player = BotManager.spawnBot(world.getServer(), world, start, 0, 0, leader).bot();
        var bot = BotManager.spawnBot(world.getServer(), world, start.add(-2.5,0,0), 0, 0, name).bot();
        var companion = bot.companion();
        var job = BotJob.follow(leader);
        var contact = new BotCompanion.Grip[1];
        test.runAtTick(4, () -> {
            test.assertTrue(companion.startHoldingHands(player, Arm.RIGHT)==null, "contact without follow");
            job.start(bot, ignored -> {});
        });
        test.runAtTick(6, () -> {
            test.assertTrue(companion.mode()==CompanionMode.FOLLOW && companion.isFollowing(player), "wrong leader");
            var first = companion.startHoldingHands(player, Arm.RIGHT);
            test.assertTrue(first!=null, "could not start contact");
            contact[0] = companion.startHoldingHands(player, Arm.RIGHT);
            first.close();
            test.assertTrue(companion.isHoldingHands(player), "old release cancelled new contact");
        });
        test.runAtTick(43, () -> {
            test.assertTrue(contact[0].active() && bot.distanceTo(player)<1.25, "failed to approach "+bot.distanceTo(player));
            contact[0].close();
            test.assertTrue(!companion.isHoldingHands(player) && job.active(), "release stopped follow");
            var next = companion.startHoldingHands(player, Arm.RIGHT);
            test.assertTrue(next!=null, "failed to resume contact");
            job.cancel();
            test.assertTrue(!next.active(), "cancel left stale contact");
            player.setStackInHand(net.minecraft.util.Hand.MAIN_HAND, new ItemStack(Items.APPLE, 2));
            var gift = new ItemStack(Items.APPLE);
            test.assertTrue(BotInteractions.receiveGift(bot, player, gift, BotInteractions.GiftCost.ALWAYS)
                    == BotInteractions.GiftResult.ACCEPTED, "gift rejected");
            test.assertTrue(player.getMainHandStack().getCount()==1 && bot.getInventory().count(Items.APPLE)==1,
                    "gift did not transfer exactly one item");
            BotManager.despawnBot(name);
            BotManager.despawnBot(leader);
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "contactLimits", tickLimit = 40)
    public void contactLimits(TestContext test) {
        floor(test);
        var world = test.getWorld();
        String name = uniqueName(), leader = uniqueName();
        var start = test.getAbsolute(new Vec3d(1.5, 1, 2.5));
        var player = BotManager.spawnBot(world.getServer(), world, start, 0, 0, leader).bot();
        var bot = BotManager.spawnBot(world.getServer(), world, start.add(1,0,0), 0, 0, name).bot();
        var job = BotJob.accompany(leader, CompanionMode.SIDE);
        var contact = new BotCompanion.Grip[1];
        test.runAtTick(4, () -> {
            player.setStackInHand(net.minecraft.util.Hand.MAIN_HAND, new ItemStack(Items.APPLE, 2));
            for (int i=0; i<bot.getInventory().main.size(); i++)
                bot.getInventory().setStack(i, new ItemStack(Items.STONE, 64));
            var gift = new ItemStack(Items.APPLE);
            test.assertTrue(BotInteractions.receiveGift(bot, player, gift, BotInteractions.GiftCost.ALWAYS)
                    == BotInteractions.GiftResult.FULL, "full inventory accepted gift");
            test.assertTrue(player.getMainHandStack().getCount()==2, "lost rejected gift");
            bot.getInventory().clear();
            player.getAbilities().creativeMode = true;
            test.assertTrue(BotInteractions.receiveGift(bot, player, gift, BotInteractions.GiftCost.EXCEPT_CREATIVE)
                    == BotInteractions.GiftResult.ACCEPTED, "creative gift rejected");
            test.assertTrue(player.getMainHandStack().getCount()==2 && bot.getInventory().count(Items.APPLE)==1,
                    "wrong creative gift cost");
            job.start(bot, ignored -> {});
        });
        test.runAtTick(6, () -> {
            contact[0] = bot.companion().startHoldingHands(player, Arm.LEFT);
            test.assertTrue(contact[0]!=null, "side mode rejected contact");
            player.refreshPositionAndAngles(start.x+6, start.y, start.z, 0, 0);
        });
        test.runAtTick(9, () -> {
            boolean released = !contact[0].active() && job.active();
            job.cancel();
            BotManager.despawnBot(name);
            BotManager.despawnBot(leader);
            test.assertTrue(released, "distance should only release hands");
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "formation", tickLimit = 200)
    public void formation(TestContext test) {
        floor(test);
        var world = test.getWorld();
        String name = uniqueName(), leader = uniqueName();
        var start = test.getAbsolute(new Vec3d(3.5, 1, 4.5));
        var target = BotManager.spawnBot(world.getServer(), world, start, 0, 0, leader).bot();
        var bot = BotManager.spawnBot(world.getServer(), world, start.add(1,0,-3), 0, 0, name).bot();
        var side = BotJob.accompany(leader, CompanionMode.SIDE);
        var companion = BotJob.accompany(leader, CompanionMode.COMPANION);
        var wait = BotJob.accompany("", CompanionMode.WAIT);
        var held = new Vec3d[1];
        test.runAtTick(5, () -> side.start(bot, ignored -> {}));
        test.runAtTick(55, () -> {
            var gap = bot.getPos().subtract(start);
            test.assertTrue(side.active() && gap.x > 1.15 && Math.abs(gap.z) < 0.65, "side " + gap);
            side.cancel();
            companion.start(bot, ignored -> {});
        });
        test.runAtTick(95, () -> {
            var gap = bot.getPos().subtract(start);
            test.assertTrue(companion.active() && gap.x > 1.1 && gap.z < -0.65, "companion " + gap);
            companion.cancel();
            wait.start(bot, ignored -> {});
            held[0] = bot.getPos();
        });
        test.runAtTick(105, () -> world.emitGameEvent(null, GameEvent.EXPLODE, bot.getPos().add(4,1,0)));
        test.runAtTick(128, () -> {
            boolean watching = bot.attention().engaged() && Math.abs(bot.getYaw()+90) < 8;
            boolean still = bot.getPos().distanceTo(held[0]) < 0.12 && target.getPos().distanceTo(start) < 0.05;
            wait.cancel();
            BotManager.despawnBot(name);
            BotManager.despawnBot(leader);
            test.assertTrue(still && watching, "wait yaw=" + bot.getYaw() + " drift=" + bot.getPos().distanceTo(held[0]));
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "keepPace", tickLimit = 160)
    public void keepPace(TestContext test) {
        // The default empty structure ends at x=7. Clear its barrier across the extended lane.
        for (int x = 0; x < 20; x++)
            for (int z = 0; z < 7; z++) {
                test.setBlockState(x,0,z,Blocks.STONE);
                for (int y = 1; y <= 3; y++) test.setBlockState(x,y,z,Blocks.AIR);
            }
        var world = test.getWorld();
        String name = uniqueName(), leader = uniqueName();
        var start = test.getAbsolute(new Vec3d(2.5,1,3.5));
        // GameTest only ticks entities in the template chunks. The sprint lane extends past them.
        var forced = new java.util.HashSet<net.minecraft.util.math.ChunkPos>();
        for (int x : new int[]{0, 10, 19}) for (int z : new int[]{0, 6}) {
            var chunk = new net.minecraft.util.math.ChunkPos(test.getAbsolutePos(new BlockPos(x, 1, z)));
            if (world.setChunkForced(chunk.x,chunk.z,true)) forced.add(chunk);
        }
        var target = BotManager.spawnBot(world.getServer(),world,start,-90,0,leader).bot();
        var bot = BotManager.spawnBot(world.getServer(),world,start.add(0,0,1.8),-90,0,name).bot();
        var job = BotJob.accompany(leader,CompanionMode.SIDE);
        test.runAtTick(4, () -> job.start(bot, ignored -> {}));
        test.runAtEveryTick(() -> {
            long tick = test.getTick();
            if (tick >= 12 && tick < 66) {
                target.getInputController().setForward(true);
                target.getInputController().setSprint(tick >= 47);
                if (tick % 6 == 0) System.out.println("Pace tick=" + tick + " leader=" + target.getPos().subtract(start)
                        + " bot=" + bot.getPos().subtract(start) + " sprint=" + target.isSprinting() + " yaw=" + target.getYaw());
            }
        });
        var lag = new double[1];
        test.runAtTick(66, () -> {
            lag[0] = target.getX() - bot.getX();
            target.getInputController().clearMovement();
        });
        test.runAtTick(105, () -> {
            var gap = bot.getPos().subtract(target.getPos());
            double travel = target.getX() - start.x;
            job.cancel();
            BotManager.despawnBot(name);
            BotManager.despawnBot(leader);
            for (var chunk : forced) world.setChunkForced(chunk.x,chunk.z,false);
            System.out.println("Side walk: distance=" + travel + " lag=" + lag[0] + " stopped gap=" + gap);
            test.assertTrue(travel > 10 && Math.abs(lag[0]) < 1.8 && Math.abs(gap.x) < 0.75
                    && gap.z > 1.25 && gap.z < 2.25, "travel " + travel + " lag " + lag[0] + " gap " + gap);
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "wander", tickLimit = 235)
    public void wander(TestContext test) {
        floor(test);
        var world = test.getWorld();
        String name = uniqueName();
        var start = test.getAbsolute(new Vec3d(3.5,1,2.5));
        var bot = BotManager.spawnBot(world.getServer(), world, start, 0, 0, name).bot();
        var job = BotJob.accompany("", CompanionMode.WANDER);
        var max = new double[1];
        test.runAtTick(5, () -> job.start(bot, ignored -> {}));
        test.runAtEveryTick(() -> max[0] = Math.max(max[0], bot.getPos().distanceTo(start)));
        test.runAtTick(190, () -> {
            job.cancel();
            BotManager.despawnBot(name);
            test.assertTrue(max[0] > 0.8 && max[0] < 4.1 && bot.getY() == start.y, "wander max=" + max[0]);
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "offsetRoom", tickLimit = 200)
    public void offsetRoomDoor(TestContext test) {
        roomDoor(test, new Vec3d(1.5,1,1.5), new Vec3d(6,1,1.5), CompanionMode.COMPANION, false);
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "openRoom", tickLimit = 200)
    public void openRoomDoor(TestContext test) {
        roomDoor(test, new Vec3d(1.5,1,5.3), new Vec3d(5.8,1,2.4), CompanionMode.SIDE, true);
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "nearRoom", tickLimit = 200)
    public void nearRoomDoor(TestContext test) {
        roomDoor(test, new Vec3d(2.68,1,3.55), new Vec3d(5,1,3.5), CompanionMode.FOLLOW, false);
    }

    private void roomDoor(TestContext test, Vec3d from, Vec3d to, CompanionMode mode, boolean open) {
        floor(test);
        var world = test.getWorld();
        for (int z=0;z<8;z++) for (int y=1;y<=3;y++)
            if (z!=3 || y==3) test.setBlockState(3,y,z,Blocks.STONE);
        var door = test.getAbsolutePos(new BlockPos(3,1,3));
        var state = Blocks.SPRUCE_DOOR.getDefaultState().with(Properties.HORIZONTAL_FACING, Direction.WEST)
                .with(Properties.OPEN,open).with(Properties.DOOR_HINGE, net.minecraft.block.enums.DoorHinge.RIGHT);
        world.setBlockState(door,state,Block.FORCE_STATE | Block.NOTIFY_LISTENERS);
        world.setBlockState(door.up(),state.with(Properties.DOUBLE_BLOCK_HALF,DoubleBlockHalf.UPPER));
        String name = uniqueName(), leader = uniqueName();
        var bot = BotManager.spawnBot(world.getServer(),world,test.getAbsolute(from),-90,0,name).bot();
        var player = BotManager.spawnBot(world.getServer(),world,test.getAbsolute(to),-90,0,leader).bot();
        var job = BotJob.accompany(leader,mode);
        test.runAtTick(4, () -> job.start(bot, ignored -> {}));
        test.runAtTick(175, () -> {
            String detail = mode + " " + bot.getPos().subtract(Vec3d.ofBottomCenter(door)) + " " + BotJob.status(bot);
            job.cancel();
            BotManager.despawnBot(name);
            BotManager.despawnBot(leader);
            test.assertTrue(bot.getX() >= door.getX()+1.29, "stranded at " + detail);
            test.assertTrue(player.getPos().distanceTo(test.getAbsolute(to)) < 0.1, "pushed player " + detail);
            test.assertTrue(world.getBlockState(door).isOf(Blocks.SPRUCE_DOOR), "broke door " + detail);
            if (mode != CompanionMode.FOLLOW) test.assertTrue(world.getBlockState(door).get(Properties.OPEN)==open,"changed door " + detail);
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "closeBehind", tickLimit = 245)
    public void closeBehind(TestContext test) {
        floor(test);
        var world = test.getWorld();
        for (int x = 0; x < 8; x++)
            for (int y = 1; y <= 3; y++)
                for (int z : new int[]{1,3}) test.setBlockState(x,y,z,Blocks.STONE);
        var door = test.getAbsolutePos(new BlockPos(2,1,2));
        var state = Blocks.OAK_DOOR.getDefaultState().with(Properties.HORIZONTAL_FACING, Direction.EAST);
        world.setBlockState(door, state, Block.FORCE_STATE | Block.NOTIFY_LISTENERS);
        world.setBlockState(door.up(), state.with(Properties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
        var gate = Blocks.OAK_FENCE_GATE.getDefaultState().with(Properties.HORIZONTAL_FACING, Direction.EAST);
        world.setBlockState(door.east(),gate);
        world.setBlockState(door.east(2),gate.with(Properties.OPEN,true));
        String name = uniqueName(), leader = uniqueName();
        var start = test.getAbsolute(new Vec3d(1.5,1,2.5));
        var bot = BotManager.spawnBot(world.getServer(),world,start,-90,0,name).bot();
        BotManager.spawnBot(world.getServer(),world,start.add(6,0,0),-90,0,leader);
        var job = BotJob.accompany(leader, CompanionMode.COMPANION);
        test.runAtTick(4, () -> job.start(bot, ignored -> {}));
        test.runAtTick(200, () -> {
            job.cancel();
            BotManager.despawnBot(name);
            BotManager.despawnBot(leader);
            test.assertTrue(bot.getX()-start.x > 3, "did not cross " + bot.getPos().subtract(start));
            test.assertTrue(!world.getBlockState(door).get(Properties.OPEN), "door left open");
            test.assertTrue(!world.getBlockState(door.east()).get(Properties.OPEN), "gate left open");
            test.assertTrue(world.getBlockState(door.east(2)).get(Properties.OPEN), "pre-opened gate closed");
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "discard")
    public void discard(TestContext test) {
        floor(test);
        var world = test.getWorld();
        String name = uniqueName();
        var bot = BotManager.spawnBot(world.getServer(), world, test.getAbsolute(new Vec3d(2.5, 1, 2.5)), -90, 0, name).bot();
        test.runAtTick(10, () -> {
            var inventory = bot.getInventory();
            inventory.selectedSlot = 3;
            inventory.setStack(3, new ItemStack(Items.DIRT, 5));
            inventory.setStack(12, new ItemStack(Items.DIRT, 8));
            var tools = new RintawaTools();
            for (int slot : new int[]{-1, 12}) {
                var args = new JsonObject();
                args.addProperty("botId", bot.getUuid().toString());
                args.addProperty("operationId", UUID.randomUUID().toString());
                args.addProperty("item", "minecraft:stone");
                args.addProperty("count", 1);
                var request = new JsonObject();
                request.addProperty("name", "drop_item");
                request.add("arguments", args);
                test.assertTrue(tools.handle(request, true).toString().contains("not-enough-items"), "Wrong item accepted");
                args.addProperty("item", "minecraft:dirt");
                var response = tools.handle(request, true);
                tools.handle(request, true);
                int index = slot == -1 ? 3 : slot;
                test.assertTrue(inventory.getStack(index).getCount() == (slot == -1 ? 4 : 7), response.toString());
                args.addProperty("operationId", UUID.randomUUID().toString());
                args.addProperty("count", 0);
                response = tools.handle(request, true);
                test.assertTrue(inventory.getStack(index).isEmpty() && inventory.selectedSlot == 3, response.toString());
            }
            int dropped = world.getEntitiesByClass(ItemEntity.class, bot.getBoundingBox().expand(5),
                    it -> it.getStack().isOf(Items.DIRT)).stream().mapToInt(it -> it.getStack().getCount()).sum();
            test.assertTrue(dropped == 13, "Ground count " + dropped);
            BotManager.despawnBot(name);
            test.complete();
        });
    }

    private static void pool(TestContext test) {
        floor(test);
        for (int x = 0; x < 8; x++)
            for (int z = 0; z < 6; z++)
                for (int y = 1; y <= 4; y++)
                    test.setBlockState(x, y, z, x == 0 || x == 7 || z == 0 || z == 5 ? Blocks.STONE : Blocks.WATER);
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "shallowBank", tickLimit = 360)
    public void shallowBank(TestContext test) {
        bank(test, 0, false);
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "highBank", tickLimit = 360)
    public void highBank(TestContext test) {
        bank(test, 1, false);
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "sideBank", tickLimit = 360)
    public void sideBank(TestContext test) {
        bank(test, 1, true);
    }

    private void bank(TestContext test, int rise, boolean blocked) {
        var world = test.getWorld();
        int top = 4 + rise;
        for (int x = 0; x <= 10; x++)
            for (int z = 0; z <= 7; z++)
                for (int y = 0; y <= top + 3; y++) {
                    if (y > top) test.setBlockState(x, y, z, Blocks.AIR);
                    else if (x >= 6 || y == 0 || z == 0 || z == 7 || x == 0 || rise == 0 && x >= 4 && y < 4)
                        test.setBlockState(x, y, z, Blocks.STONE);
                    else if (y <= 4) test.setBlockState(x, y, z, Blocks.WATER);
                }
        if (blocked) {
            for (int z = 2; z <= 4; z++)
                for (int y = top + 1; y <= top + 2; y++) test.setBlockState(6, y, z, Blocks.STONE);
        }
        String name = uniqueName(), leader = uniqueName();
        var start = test.getAbsolute(new Vec3d(1.5, 3.8, 3.5));
        var bot = BotManager.spawnBot(world.getServer(), world, start, -90, 0, name).bot();
        var target = BotManager.spawnBot(world.getServer(), world,
                test.getAbsolute(new Vec3d(8.5, top + 1, 3.5)), 0, 0, leader).bot();
        var job = BotJob.follow(leader);
        test.runAtTick(3, () -> test.assertTrue(job.start(bot, ignored -> {}), "Follow failed"));
        test.runAtTick(310, () -> {
            var delta = bot.getPos().subtract(start);
            double gap = target.distanceTo(bot);
            boolean dry = !bot.isTouchingWater() && bot.isOnGround() && !bot.getInputController().isForward();
            boolean intact = !blocked || test.getBlockState(new BlockPos(6, top + 1, 3)).isOf(Blocks.STONE);
            String debug = " target " + target.getPos().subtract(start) + " " + BotJob.status(bot);
            job.cancel();
            BotManager.despawnBot(name);
            BotManager.despawnBot(leader);
            test.assertTrue(dry && intact && delta.x >= 4.5 && gap > 0.8 && gap <= 3,
                    "Bank delta " + delta + " gap " + gap + " dry " + dry + " intact " + intact + debug);
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "waterFollow", tickLimit = 760)
    public void followAcrossWater(TestContext test) {
        // Long, deep lane. A few swim ticks followed by spinning in place must fail.
        // The lane extends beyond the empty test template's ticking chunks.
        var world = test.getWorld();
        var loaded = new java.util.HashSet<net.minecraft.util.math.ChunkPos>();
        for (int z = 0; z < 32; z++) {
            var chunk = new net.minecraft.util.math.ChunkPos(test.getAbsolutePos(new BlockPos(3, 1, z)));
            if (world.setChunkForced(chunk.x, chunk.z, true)) loaded.add(chunk);
        }
        for (int z = 0; z < 32; z++)
            for (int x = 0; x < 7; x++)
                for (int y = 0; y <= 6; y++)
                    test.setBlockState(x, y, z, y == 0 || x == 0 || x == 6 || z == 0 || z == 31 ? Blocks.STONE : Blocks.WATER);
        String name = uniqueName(), leader = uniqueName();
        var start = test.getAbsolute(new Vec3d(3.5, 5.8, 2.5));
        var bot = BotManager.spawnBot(world.getServer(), world, start, 90, 0, name).bot();
        var target = BotManager.spawnBot(world.getServer(), world, start.add(0, 0, 26), 0, 0, leader).bot();
        target.getInputController().setJump(true);
        var job = BotJob.follow(leader);
        test.runAtTick(2, () -> test.assertTrue(job.start(bot, ignored -> {}), "Follow failed"));
        int[] swimming = {0}, turns = {0}, dives = {0};
        boolean[] submerged = {false};
        for (int i = 3; i < 350; i++) test.runAtTick(i, () -> {
            if (bot.isSwimming() && bot.isSprinting() && bot.isTouchingWater()) swimming[0]++;
            if (bot.getZ() < start.z + 22) {
                if (bot.getRotationVec(1).z < -0.1) turns[0]++;
                if (bot.isSubmergedInWater() && !submerged[0]) dives[0]++;
                submerged[0] = bot.isSubmergedInWater();
            }
        });
        test.runAtTick(350, () -> {
            var delta = bot.getPos().subtract(start);
            double gap = target.distanceTo(bot);
            boolean moving = bot.getInputController().isForward();
            String debug = " collision " + bot.horizontalCollision + " pitch " + bot.getPitch() + " air " + bot.getAir()
                    + " moving " + moving + " " + BotJob.status(bot);
            String report = "Swim " + swimming[0] + " backwards " + turns[0] + " dives " + dives[0] + " gap " + gap + " movement " + delta;
            System.out.println("Follow across water: " + report);
            if (swimming[0] < 50 || turns[0] >= 8 || dives[0] > 2 || gap >= 3.5 || delta.z > 25 || moving) {
                job.cancel();
                BotManager.despawnBot(name);
                BotManager.despawnBot(leader);
                loaded.forEach(chunk -> world.setChunkForced(chunk.x, chunk.z, false));
                test.assertTrue(false, report + debug);
                return;
            }
            // After waiting, turn around and follow again with a depleted air supply.
            target.refreshPositionAndAngles(start.x, start.y, start.z, 0, 0);
            bot.setAir(35);
        });
        test.runAtTick(700, () -> {
            double gap = target.distanceTo(bot);
            boolean resting = !bot.getInputController().isForward() && bot.getAir() > 200 && bot.getHealth() >= 19
                    && bot.getZ() > start.z + 1;
            System.out.println("Return swim: gap " + gap + " air " + bot.getAir());
            job.cancel();
            BotManager.despawnBot(name);
            BotManager.despawnBot(leader);
            loaded.forEach(chunk -> world.setChunkForced(chunk.x, chunk.z, false));
            test.assertTrue(resting && gap < 3.5 && gap > 0.8, "Return gap " + gap + " air " + bot.getAir());
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "swim")
    public void swim(TestContext test) {
        pool(test);
        var world = test.getWorld();
        String name = uniqueName();
        var start = test.getAbsolute(new Vec3d(1.5, 3.8, 2.5));
        var bot = BotManager.spawnBot(world.getServer(), world, start, -90, 0, name).bot();
        test.runAtTick(1, () -> {
            bot.getInputController().setForward(true);
            bot.getInputController().setJump(true);
        });
        test.runAtTick(20, () -> {
            boolean ok = bot.isSwimming() && bot.isSprinting() && bot.getX() > start.x + 0.8;
            if (!ok) BotManager.despawnBot(name);
            test.assertTrue(ok,
                    "Swimming " + bot.isSwimming() + " sprint " + bot.isSprinting() + " delta " + bot.getPos().subtract(start));
            bot.getInputController().clearMovement();
        });
        test.runAtTick(25, () -> {
            test.assertTrue(!bot.isSprinting() && !bot.isSwimming(), "Still swimming");
            BotManager.despawnBot(name);
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "bring", tickLimit = 800)
    public void bring(TestContext test) {
        floor(test);
        var world = test.getWorld();
        String name = uniqueName(), recipient = uniqueName();
        var start = test.getAbsolute(new Vec3d(1.5, 1, 2.5));
        var bot = BotManager.spawnBot(world.getServer(), world, start, 90, 0, name).bot();
        var player = BotManager.spawnBot(world.getServer(), world, start.add(5, 0, 0), 0, 0, recipient).bot();
        var loose = test.spawnItem(Items.DIRT, new Vec3d(3.5, 1.1, 2.5));
        loose.getStack().setCount(3);
        loose.setVelocity(Vec3d.ZERO);
        loose.resetPickupDelay();
        var job = BotJob.bring(player, Items.DIRT, 1);
        test.runAtTick(15, () -> test.assertTrue(job.start(bot, ignored -> {}), "Bring failed"));
        test.runAtTick(600, () -> {
            int left = bot.getInventory().count(Items.DIRT);
            int received = player.getInventory().count(Items.DIRT);
            String status = BotJob.status(bot);
            BotManager.despawnBot(name);
            BotManager.despawnBot(recipient);
            test.assertTrue(Integer.valueOf(1).equals(job.dropped()) && left == 2 && received == 1,
                    "Dropped " + job.dropped() + " left " + left + " received " + received + " " + status);
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "passage", tickLimit = 800)
    public void passage(TestContext test) {
        floor(test);
        var world = test.getWorld();
        for (int x = 0; x < 8; x++)
            for (int y = 1; y <= 3; y++)
                for (int z : new int[]{1, 3}) test.setBlockState(x, y, z, Blocks.STONE);
        var door = test.getAbsolutePos(new BlockPos(3, 1, 2));
        var gate = door.east();
        var hatch = gate.east().up();
        var state = Blocks.OAK_DOOR.getDefaultState().with(Properties.HORIZONTAL_FACING, Direction.EAST);
        world.setBlockState(door, state, Block.FORCE_STATE | Block.NOTIFY_LISTENERS);
        world.setBlockState(door.up(), state.with(Properties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
        world.setBlockState(gate, Blocks.OAK_FENCE_GATE.getDefaultState().with(Properties.HORIZONTAL_FACING, Direction.EAST));
        world.setBlockState(hatch, Blocks.OAK_TRAPDOOR.getDefaultState().with(Properties.HORIZONTAL_FACING, Direction.NORTH));
        String name = uniqueName();
        var bot = BotManager.spawnBot(world.getServer(), world, test.getAbsolute(new Vec3d(1.5, 1, 2.5)), -90, 0, name).bot();
        var job = BotJob.move(door.east(3));
        test.runAtTick(10, () -> test.assertTrue(job.start(bot, ignored -> {}), "Move failed"));
        test.runAtTick(600, () -> {
            var status = BotJob.status(bot);
            job.cancel();
            BotManager.despawnBot(name);
            for (var pos : new BlockPos[]{door, gate, hatch})
                test.assertTrue(world.getBlockState(pos).getOrEmpty(Properties.OPEN).orElse(false),
                        "Closed " + pos + " " + world.getBlockState(pos) + " at " + bot.getPos() + " " + status);
            test.assertTrue(bot.getX() >= door.getX() + 3, "Stuck " + bot.getPos());
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "hatch", tickLimit = 150)
    public void descend(TestContext test) {
        floor(test);
        var world = test.getWorld();
        var landing = test.getAbsolutePos(new BlockPos(2, 1, 2));
        world.setBlockState(landing.up(), Blocks.OAK_TRAPDOOR.getDefaultState().with(Properties.BLOCK_HALF, BlockHalf.TOP));
        String name = uniqueName();
        var bot = BotManager.spawnBot(world.getServer(), world, Vec3d.ofBottomCenter(landing.up(2)), 0, 0, name).bot();
        var job = BotJob.move(landing);
        test.runAtTick(10, () -> test.assertTrue(job.start(bot, ignored -> {}), "Descent failed"));
        test.runAtTick(100, () -> {
            job.cancel();
            BotManager.despawnBot(name);
            test.assertTrue(bot.getBlockPos().equals(landing)
                    && world.getBlockState(landing.up()).getOrEmpty(Properties.OPEN).orElse(false),
                    "Hatch descent " + bot.getPos() + " " + world.getBlockState(landing.up()));
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, batchId = "approach", tickLimit = 700)
    public void approach(TestContext test) {
        floor(test);
        var world = test.getWorld();
        String name = uniqueName(), leader = uniqueName();
        var start = test.getAbsolute(new Vec3d(6.5, 1, 2.5));
        var target = BotManager.spawnBot(world.getServer(), world, start, 0, 0, leader).bot();
        var bot = BotManager.spawnBot(world.getServer(), world, start.add(-5, 0, 0), -90, 0, name).bot();
        var job = BotJob.follow(leader);
        test.runAtTick(10, () -> test.assertTrue(job.start(bot, ignored -> {}), "Follow failed"));
        test.runAtTick(450, () -> bot.getInputController().setForward(true));
        test.runAtTick(500, () -> {
            double gap = target.distanceTo(bot);
            boolean moving = bot.getInputController().isForward();
            job.cancel();
            BotManager.despawnBot(name);
            BotManager.despawnBot(leader);
            test.assertTrue(gap > 0.9 && gap <= 2.8 && target.getPos().distanceTo(start) < 0.05
                    && !moving, "Gap " + gap + " leader drift " + target.getPos().subtract(start));
            test.complete();
        });
    }

    @GameTest(templateName = EMPTY_STRUCTURE, tickLimit = 1000)
    public void pickupBeforeMining(TestContext test) {
        var world = test.getWorld();
        // Offline player UUIDs are name-based. Reusing them restores the last test's inventory.
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String collector = "Pickup" + suffix;
        String leader = "Leader" + suffix;
        for (int x = 0; x < 6; x++) {
            for (int z = 0; z < 5; z++) test.setBlockState(x, 0, z, Blocks.STONE);
        }
        BlockPos dirt = new BlockPos(1, 1, 1);
        test.setBlockState(dirt, Blocks.DIRT);
        var spawn = BotManager.spawnBot(world.getServer(), world, test.getAbsolute(new Vec3d(1.5, 1, 2.5)),
                0, 0, collector);
        test.assertTrue(spawn.success(), "Bot spawn failed");
        var bot = spawn.bot();
        var drop = test.spawnItem(Items.DIRT, new Vec3d(4.5, 1.1, 2.5));
        drop.setVelocity(Vec3d.ZERO);
        drop.resetPickupDelay();
        var tools = new RintawaTools();
        String operation = UUID.randomUUID().toString();
        test.runAtTick(15, () -> {
            test.assertTrue(bot.getInventory().count(Items.DIRT) == 0, "Expected empty inventory");
            test.assertTrue(drop.isAlive() && drop.isOnGround(), "Expected a loose item");
            var args = new JsonObject();
            args.addProperty("botId", bot.getUuid().toString());
            args.addProperty("operationId", operation);
            args.addProperty("item", "minecraft:dirt");
            args.addProperty("count", 1);
            var request = new JsonObject();
            request.addProperty("name", "collect_item");
            request.add("arguments", args);
            var result = tools.handle(request, true);
            test.assertTrue(!new Gson().toJsonTree(result).getAsJsonObject().has("error"), result.toString());
        });
        // The game-test server can advance hundreds of ticks during a real-time task cooldown.
        test.runAtTick(600, () -> {
            test.assertTrue(world.getBlockState(test.getAbsolutePos(dirt)).isOf(Blocks.DIRT), "Mined instead of picking up");
            test.assertTrue(!drop.isAlive() && bot.getInventory().count(Items.DIRT) == 1,
                    "Item was not collected at " + bot.getPos() + " " + BotJob.status(bot));
            test.assertTrue(!bot.getInputController().isForward(), "Walk input still held after pickup");
            var args = new JsonObject();
            args.addProperty("operationId", operation);
            var request = new JsonObject();
            request.addProperty("name", "task_status");
            request.add("arguments", args);
            var status = new Gson().toJsonTree(tools.handle(request, true)).getAsJsonObject().getAsJsonObject("result");
            test.assertTrue(status.get("state").getAsString().equals("completed"), status.toString());
            var start = bot.getPos();
            var target = BotManager.spawnBot(world.getServer(), world, start.add(0, 0, 1.65), 0, 0, leader);
            test.assertTrue(target.success(), "Leader spawn failed");
            var follow = BotJob.follow(leader);
            test.assertTrue(follow.start(bot, ignored -> {}), "Follow did not start");
            test.waitAndRun(200, () -> {
                test.assertTrue(follow.active(), "Follow ended prematurely");
                test.assertTrue(start.squaredDistanceTo(bot.getPos()) < 0.1, "Bot moved while near leader");
                var toward = target.bot().getEyePos().subtract(bot.getEyePos()).normalize();
                test.assertTrue(bot.getRotationVec(1).dotProduct(toward) > 0.95, "Bot did not face leader");
                follow.cancel();
                test.assertTrue(!follow.active(), "Follow still active after cancellation");
                BotManager.despawnBot(leader);
                BotManager.despawnBot(collector);
                test.complete();
            });
        });
    }
}
