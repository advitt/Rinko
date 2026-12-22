package dev.rinko;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.fabricmc.api.ModInitializer;
import dev.tungstenbot.bot.BotManager;
import dev.tungstenbot.api.BotInteractions;
import dev.tungstenbot.bot.BotPlayerEntity;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.text.Text;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Optional loopback bridge for the Rintawa extension.
 */
public final class RintawaBridge implements ModInitializer {
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Rinko");
    private static final String STATUS_PATH = "/v1/status";
    private static final String CHAT_PATH = "/v1/chat";
    private static final String INBOX_PATH = "/v1/inbox";
    private static final String TOOLS_PATH = "/v1/tools";
    private static final int MAX_CHAT_BYTES = 128 * 1024;
    private static final Gson JSON = new Gson();

    private HttpServer listener;
    // Read and written only on the Minecraft server thread.
    private final LinkedHashMap<Delivery, Boolean> delivered = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, ArrayDeque<Prompt>> prompts = new LinkedHashMap<>();
    private final RintawaTools tools = new RintawaTools();
    private Boolean toolControlOverride;
    private UUID selectedBot;
    private boolean contacts;
    private final WorldCompanion companion=new WorldCompanion();

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(this::start);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> stop());
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (listener!=null) {
                companion.tick(server);
                Awareness.tick(server);
            }
            tools.tick();
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(CommandManager.literal("rin-unbind").executes(c->{
                var player=c.getSource().getPlayerOrThrow();
                if (!c.getSource().getServer().isHost(player.getGameProfile()) || !companion.forget()) return 0;
                player.sendMessage(Text.literal("Автопоявление бота в этом мире отключено."),false);
                return 1;
            }));
            dispatcher.register(CommandManager.literal("rin")
                        .then(CommandManager.argument("message", StringArgumentType.greedyString())
                                .executes(context -> prompt(context.getSource().getPlayerOrThrow(),
                                        StringArgumentType.getString(context, "message")))));
            dispatcher.register(CommandManager.literal("rin-to")
                    .then(CommandManager.argument("bot",StringArgumentType.word())
                    .then(CommandManager.argument("message",StringArgumentType.greedyString()).executes(c -> {
                        var player=c.getSource().getPlayerOrThrow();
                        var bot=BotManager.getBot(StringArgumentType.getString(c,"bot"));
                        if (bot==null || !BotInteractions.inReach(player,bot)) return 0;
                        return prompt(player,StringArgumentType.getString(c,"message"),bot);
                    }))));
            dispatcher.register(CommandManager.literal("rin-tools")
                    .requires(source -> source.hasPermissionLevel(2))
                    .then(CommandManager.literal("enable").executes(context -> setToolControl(context.getSource(), true)))
                    .then(CommandManager.literal("disable").executes(context -> setToolControl(context.getSource(), false))));
        });
    }

    private void start(MinecraftServer server) {
        try {
            var config = RintawaBridgeConfig.load();
            if (!config.enabledFor(server.isSingleplayer() && !server.isRemote())) {
                return;
            }
            listener = HttpServer.create(new InetSocketAddress("127.0.0.1", config.listenPort()), 8);
            delivered.clear();
            AvatarSignals.clear();
            prompts.clear();
            tools.reset();
            toolControlOverride = config.allowTools();
            listener.createContext("/", exchange -> handle(server, exchange));
            Conversation.LOCAL.reset(server.isSingleplayer());
            companion.open(server);
            listener.start();
            LOGGER.info("Rintawa bridge: http://127.0.0.1:{}{}",
                    listener.getAddress().getPort(), STATUS_PATH);
        } catch (IOException | IllegalArgumentException e) {
            stop();
            LOGGER.warn("Could not start Rintawa bridge; check config/rinko-rintawa.json", e);
        }
    }

    private int setToolControl(net.minecraft.server.command.ServerCommandSource source, boolean enabled) {
        if (listener == null) {
            source.sendError(Text.literal("Мост Rintawa недоступен."));
            return 0;
        }
        toolControlOverride = enabled;
        if (!enabled) {
            tools.stopRunning();
        }
        source.sendFeedback(() -> Text.literal(enabled
                ? "Rintawa: управление задачами включено."
                : "Rintawa: управление задачами выключено."), false);
        return 1;
    }

    private boolean toolControlEnabled(MinecraftServer server) {
        return toolControlOverride != null ? toolControlOverride : server.isSingleplayer() && !server.isRemote();
    }

    private void stop() {
        selectedBot=null;
        AvatarSignals.clear();
        companion.close();
        Awareness.clear();
        Conversation.LOCAL.reset(false);
        if (listener != null) {
            listener.stop(0);
            listener = null;
        }
    }

    private void handle(MinecraftServer server, HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getRawPath();
            if (CHAT_PATH.equals(path)) {
                receiveChat(server, exchange);
                return;
            }
            if (INBOX_PATH.equals(path)) {
                receiveInbox(server, exchange);
                return;
            }
            if (TOOLS_PATH.equals(path)) {
                receiveTools(server, exchange);
                return;
            }
            if (!STATUS_PATH.equals(path)) {
                send(exchange, 404, Map.of("error", "not-found"));
                return;
            }
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                send(exchange, 405, Map.of("error", "method-not-allowed"));
                return;
            }
            Status status = onServer(server, () -> new Status(
                    1,
                    BotManager.getBots().stream()
                            .map(bot -> new Bot(bot.getUuid().toString(), bot.getGameProfile().getName(),
                                    companion.link()!=null && companion.link().bot().equals(bot.getUuid())
                                            ?companion.link().conversation():null))
                            .toList(),
                    server.getPlayerManager().getPlayerList().stream()
                            .filter(player -> !(player instanceof BotPlayerEntity))
                            .map(player -> player.getGameProfile().getName())
                            .toList(),
                    toolControlEnabled(server)
            ));
            send(exchange, status == null ? 503 : 200,
                    status == null ? Map.of("error", "minecraft-busy") : status);
        }
    }

    private void receiveTools(MinecraftServer server, HttpExchange exchange) throws IOException {
        if (!acceptPost(exchange)) {
            return;
        }
        JsonObject request = readJson(exchange, 8192, JsonObject.class);
        if (request == null) {
            send(exchange, 400, Map.of("error", "invalid-request"));
            return;
        }
        Object result = onServer(server, () -> tools.handle(request, toolControlEnabled(server)));
        send(exchange, result == null ? 503 : 200, result == null ? Map.of("error", "minecraft-busy") : result);
    }

    private void receiveChat(MinecraftServer server, HttpExchange exchange) throws IOException {
        if (!acceptPost(exchange)) {
            return;
        }
        Chat message = readJson(exchange, MAX_CHAT_BYTES, Chat.class);
        if (message == null || !message.valid()) {
            send(exchange, 400, Map.of("error", "invalid-chat-message"));
            return;
        }
        Integer status = onServer(server, () -> deliverChat(server, message));
        if (status == null) {
            status = 503;
        }
        send(exchange, status, status == 200 ? Map.of("delivered", true)
                : Map.of("error", status == 409 ? "player-offline" : "minecraft-busy"));
    }

    private int prompt(net.minecraft.server.network.ServerPlayerEntity player, String rawText) {
        return prompt(player,rawText,null);
    }

    private int prompt(net.minecraft.server.network.ServerPlayerEntity player,String rawText,BotPlayerEntity target) {
        String text = rawText.strip();
        if (listener == null || player instanceof BotPlayerEntity) {
            player.sendMessage(Text.literal("Мост Rintawa недоступен."), false);
            return 0;
        }
        if (text.isEmpty() || text.getBytes(StandardCharsets.UTF_8).length > 1024
                || text.codePoints().anyMatch(Character::isISOControl)) {
            player.sendMessage(Text.literal("Введи сообщение длиной от 1 до 1024 байт."), false);
            return 0;
        }
        if (target==null && selectedBot!=null && player.getServer().isHost(player.getGameProfile()))
            target=BotManager.getBots().stream().filter(b->b.getUuid().equals(selectedBot)
                    && b.getWorld()==player.getWorld()).findFirst().orElse(null);
        if (target!=null) target.attention().addressed(player);
        else BotManager.getBots().stream().filter(bot -> bot.getWorld() == player.getWorld())
                .min(java.util.Comparator.comparingDouble(bot -> bot.squaredDistanceTo(player)))
                .ifPresent(bot -> bot.attention().addressed(player));
        var queue = prompts.computeIfAbsent(player.getUuid(), ignored -> new ArrayDeque<>());
        var prompt=new Prompt(UUID.randomUUID(), text);
        queue.addLast(prompt);
        if (queue.size() > 16) {
            queue.removeFirst();
        }
        if (prompts.size() > 128) {
            prompts.pollFirstEntry();
        }
        if (Conversation.LOCAL.enabled() && player.getServer().isHost(player.getGameProfile()))
            Conversation.LOCAL.add(prompt.id(),null,true,"",text,null);
        else player.sendMessage(Text.literal("[Rintawa] Принято: " + text), false);
        return 1;
    }

    private void receiveInbox(MinecraftServer server, HttpExchange exchange) throws IOException {
        if (!acceptPost(exchange)) {
            return;
        }
        Inbox inbox = readJson(exchange, 512, Inbox.class);
        if (inbox == null || inbox.player() == null || !inbox.player().matches("[a-zA-Z0-9_]{1,16}")) {
            send(exchange, 400, Map.of("error", "invalid-player"));
            return;
        }
        Map<String,Object> result = onServer(server, () -> {
            var player = server.getPlayerManager().getPlayer(inbox.player());
            if (player == null || player instanceof BotPlayerEntity) {
                return Map.of("messages",List.of());
            }
            var queue = prompts.get(player.getUuid());
            var response = new LinkedHashMap<String,Object>();
            response.put("messages",queue != null ? List.copyOf(queue) : List.of());
            if (server.isHost(player.getGameProfile())) {
                AvatarSignals.heartbeat(inbox.sessionId(),System.nanoTime());
                var event=Conversation.LOCAL.recentGesture(selectedBot,System.nanoTime());
                if (event!=null && (contacts || !event.kind().equals("contact"))) response.put("gesture",event);
            }
            return response;
        });
        if (result == null) {
            send(exchange, 503, Map.of("error", "minecraft-busy"));
            return;
        }
        send(exchange, 200, result);
    }

    private static boolean acceptPost(HttpExchange exchange) throws IOException {
        if (!"POST".equals(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Allow", "POST");
            send(exchange, 405, Map.of("error", "method-not-allowed"));
            return false;
        }
        var headers = exchange.getRequestHeaders();
        if (headers.containsKey("Origin") || !"1".equals(headers.getFirst("X-Rinko-Bridge"))
                || !"application/json".equals(headers.getFirst("Content-Type"))) {
            send(exchange, 403, Map.of("error", "bridge-request-required"));
            return false;
        }
        return true;
    }

    private static <T> T readJson(HttpExchange exchange, int maxBytes, Class<T> type) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(maxBytes + 1);
        try {
            return bytes.length <= maxBytes ? JSON.fromJson(new String(bytes, StandardCharsets.UTF_8), type) : null;
        } catch (com.google.gson.JsonParseException e) {
            return null;
        }
    }

    private static <T> T onServer(MinecraftServer server, java.util.concurrent.Callable<T> action) {
        FutureTask<T> task = new FutureTask<>(action);
        server.execute(task);
        try {
            return task.get(1, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            task.cancel(false);
        } catch (InterruptedException e) {
            task.cancel(false);
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LOGGER.warn("Could not process Rintawa bridge request", e.getCause());
        }
        return null;
    }

    private int deliverChat(MinecraftServer server, Chat message) {
        var player = server.getPlayerManager().getPlayer(message.player());
        if (player == null || player instanceof BotPlayerEntity) {
            return 409;
        }
        boolean local=Conversation.LOCAL.enabled() && server.isHost(player.getGameProfile());
        if ("start".equals(message.role()) || "stop".equals(message.role())) {
            if ("start".equals(message.role()) && message.remember()) {
                var bot=BotManager.getBots().stream().filter(b->b.getUuid().equals(message.botId())).findFirst().orElse(null);
                if (!local || !companion.bind(message.conversationId(),bot)) return 422;
            }
            if (local) {
                if ("start".equals(message.role())) {
                    selectedBot=message.botId();
                    contacts=message.contacts() && message.sessionId()!=null && message.actorId()!=null;
                    AvatarSignals.start(message.sessionId(),message.conversationId(),selectedBot,message.actorId(),
                            message.motion(),System.nanoTime());
                    Conversation.LOCAL.start(message.conversationId());
                }
                else if (message.sessionId()==null || AvatarSignals.matches(message.sessionId(),
                        message.conversationId(),message.botId(),message.actorId())) {
                    AvatarSignals.clear();
                    selectedBot=null;
                    Conversation.LOCAL.stop(message.conversationId());
                }
            }
            return 200;
        }
        Delivery key = new Delivery(player.getUuid(), message.conversationId(), message.messageId());
        if (delivered.containsKey(key)) {
            return 200;
        }
        boolean mine="user".equals(message.role());
        String name=message.character().strip();
        BotPlayerEntity speaker=null;
        if (!mine && message.botId()!=null)
            speaker=BotManager.getBots().stream().filter(bot->bot.getUuid().equals(message.botId())).findFirst().orElse(null);
        if (!mine && message.botId()==null) speaker=BotManager.getBot(name);
        if (local) Conversation.LOCAL.add(message.messageId(),message.promptId(),mine,name,message.text(),
                speaker==null?null:speaker.getUuid());
        else player.sendMessage(Text.literal("[" + name + "] " + message.text()), false);
        boolean linked=local && AvatarSignals.matches(message.sessionId(),message.conversationId(),
                message.botId(),message.actorId());
        if (speaker!=null && speaker.getWorld()==player.getWorld()
                && (!local || message.sessionId()==null || linked)) {
            if (linked) AvatarSignals.react(message.cue(),System.nanoTime());
            speaker.attention().speakingTo(player,message.text().length());
            AvatarSignals.say(speaker.getUuid(),speaker.attention().speechEnd());
        }
        delivered.put(key, true);
        if (delivered.size() > 4096) {
            delivered.pollFirstEntry();
        }
        return 200;
    }

    private static void send(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = JSON.toJson(value).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private record Bot(String id, String name, UUID boundConversation) {
    }

    private record Status(int protocolVersion, List<Bot> bots, List<String> players, boolean controlEnabled) {
    }

    private record Delivery(UUID player, UUID conversation, UUID message) {
    }

    private record Prompt(UUID id, String text) {
    }

    private record Inbox(String player,UUID sessionId) {
    }

    private record Chat(UUID conversationId, UUID messageId, String player, String character, String text,
                        String role, UUID botId, UUID promptId, boolean remember, UUID sessionId,
                        String actorId, boolean contacts, AvatarSignals.Traits motion, AvatarSignals.Cue cue) {
        boolean valid() {
            if (conversationId==null || player==null || !player.matches("[a-zA-Z0-9_]{1,16}")) return false;
            if ("start".equals(role) || "stop".equals(role)) return true;
            return (role==null || "assistant".equals(role) || "user".equals(role)) && messageId != null
                    && character != null && !character.isBlank() && character.length() <= 256
                    && character.codePoints().noneMatch(Character::isISOControl)
                    && text != null && !text.isBlank() && text.length() <= 32_768;
        }
    }
}
