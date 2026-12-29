package dev.rinko;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import dev.byakushiki.bot.BotManager;
import dev.byakushiki.api.BotInteractions;
import dev.byakushiki.bot.BotPlayerEntity;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.text.Text;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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

    private String modVersion;

    private HttpServer listener;
    // Read and written only on the Minecraft server thread.
    private final LinkedHashMap<Delivery, Boolean> delivered = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, ChatMailbox> mailboxes = new LinkedHashMap<>();
    private final RintawaTools catalog = new RintawaTools();
    private Boolean toolControlOverride;
    private UUID selectedBot, serverId;
    private boolean contacts;
    private final WorldCompanion companion=new WorldCompanion();

    @Override
    public void onInitialize() {
        modVersion = FabricLoader.getInstance().getModContainer("rinko")
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse(null);
        // Keep the development overlay opt-in in Rinko. /bot hud on restores it.
        dev.byakushiki.network.BotDebugSync.setHudEnabled(false);
        ServerLifecycleEvents.SERVER_STARTED.register(this::start);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> stop());
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (listener!=null) {
                companion.tick(server);
                Awareness.tick(server);
            }
            long now=System.nanoTime();
            for (var entry:mailboxes.entrySet()) {
                if (server.getPlayerManager().getPlayer(entry.getKey())==null) entry.getValue().close();
                else entry.getValue().tick(now);
            }
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(CommandManager.literal("rin-discard").then(CommandManager.literal("confirm").executes(c->{
                var player=c.getSource().getPlayerOrThrow();
                var box=mailboxes.get(player.getUuid());
                if (box==null || box.size()==0) return 0;
                if (box.live(System.nanoTime())) {
                    player.sendMessage(Text.literal("Сначала отключи панель Minecraft в Ринтаве."),false);
                    return 0;
                }
                box.discard();
                box.close();
                if (player.getServer().isHost(player.getGameProfile())) {
                    Conversation.LOCAL.stop(box.route().conversation());
                    Conversation.LOCAL.heartbeat(0,0);
                }
                player.sendMessage(Text.literal("Очередь отправки очищена."),false);
                return 1;
            })));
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
            serverId=UUID.randomUUID();
            delivered.clear();
            AvatarSignals.clear();
            mailboxes.clear();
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
            mailboxes.values().forEach(ChatMailbox::stopRunning);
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
        mailboxes.values().forEach(ChatMailbox::close);
        mailboxes.clear();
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
                    toolControlEnabled(server),
                    companion.link()==null ? null : new Bot(companion.link().bot().toString(),
                            companion.link().name(),companion.link().conversation()), serverId, modVersion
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
        Object result = onServer(server, () -> {
            boolean enabled=toolControlEnabled(server);
            if (request.isEmpty()) return catalog.handle(request,enabled);
            var id=request.remove("sessionId");
            if (id!=null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()) {
                for (var entry:mailboxes.entrySet()) {
                    var box=entry.getValue();
                    if (!box.matchesSession(id.getAsString())) continue;
                    var player=server.getPlayerManager().getPlayer(entry.getKey());
                    if (player==null) break;
                    return box.toolRequest(request,enabled,player.getGameProfile().getName(),System.nanoTime());
                }
            }
            return Map.of("error","stale-session");
        });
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
                : Map.of("error", switch(status) {
                    case 409 -> "player-offline";
                    case 410 -> "stale-session";
                    case 412 -> "binding-changed";
                    case 422 -> "binding-unavailable";
                    case 423 -> "pending-messages";
                    default -> "minecraft-busy";
                }));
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
        var box=mailboxes.get(player.getUuid());
        long now=System.nanoTime();
        if (box==null || !box.live(now)) {
            player.sendMessage(Text.literal("Не отправлено. Подключи Minecraft в Ринтаве."),false);
            return 0;
        }
        if (target!=null && !target.getUuid().equals(box.route().bot())) {
            player.sendMessage(Text.literal("Не отправлено. В Ринтаве выбран другой бот."),false);
            return 0;
        }
        var prompt=box.offer(text,now);
        if (prompt==null) {
            player.sendMessage(Text.literal("Не отправлено. Очередь заполнена, дождись ответа."),false);
            return 0;
        }
        if (target==null && selectedBot!=null && player.getServer().isHost(player.getGameProfile()))
            target=BotManager.getBots().stream().filter(b->b.getUuid().equals(selectedBot)
                    && b.getWorld()==player.getWorld()).findFirst().orElse(null);
        if (target!=null) target.attention().addressed(player);
        else BotManager.getBots().stream().filter(bot -> bot.getWorld() == player.getWorld())
                .min(java.util.Comparator.comparingDouble(bot -> bot.squaredDistanceTo(player)))
                .ifPresent(bot -> bot.attention().addressed(player));
        if (Conversation.LOCAL.enabled() && player.getServer().isHost(player.getGameProfile())) {
            Conversation.LOCAL.add(prompt.id(),null,true,"",text,null);
            Conversation.LOCAL.queued(box.size());
        }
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
                return inbox.sessionId()==null ? Map.of("messages",List.of()) : Map.of("error","stale-session");
            }
            var box = mailboxes.get(player.getUuid());
            if (inbox.sessionId()==null) return Map.of("messages", List.of());
            long now=System.nanoTime();
            if (box==null || !box.heartbeat(inbox.sessionId(),inbox.ack(),now))
                return Map.of("error","stale-session");
            var response = new LinkedHashMap<String,Object>();
            response.put("messages",box.messages());
            if (server.isHost(player.getGameProfile())) {
                Conversation.LOCAL.heartbeat(now,box.size());
                if (Conversation.LOCAL.enabled()) {
                    response.put("supportsHistory",true);
                    var before=Conversation.LOCAL.historyRequest();
                    if (before!=null) response.put("historyBefore",before);
                }
                AvatarSignals.heartbeat(inbox.sessionId(),now);
                var event=contacts ? Conversation.LOCAL.nextGesture(selectedBot,inbox.gestureAck(),now)
                        : Conversation.LOCAL.recentGesture(selectedBot,now);
                if (event!=null && (contacts || !event.kind().equals("contact"))) response.put("gesture",event);
            }
            return response;
        });
        if (result == null) {
            send(exchange, 503, Map.of("error", "minecraft-busy"));
            return;
        }
        send(exchange, "stale-session".equals(result.get("error")) ? 410 : 200, result);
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
            return "stop".equals(message.role()) ? 410 : 409;
        }
        boolean local=Conversation.LOCAL.enabled() && server.isHost(player.getGameProfile());
        var box=mailboxes.get(player.getUuid());
        long now=System.nanoTime();
        if (message.serverId()!=null && !message.serverId().equals(serverId)) return 410;
        if ("start".equals(message.role())) {
            var next=new ChatMailbox.Route(message.worldId(),message.conversationId(),message.botId(),message.actorId());
            if (box!=null && !box.canOpen(next)) return 423;
            if (message.remember()) {
                var old=companion.link();
                if (old!=null && !(old.bot().equals(next.bot()) && old.conversation().equals(next.conversation()))
                        && !(old.bot().equals(message.replaceBot()) && old.conversation().equals(message.replaceChat())))
                    return 412;
                var bot=BotManager.getBots().stream().filter(b->b.getUuid().equals(next.bot())).findFirst().orElse(null);
                if (!local || !companion.bind(next.conversation(),bot)) return 422;
            }
            if (box==null) {
                box=new ChatMailbox();
                mailboxes.put(player.getUuid(),box);
            }
            box.open(next,message.sessionId(),now);
            if (local) {
                selectedBot=next.bot();
                contacts=message.contacts() && next.actor()!=null;
                AvatarSignals.start(message.sessionId(),next.conversation(),selectedBot,next.actor(),message.motion(),now);
                Conversation.LOCAL.resume(next.world(),next.conversation(),now,box.size());
            }
            return 200;
        }
        if (box==null || !box.owns(message.sessionId(),message.conversationId())) return 410;
        if ("stop".equals(message.role())) {
            box.close();
            if (local) {
                AvatarSignals.clear();
                selectedBot=null;
                Conversation.LOCAL.stop(message.conversationId());
            }
            return 200;
        }
        if (!box.live(now)) return 410;
        // Archived messages belong only to the local history. They must never
        // reach the ordinary chat, speech animation or gesture paths.
        if ("history".equals(message.role())) {
            return local && Conversation.LOCAL.restore(message.archive(),box.messages()) ? 200 : 410;
        }
        Delivery key = new Delivery(player.getUuid(), box.route().world(), message.conversationId(), message.messageId());
        if (delivered.containsKey(key)) {
            return 200;
        }
        boolean mine="user".equals(message.role());
        String name=message.character().strip();
        BotPlayerEntity speaker=null;
        boolean assigned=java.util.Objects.equals(box.route().actor(),message.actorId())
                && message.botId()!=null && message.botId().equals(box.route().bot());
        if (!mine && assigned)
            speaker=BotManager.getBots().stream().filter(bot->bot.getUuid().equals(message.botId())).findFirst().orElse(null);
        if (local) Conversation.LOCAL.add(message.messageId(),message.promptId(),mine,name,message.text(),
                speaker==null?null:speaker.getUuid());
        else player.sendMessage(Text.literal("[" + name + "] " + message.text()), false);
        boolean linked=local && AvatarSignals.matches(message.sessionId(),message.conversationId(),
                message.botId(),message.actorId());
        if (message.startsSpeech() && speaker!=null && speaker.getWorld()==player.getWorld()
                && (!local || message.sessionId()==null || linked)) {
            if (linked) AvatarSignals.react(message.cue(),System.nanoTime());
            speaker.attention().speakingTo(player,message.speechLength());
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

    private record Status(int protocolVersion, List<Bot> bots, List<String> players, boolean controlEnabled, Bot savedBot, UUID serverId, String modVersion) {
    }

    private record Delivery(UUID player, UUID world, UUID conversation, UUID message) {
    }

    private record Inbox(String player,UUID sessionId,UUID ack,UUID gestureAck) {
    }

    record Speech(UUID id, int index, int count, int length) {
        boolean valid(UUID part, String text) {
            return id!=null && count>1 && index>=0 && index<count && length>=count
                    && length>text.length() && (index==0)==id.equals(part);
        }
    }

    record Chat(UUID conversationId, UUID messageId, String player, String character, String text,
                        String role, UUID botId, UUID promptId, boolean remember, UUID sessionId,
                        UUID worldId, UUID serverId, UUID replaceBot, UUID replaceChat, String actorId, boolean contacts,
                        AvatarSignals.Traits motion, AvatarSignals.Cue cue, Speech speech, Conversation.Archive archive) {
        boolean startsSpeech() { return archive==null && (speech==null || speech.index()==0); }
        int speechLength() { return speech==null ? text.length() : speech.length(); }
        boolean valid() {
            if (sessionId==null || conversationId==null || player==null || !player.matches("[a-zA-Z0-9_]{1,16}")) return false;
            if ("history".equals(role)) return archive!=null && archive.valid() && cue==null && speech==null;
            if (archive!=null) return false;
            if ("start".equals(role) || "stop".equals(role)) return true;
            return (role==null || "assistant".equals(role) || "user".equals(role)) && messageId != null
                    && character != null && !character.isBlank() && character.length() <= 256
                    && character.codePoints().noneMatch(Character::isISOControl)
                    && text != null && !text.isEmpty() && text.length() <= 32_768
                    && (speech==null ? !text.isBlank() : speech.valid(messageId,text));
        }
    }
}
