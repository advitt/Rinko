package dev.rinko;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.byakushiki.api.BotJob;
import net.fabricmc.api.ModInitializer;
import org.junit.Test;

import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

public class AddonTest {
    @Test
    public void entrypointAndJobApiLoadTogether() {
        assertTrue(new RintawaBridge() instanceof ModInitializer);
        var job = BotJob.follow("Tester");
        assertFalse(job.active());
        job.cancel();
        assertNull(job.transferred());
    }

    @Test
    public void toolNamesAndControlGateArePreserved() {
        var tools = new RintawaTools();
        var description = new Gson().toJsonTree(tools.handle(new JsonObject(), true)).getAsJsonObject();
        var names = description.getAsJsonArray("tools").asList().stream()
                .map(tool -> tool.getAsJsonObject().get("name").getAsString()).collect(Collectors.toSet());
        assertEquals(Set.of("perform_steps", "go_to", "follow_player", "stop_following",
                "collect_item", "give_item", "drop_item", "bring_item", "task_status", "cancel_task"), names);
        var request = JsonParser.parseString("{\"name\":\"collect_item\",\"arguments\":{}}").getAsJsonObject();
        assertEquals(Map.of("error", "control-disabled"), tools.handle(request, false));
        assertEquals(Map.of("error", "invalid-arguments"), tools.handle(request, true));
        request.addProperty("name","perform_steps");
        assertEquals(Map.of("error","control-disabled"),tools.handle(request,false));
        assertTrue(tools.handle(new JsonObject(),false).toString().contains("get_bot_state"));
    }

    @Test
    public void planRejectsMalformedOrExcessiveSteps() {
        assertEquals(4,BotPlan.parse("slot 4; equip dirt; bridge look 32; give apple 2").size());
        for (var input:List.of("slot 0","slot 10","slot 1;","bridge up 3","bridge look 65",
                "mine 1 2","slot 1; /give @a stone","use;".repeat(16)+"use","drop dirt 0"))
            assertThrows(input,IllegalArgumentException.class,()->BotPlan.parse(input));
    }

    @Test
    public void bridgeHeadingAlwaysKeepsConnectedFacesAndRespectsRange() {
        var origin=new net.minecraft.util.math.BlockPos(-13,7,17);
        for (int angle=-180;angle<180;angle++) {
            var line=BridgeRoute.line(origin,angle,32);
            var previous=origin;
            for (var p:line) {
                assertEquals(1,previous.getManhattanDistance(p));
                assertEquals(origin.getY(),p.getY());
                assertTrue(origin.getSquaredDistance(p)<=32*32);
                previous=p;
            }
            assertTrue(previous.getManhattanDistance(origin)==line.size());
            double radians=Math.toRadians(angle);
            assertEquals(origin.getX()-32*Math.sin(radians),previous.getX(),1.2);
            assertEquals(origin.getZ()+32*Math.cos(radians),previous.getZ(),1.2);
        }
        assertEquals(origin.east(64),BridgeRoute.line(origin,-90,64).getLast());
        assertEquals(origin.north(6),BridgeRoute.line(origin,180,6).getLast());
    }

    @Test
    public void followModesFitExistingBridgeContract() {
        var tools = new RintawaTools();
        var gson = new Gson();
        var list = gson.toJsonTree(tools.handle(new JsonObject(),true)).getAsJsonObject().getAsJsonArray("tools");
        var approval = new com.google.gson.JsonArray();
        for (var entry : list) {
            var tool = entry.getAsJsonObject();
            var schema = tool.getAsJsonObject("inputSchema");
            var fields = schema.getAsJsonObject("properties");
            if (fields.remove("botId") == null) continue;
            tool.remove("enabled");
            tool.addProperty("bindsRecipient", fields.remove("player") != null);
            tool.addProperty("startsOperation", fields.remove("operationId") != null);
            schema.add("required",gson.toJsonTree(fields.keySet()));
            if ("follow_player".equals(tool.get("name").getAsString())) {
                assertEquals(Set.of("mode"),fields.keySet());
                for (var mode : dev.byakushiki.bot.CompanionMode.values())
                    assertTrue(fields.get("mode").toString().contains(mode.id()));
            }
            approval.add(tool);
        }
        // Limits in Rinko-rtw/src/actions.rs.
        assertEquals(8,approval.size());
        assertTrue(approval.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4096);
    }

    @Test
    public void bridgeDefaultsToPrivateWorld() {
        var config = new RintawaBridgeConfig(null, null, null);
        assertEquals(8765, config.listenPort());
        assertTrue(config.enabledFor(true));
        assertFalse(config.enabledFor(false));
    }
}
