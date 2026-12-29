package dev.rinko;

import com.google.gson.JsonObject;
import dev.byakushiki.api.BotJob;
import dev.byakushiki.bot.CompanionMode;
import dev.byakushiki.bot.BotManager;
import dev.byakushiki.bot.BotPlayerEntity;
import dev.byakushiki.api.BotInventory;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/** Tool execution and operation bookkeeping, owned by the Minecraft server thread. */
final class RintawaTools {
    private static final int MAX_OPERATIONS = 128;
    private static final long TIMEOUT = Duration.ofMinutes(3).toNanos();
    private static final Argument BOT = new Argument("botId", "string", "Bot ID", null, null);
    private static final Argument OPERATION = new Argument("operationId", "string", "Operation ID", null, null);
    private static final Argument ITEM = new Argument("item", "string", "Item identifier, e.g. minecraft:cobblestone", null, null);
    private static final Argument PLAYER = new Argument("player", "string", "Linked player's Minecraft username", null, null);
    private final LinkedHashMap<UUID, Operation> operations = new LinkedHashMap<>();
    private final List<Tool> tools = List.of(
            new Tool("get_bot_state", "Read position, health, hunger, inventory and current task.", false,
                    List.of(BOT), this::state),
            new Tool("perform_steps", "Execute once for hotbar, building, block actions and multi-step requests. Report confirmed results only.", true,
                    List.of(BOT, OPERATION, PLAYER, new Argument("steps","string",
                            "1-16 steps separated by ; e.g. slot 3; equip dirt; bridge look 64. "
                            + "slot 1..9 | equip ID | collect/give/bring/drop ID N | goto/look/place/mine/interact X Y Z | use | "
                            + "pillar height(1..32) | bridge look/north/east/south/west maxDistance(1..64) to cross first gap. For look use state.bridgeAhead.step unless the player gives a range. Check missing blocks.",
                            null,null)),this::perform),
            new Tool("go_to", "Move the bot to block coordinates in its current dimension.", true,
                    List.of(BOT, OPERATION, integer("x", -29_999_984, 29_999_984),
                            integer("y", -2032, 2031), integer("z", -29_999_984, 29_999_984)),
                    this::goTo),
            new Tool("follow_player", "Set or switch companion mode for the linked player. Runs until stopped.", true,
                    List.of(BOT, OPERATION, PLAYER, new Argument("mode", "string",
                            "follow (behind, default), side (alongside), companion (auto), wait (stay), wander (roam here)", null, null)), this::follow),
            new Tool("stop_following", "Stop following the linked player. Only stops a follow operation started by this bridge.", true,
                    List.of(BOT, PLAYER), this::stopFollowing),
            new Tool("collect_item", "Collect the requested total of an item in the bot inventory.", true,
                    List.of(BOT, OPERATION, ITEM, integer("count", 1, 64)), this::collect),
            new Tool("give_item", "Approach the linked player and transfer the exact number of items already held by the bot.", true,
                    List.of(BOT, OPERATION, ITEM, integer("count", 1, 64), PLAYER), this::give),
            new Tool("drop_item", "Discard held items here by name. Use count 1 for one, 0 only for an entire stack.", true,
                    List.of(BOT, OPERATION, ITEM, integer("count", 0, 64)), this::drop),
            new Tool("bring_item", "Collect missing items, approach linked player and toss exact count on ground toward them. Pickup not guaranteed.", true,
                    List.of(BOT, OPERATION, ITEM, integer("count", 1, 64), PLAYER), args -> {
                        var bot = bot(args);
                        return start("bring_item", args, bot, BotJob.bring(recipient(bot, args),
                                BotInventory.item(string(args, "item")), number(args, "count")));
                    }),
            new Tool("task_status", "Read the state of an operation by ID.", false,
                    List.of(OPERATION), args -> operation(args).view()),
            new Tool("cancel_task", "Stop the managed operation if it is still running.", true,
                    List.of(OPERATION), this::cancel)
    );

    List<Object> results() {
        return operations.values().stream().map(Operation::view).toList();
    }

    Object handle(JsonObject request, boolean controlEnabled) {
        return handle(request,controlEnabled,null,null);
    }

