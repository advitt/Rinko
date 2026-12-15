package dev.rinko;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.tungstenbot.api.BotJob;
import net.fabricmc.api.ModInitializer;
import org.junit.Test;

import java.util.Map;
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
        assertEquals(Set.of("get_bot_state", "go_to", "follow_player", "stop_following",
                "collect_item", "give_item", "drop_item", "bring_item", "task_status", "cancel_task"), names);
        var request = JsonParser.parseString("{\"name\":\"collect_item\",\"arguments\":{}}").getAsJsonObject();
        assertEquals(Map.of("error", "control-disabled"), tools.handle(request, false));
        assertEquals(Map.of("error", "invalid-arguments"), tools.handle(request, true));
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
                for (var mode : dev.tungstenbot.bot.CompanionMode.values())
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
