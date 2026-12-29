package dev.rinko;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One per player and Minecraft server. Mutated only on the server thread. */
final class ChatMailbox {
    static final int CAPACITY = 16;
    static final long LEASE = 20_000_000_000L;
    record Route(UUID world, UUID conversation, UUID bot, String actor) {}
    record Prompt(UUID id, String text) {}

    private final ArrayDeque<Prompt> pending = new ArrayDeque<>();
    private Route route;
    private UUID session;
    private boolean open;
    private List<Object> finished;
    private final RintawaTools tools = new RintawaTools();
    private long seen;

    boolean canOpen(Route next) {
        return pending.isEmpty() || next.equals(route);
    }

    void open(Route next, UUID id, long now) {
        if (!canOpen(next)) throw new IllegalStateException("Unconfirmed messages");
        if (!open || !id.equals(session) || !next.equals(route)) {
            close();
            finished = null;
        }
        open = true;
        route = next;
        session = id;
        seen = now;
    }

    boolean owns(UUID id, UUID conversation) {
        return open && session.equals(id) && route.conversation.equals(conversation);
    }

    boolean live(long now) { return open && now - seen < LEASE; }

    boolean heartbeat(UUID id, UUID acknowledged, long now) {
        if (!live(now) || !session.equals(id)) return false;
        seen = now;
        // Only the oldest item may be acknowledged. Late and repeated ACKs are harmless.
        if (!pending.isEmpty() && pending.getFirst().id.equals(acknowledged)) pending.removeFirst();
        return true;
    }

    Prompt offer(String text, long now) {
        if (!live(now) || pending.size() >= CAPACITY) return null;
        var value = new Prompt(UUID.randomUUID(), text);
        pending.addLast(value);
        return value;
    }

    Route route() { return route; }
    List<Prompt> messages() { return List.copyOf(pending); }
    int size() { return pending.size(); }
    // Keep terminal results until the next start. Chat and action stops can arrive in either order.
    boolean matchesSession(String id) { return session != null && session.toString().equals(id); }

    Object toolRequest(JsonObject request, boolean enabled, String player, long now) {
        if (request.size()==1 && new JsonPrimitive(true).equals(request.get("closeSession"))) {
            closeActions();
            return Map.of("operations",finished);
        }
        if (!live(now) || finished!=null) return Map.of("error","stale-session");
        return tools.handle(request,enabled,route.bot(),player);
    }

    void tick(long now) {
        if (open && !live(now)) close();
        if (open) tools.tick();
    }
    void stopRunning() { tools.stopRunning(); }
    private void closeActions() {
        if (finished!=null) return;
        tools.stopRunning();
        finished=tools.results();
        tools.reset();
    }
    void close() {
        open = false;
        closeActions();
    }
    void discard() { pending.clear(); }
}
