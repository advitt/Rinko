package dev.rinko;

import java.util.ArrayDeque;
import java.util.List;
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
    private long seen;

    boolean canOpen(Route next) {
        return pending.isEmpty() || next.equals(route);
    }

    void open(Route next, UUID id, long now) {
        if (!canOpen(next)) throw new IllegalStateException("Unconfirmed messages");
        route = next;
        session = id;
        seen = now;
    }

    boolean owns(UUID id, UUID conversation) {
        return session != null && session.equals(id) && route.conversation.equals(conversation);
    }

    boolean live(long now) { return session != null && now - seen < LEASE; }

    boolean heartbeat(UUID id, UUID acknowledged, long now) {
        if (session == null || !session.equals(id)) return false;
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
    void close() { session = null; }
    void discard() { pending.clear(); }
}
