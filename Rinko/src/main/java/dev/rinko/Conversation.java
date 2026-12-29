package dev.rinko;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Server writes, local HUD reads. Never persisted to the Minecraft chat log. */
public final class Conversation {
    public static final Conversation LOCAL=new Conversation();
    public record Line(UUID id,boolean mine,String name,String text,UUID bot,long received) {}
    private final ArrayList<Line> lines=new ArrayList<>();
    private volatile List<Line> view=List.of();
    record Archived(UUID id, boolean mine, String name, String text) {
        boolean valid() {
            return id!=null && name!=null && name.length()<=256 && name.codePoints().noneMatch(Character::isISOControl)
                    && text!=null && !text.isEmpty() && text.length()<=32768;
        }
    }
    record Archive(UUID before, UUID older, int index, boolean last, List<Archived> rows, UUID echoedPrompt) {
        boolean valid() {
            return rows!=null && rows.size()<=64 && index>=0 && index<64
                    && (before==null || !before.equals(older))
                    && rows.stream().allMatch(row->row!=null && row.valid());
        }
    }
    private final List<Archived> incoming=new ArrayList<>();
    private int nextPart;
    private boolean initialHistory;
    private volatile UUID older, requested;

    public void loadEarlier() {
        if (connected()) requested=older;
    }

    UUID historyRequest() {
        UUID cursor=requested;
        return cursor!=null && cursor.equals(older)?cursor:null;
    }

    private void resetArchive() {
        incoming.clear();
        nextPart=0;
        older=requested=null;
        initialHistory=true;
    }

    // Commit a complete page at once, even if the transport had to split it.
    boolean restore(Archive part,List<ChatMailbox.Prompt> pendingPrompts) {
        if (!connected || !part.valid() || (part.before()==null ? !initialHistory
                : !part.before().equals(historyRequest()))) return false;
        if (part.index()==0) {
            incoming.clear();
            nextPart=0;
        }
        if (part.index()!=nextPart || incoming.size()+part.rows().size()>64) return false;
        incoming.addAll(part.rows());
        nextPart++;
        if (!part.last()) return true;
        if (initialHistory) {
            // Preserve prompts typed during the handshake, except an echo
            // already committed by Chat before a lost acknowledgement.
            lines.removeIf(line->!line.mine() || line.id().equals(part.echoedPrompt())
                    || pendingPrompts.stream().noneMatch(prompt->prompt.id().equals(line.id())));
        }
        var ids=new java.util.HashSet<UUID>();
        for (var line:lines) ids.add(line.id());
        var page=new ArrayList<Line>();
        for (var row:incoming) if (ids.add(row.id()))
            page.add(new Line(row.id(),row.mine(),row.name(),row.text(),null,0));
        lines.addAll(0,page);
        view=List.copyOf(lines);
        incoming.clear();
        initialHistory=false;
        requested=null;
        older=part.older();
        return true;
    }
    record Gesture(UUID id,UUID botId,UUID conversationId,String kind,String zone,String type,String result) {}
    private UUID conversation;
    private UUID world;
    private volatile long lastSeen;
    private volatile int pending;
    private boolean timed;
    private record Observation(Gesture gesture,long time) {}
    private final ArrayDeque<Observation> gestures=new ArrayDeque<>();
    private static final long GESTURE_TTL=15_000_000_000L;

    private void expire(long now) {
        while (!gestures.isEmpty() && now-gestures.getFirst().time()>=GESTURE_TTL) gestures.removeFirst();
    }

    private void remember(Gesture event,long now) {
        expire(now);
        if (gestures.size()>=32) gestures.removeFirst();
        gestures.addLast(new Observation(event,now));
    }

    void gesture(UUID botId,String kind,long now) {
        if (!connected || !("petted".equals(kind) || "petting_rejected".equals(kind))) return;
        remember(new Gesture(UUID.randomUUID(),botId,conversation,kind,null,null,null),now);
    }

    public void contact(UUID botId,String zone,String type,String result,long now) {
        if(!connected || !"pair".equals(zone) || !"hug".equals(type)
                || result==null || !result.matches("declined|completed|cancelled")) return;
        remember(new Gesture(UUID.randomUUID(),botId,conversation,"contact",zone,type,result),now);
    }

    Gesture recentGesture(UUID botId,long now) {
        if (!connected) return null;
        expire(now);
        for (var item:gestures.reversed()) if (item.gesture.botId().equals(botId)) return item.gesture;
        return null;
    }

    Gesture nextGesture(UUID botId,UUID ack,long now) {
        if (!connected) return null;
        expire(now);
        for (var it=gestures.iterator();it.hasNext();) {
            var event=it.next().gesture();
            if (!event.botId().equals(botId)) continue;
            if (!event.id().equals(ack)) return event;
            it.remove();
        }
        return null;
    }
    private volatile boolean connected;
    private volatile boolean enabled;

    public List<Line> history() { return view; }
    public boolean connected() { return connected && (!timed || System.nanoTime()-lastSeen<ChatMailbox.LEASE); }
    void queued(int count) { pending=count; }
    public int pending() { return pending; }
    public boolean full() { return pending>=ChatMailbox.CAPACITY; }
    public void heartbeat(long now,int count) { lastSeen=now; pending=count; }
    public boolean enabled() { return enabled; }

    void reset(boolean active) {
        enabled=active;
        connected=false;
        conversation=null;
        world=null;
        pending=0;
        timed=false;
        gestures.clear();
        lines.clear();
        resetArchive();
        view=List.of();
    }

    void start(UUID id) {
        reset(true);
        conversation=id;
        connected=true;
    }

    void resume(UUID worldId, UUID id, long now, int count) {
        if (!id.equals(conversation) || !java.util.Objects.equals(worldId,world)) reset(true);
        world=worldId;
        conversation=id;
        resetArchive();
        gestures.clear();
        heartbeat(now,count);
        timed=true;
        connected=true;
    }

    void stop(UUID id) {
        if (id.equals(conversation)) connected=false;
    }

    void add(UUID id,UUID prompt,boolean mine,String name,String text,UUID bot) {
        if (prompt!=null && lines.stream().anyMatch(l->l.mine && l.id.equals(prompt))) return;
        lines.add(new Line(id,mine,name,text,bot,System.nanoTime()));
        view=List.copyOf(lines);
    }
}