    Object handle(JsonObject request, boolean controlEnabled, UUID linkedBot, String linkedPlayer) {
        if (request.isEmpty()) {
            // Existing panels accept eight model tools. Inspect already calls get_bot_state separately.
            return Map.of("tools", tools.stream().filter(tool -> !controlEnabled || !tool.name().equals("get_bot_state"))
                    .map(tool -> tool.describe(controlEnabled)).toList());
        }
        try {
            if (!request.keySet().equals(java.util.Set.of("name", "arguments"))) {
                throw new IllegalArgumentException("invalid-request");
            }
            String name = string(request, "name");
            Tool tool = tools.stream().filter(candidate -> candidate.name().equals(name))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("unknown-tool"));
            if (tool.mutates() && !controlEnabled) {
                throw new IllegalArgumentException("control-disabled");
            }
            if (!request.get("arguments").isJsonObject()) {
                throw new IllegalArgumentException("invalid-arguments");
            }
            JsonObject args = request.getAsJsonObject("arguments");
            // Older bridges sent no mode. Retain the original follow behaviour.
            if (name.equals("follow_player") && !args.has("mode")) {
                args = args.deepCopy();
                args.addProperty("mode", "follow");
            }
            tool.validate(args);
            if (linkedPlayer!=null && (args.has("botId") && !uuid(args,"botId").equals(linkedBot)
                    || args.has("player") && !playerName(args).equalsIgnoreCase(linkedPlayer))) {
                throw new IllegalArgumentException("tool-binding-changed");
            }
            if (name.equals("get_bot_state") && linkedPlayer!=null)
                return Map.of("result",state(args,linkedPlayer));
            return Map.of("result", tool.run().apply(args));
        } catch (IllegalArgumentException | ArithmeticException e) {
            return Map.of("error", e.getMessage() != null && e.getMessage().matches("[a-z-]{1,50}")
                    ? e.getMessage() : "invalid-arguments");
        }
    }

    void reset() {
        operations.clear();
    }

    void stopRunning() {
        operations.values().stream().filter(Operation::running).forEach(this::cancelOperation);
    }

    void tick() {
        for (Operation operation : operations.values()) {
            if (!operation.running()) {
                continue;
            }
            if (!operation.ownsTask()) {
                operation.finish("failed", "interrupted");
            } else if (operation.followTarget != null && !available(operation.bot, operation.followTarget)) {
                operation.finish("failed", "recipient-unavailable");
                operation.job.cancel();
            } else if (operation.followTarget == null && System.nanoTime() - operation.started >= TIMEOUT) {
                operation.finish("failed", "timeout");
                operation.stop();
            } else if (operation.plan!=null) {
                try {
                    if (operation.plan.tick()) operation.finish("completed",null);
                } catch (RuntimeException ex) {
                    String reason=ex.getMessage();
                    if (!(ex instanceof IllegalArgumentException) || reason==null || !reason.matches("[a-z-]{1,50}")) {
                        org.slf4j.LoggerFactory.getLogger(RintawaTools.class).warn("Rinko step failed",ex);
                        reason="step-failed";
                    }
                    operation.finish("failed",reason);
                    operation.stop();
                }
            }
        }
    }

    private Object state(JsonObject args) {
        return state(args,null);
    }

    private Object state(JsonObject args,String linkedPlayer) {
        BotPlayerEntity bot = bot(args);
        var items = BotInventory.totals(bot, BotInventory.Slots.ALL,
                stack -> Registries.ITEM.getId(stack.getItem()).toString());
        var hotbar=new LinkedHashMap<Integer,String>();
        for (int slot=0;slot<9;slot++) {
            var stack=bot.getInventory().getStack(slot);
            if (!stack.isEmpty()) hotbar.put(slot+1,Registries.ITEM.getId(stack.getItem())+" x"+stack.getCount());
        }
        var report=new LinkedHashMap<String,Object>(Map.of("botId", bot.getUuid().toString(), "name", bot.getGameProfile().getName(),
                "hotbar",Map.of("selectedSlot",bot.getInventory().selectedSlot+1,"slots",hotbar),
                "dimension", bot.getWorld().getRegistryKey().getValue().toString(),
                "position", Map.of("x", bot.getX(), "y", bot.getY(), "z", bot.getZ()),
                "health", bot.getHealth(), "hunger", bot.getHungerManager().getFoodLevel(),
                "inventory", items, "task", BotJob.status(bot), "perception", Awareness.snapshot(bot)));
        if (linkedPlayer!=null) {
            // Each mailbox owns a separate operation registry. Other mods' tasks
            // can make this bot busy, but can never be cancelled by this mailbox.
            report.put("canReplaceTask",true);
            report.put("busy",BotJob.busy(bot) || planning(bot));
            operations.values().stream().filter(op -> op.bot==bot && op.running() && op.ownsTask())
                    .findFirst().ifPresent(op -> report.put("activeTask",op.view()));
        }
        if (linkedPlayer!=null && bot.isOnGround()) {
            var player=bot.getServer().getPlayerManager().getPlayer(linkedPlayer);
            if (player!=null && available(bot,player))
                report.put("bridgeAhead",BridgeCrossing.inspect(bot,player.getYaw()));
        }
        return report;
    }

    private boolean planning(BotPlayerEntity bot) {
        return operations.values().stream().anyMatch(op -> op.bot==bot && op.plan!=null && op.running());
    }

    // Call only after validating a new, non-duplicate effect on the server thread.
    private void replaceOwnedTask(BotPlayerEntity bot) {
        for (var current:operations.values()) {
            if (current.bot==bot && current.running() && current.ownsTask()) cancelOperation(current);
        }
        if (BotJob.busy(bot) || planning(bot)) throw new IllegalArgumentException("bot-busy");
    }

    private Object perform(JsonObject args) {
        UUID id=uuid(args,"operationId");
        var previous=previousOperation(id,"perform_steps",args);
        if (previous!=null) return previous.view();
        var bot=bot(args);
        var player=recipient(bot,args);
        var plan=new BotPlan(bot,player,string(args,"steps"));
        replaceOwnedTask(bot);
        reserveOperation();
        var operation=new Operation(id,"perform_steps",args.deepCopy(),bot,null);
        operation.plan=plan;
        operations.put(id,operation);
        return operation.view();
    }

    private Object goTo(JsonObject args) {
        BotPlayerEntity bot = bot(args);
        BlockPos target = new BlockPos(number(args, "x"), number(args, "y"), number(args, "z"));
        if (bot.getWorld().isOutOfHeightLimit(target) || !bot.getWorld().getWorldBorder().contains(target)) {
            throw new IllegalArgumentException("target-outside-world");
        }
        return start("go_to", args, bot, BotJob.move(target));
    }

    private Object collect(JsonObject args) {
        String item = string(args, "item");
        if (item.isBlank() || item.length() > 128 || !item.matches("[a-zA-Z0-9_.:/-]+")) {
            throw new IllegalArgumentException("invalid-item");
        }
        if (!adris.altoclef.TaskCatalogue.taskExists(item)
                && !adris.altoclef.TaskCatalogue.taskExists(BotInventory.item(item)))
            throw new IllegalArgumentException("unknown-item");
        return start("collect_item", args, bot(args), BotJob.collect(item, number(args, "count")));
    }

    private Object give(JsonObject args) {
        BotPlayerEntity bot = bot(args);
        ServerPlayerEntity recipient = recipient(bot, args);
        var item = BotInventory.item(string(args, "item"));
        return start("give_item", args, bot, BotJob.deliver(recipient, item, number(args, "count")));
    }

    private Object follow(JsonObject args) {
        BotPlayerEntity bot = bot(args);
        ServerPlayerEntity player = recipient(bot, args);
        CompanionMode mode;
        try {
            mode = CompanionMode.valueOf(string(args, "mode").toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("invalid-mode");
        }
        return start("follow_player", args, bot, player, BotJob.accompany(player.getGameProfile().getName(), mode));
    }

    private Object stopFollowing(JsonObject args) {
        BotPlayerEntity bot = bot(args);
        String name = playerName(args);
        for (Operation operation : operations.values()) {
            if (operation.running() && operation.bot == bot && operation.followTarget != null
                    && operation.followTarget.getGameProfile().getName().equalsIgnoreCase(name)) {
                cancelOperation(operation);
                return operation.view();
            }
        }
        return Map.of("state", "not-following");
    }

    private static ServerPlayerEntity recipient(BotPlayerEntity bot, JsonObject args) {
        var recipient = bot.getServer().getPlayerManager().getPlayer(playerName(args));
        if (recipient == null || recipient instanceof BotPlayerEntity || !available(bot, recipient)) {
            throw new IllegalArgumentException("recipient-unavailable");
        }
        return recipient;
    }

    private static boolean available(BotPlayerEntity bot, ServerPlayerEntity player) {
        return !player.isRemoved() && !player.isDisconnected() && player.isAlive() && player.getWorld() == bot.getWorld();
    }

    private static String playerName(JsonObject args) {
        String name = string(args, "player");
        if (!name.matches("[a-zA-Z0-9_]{1,16}")) {
            throw new IllegalArgumentException("invalid-player");
        }
        return name;
    }

    private Object drop(JsonObject args) {
        var bot = bot(args);
        var id = uuid(args, "operationId");
        var previous = previousOperation(id, "drop_item", args);
        if (previous != null) return previous.view();
        var item = BotInventory.item(string(args, "item"));
        int count = number(args, "count");
        replaceOwnedTask(bot);
        reserveOperation();
        var operation = new Operation(id, "drop_item", args.deepCopy(), bot, null);
        operation.dropped = count == 0 ? BotInventory.dropStack(bot, item) : BotInventory.drop(bot, item, count);
        if (operation.dropped == 0 || count > 0 && operation.dropped != count) operation.finish("failed", "drop-refused");
        else operation.finish("completed", null);
        operations.put(id, operation);
        return operation.view();
    }

    private Operation previousOperation(UUID id, String tool, JsonObject args) {
        Operation previous = operations.get(id);
        if (previous != null && (!previous.tool.equals(tool) || !previous.arguments.equals(args))) {
            throw new IllegalArgumentException("operation-id-conflict");
        }
        return previous;
    }

    private void reserveOperation() {
        if (operations.size() < MAX_OPERATIONS) return;
        var terminal = operations.values().stream().filter(operation -> !operation.running()).findFirst();
        if (terminal.isEmpty()) throw new IllegalArgumentException("operation-limit");
        operations.remove(terminal.get().id);
    }

    private Object start(String tool, JsonObject args, BotPlayerEntity bot, BotJob job) {
        return start(tool, args, bot, null, job);
    }

    private Object start(String tool, JsonObject args, BotPlayerEntity bot, ServerPlayerEntity followTarget,
                         BotJob job) {
        UUID id = uuid(args, "operationId");
        Operation previous = previousOperation(id, tool, args);
        if (previous != null) return previous.view();
        replaceOwnedTask(bot);
        reserveOperation();
        Operation operation = new Operation(id, tool, args.deepCopy(), bot, followTarget);
        operation.job = job;
        boolean started = job.start(bot, reason -> {
            if (operation.running()) operation.finish(reason == null ? "completed" : "failed", reason);
        });
        if (!started) {
            throw new IllegalArgumentException("unknown-item");
        }
        operations.put(id, operation);
        return operation.view();
    }

    private Object cancel(JsonObject args) {
        Operation operation = operation(args);
        cancelOperation(operation);
        return operation.view();
    }

    private void cancelOperation(Operation operation) {
        if (operation.running()) {
            boolean owned = operation.ownsTask();
            operation.finish(owned ? "cancelled" : "failed", owned ? null : "interrupted");
            if (owned) {
                operation.stop();
            }
        }
    }

    private Operation operation(JsonObject args) {
        Operation found = operations.get(uuid(args, "operationId"));
        if (found == null) {
            throw new IllegalArgumentException("operation-not-found");
        }
        return found;
    }

    private static BotPlayerEntity bot(JsonObject args) {
        UUID id = uuid(args, "botId");
        return BotManager.getBots().stream().filter(bot -> bot.getUuid().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("bot-not-found"));
    }

    private static Argument integer(String name, int min, int max) {
        return new Argument(name, "integer", name, min, max);
    }

    private static UUID uuid(JsonObject args, String key) {
        String id = string(args, key);
        UUID parsed = UUID.fromString(id);
        if (!parsed.toString().equals(id)) {
            throw new IllegalArgumentException("invalid-arguments");
        }
        return parsed;
    }

    private static String string(JsonObject args, String key) {
        var value = args.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("invalid-arguments");
        }
        return value.getAsString();
    }

    private static int number(JsonObject args, String key) {
        var value = args.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("invalid-arguments");
        }
        return value.getAsBigDecimal().intValueExact();
    }

    private record Argument(String name, String type, String description, Integer minimum, Integer maximum) {
        Map<String, Object> schema() {
            return minimum == null ? Map.of("type", type, "description", description)
                    : Map.of("type", type, "description", description, "minimum", minimum, "maximum", maximum);
        }
    }

    private record Tool(String name, String description, boolean mutates, List<Argument> arguments,
                        Function<JsonObject, Object> run) {
        Object describe(boolean controlEnabled) {
            Map<String, Object> properties = new LinkedHashMap<>();
            arguments.forEach(argument -> properties.put(argument.name(), argument.schema()));
            return Map.of("name", name, "description", description, "enabled", !mutates || controlEnabled,
                    "inputSchema", Map.of("type", "object", "properties", properties,
                            "required", List.copyOf(properties.keySet()), "additionalProperties", false));
        }

        void validate(JsonObject args) {
            if (args.size() != arguments.size()) {
                throw new IllegalArgumentException("invalid-arguments");
            }
            for (Argument argument : arguments) {
                if (argument.minimum() == null) {
                    string(args, argument.name());
                } else {
                    int value = number(args, argument.name());
                    if (value < argument.minimum() || value > argument.maximum()) {
                        throw new IllegalArgumentException("invalid-arguments");
                    }
                }
            }
        }
    }

    private static final class Operation {
        private final UUID id;
        private final String tool;
        private final JsonObject arguments;
        private final BotPlayerEntity bot;
        private final ServerPlayerEntity followTarget;
        private final long started = System.nanoTime();
        private BotJob job;
        private BotPlan plan;
        private BotPlan.Progress progress;
        private Resource resource;
        private Integer dropped;
        private String state = "running";
        private String reason;

        private Operation(UUID id, String tool, JsonObject arguments, BotPlayerEntity bot, ServerPlayerEntity followTarget) {
            this.id = id;
            this.tool = tool;
            this.arguments = arguments;
            this.bot = bot;
            this.followTarget = followTarget;
        }

        private boolean running() {
            return state.equals("running");
        }

        private boolean ownsTask() {
            return plan!=null ? plan.ownsTask() : job != null && job.active();
        }

        private void stop() {
            if (plan!=null) plan.cancel();
            else if (job!=null) job.cancel();
        }

        private void finish(String state, String reason) {
            if (plan!=null) progress=plan.progress();
            resource=resourceProgress();
            this.state = state;
            this.reason = reason;
        }

        private Resource resourceProgress() {
            if (tool.equals("collect_item")) {
                var item=net.minecraft.util.Identifier.tryParse(string(arguments,"item"));
                if (item!=null && Registries.ITEM.containsId(item))
                    return new Resource(item.toString(),number(arguments,"count"),BotInventory.count(bot,Registries.ITEM.get(item)));
            }
            return null;
        }

        private Object view() {
            Integer transferred = job == null ? null : job.transferred();
            return new OperationView(id, tool, bot.getUuid(), state, reason, transferred, job == null ? dropped : job.dropped(),
                    followTarget != null ? true : null,plan!=null && running()?plan.progress():progress,
                    running()?resourceProgress():resource);
        }
    }

    private record Resource(String item,int target,int current) {}
    private record OperationView(UUID operationId, String tool, UUID botId, String state, String reason,
                                 Integer transferred, Integer dropped, Boolean continuous, BotPlan.Progress progress, Resource resource) {
    }
}
