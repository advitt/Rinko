package dev.rinko;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Server writes, local HUD reads. Never persisted to the Minecraft chat log. */
public final class Conversation {
    public static final Conversation LOCAL=new Conversation();
    public record Line(UUID id,boolean mine,String name,String text,UUID bot,long received) {}
    private final ArrayList<Line> lines=new ArrayList<>();
    private volatile List<Line> view=List.of();
    record Gesture(UUID id,UUID botId,UUID conversationId,String kind,String zone,String type,String result) {}
    private UUID conversation;
    private UUID world;
    private volatile long lastSeen;
    private volatile int pending;
    private boolean timed;
    private Gesture gesture;
    private long gestureTime;

    void gesture(UUID botId,String kind,long now) {
        if (!connected || !("petted".equals(kind) || "petting_rejected".equals(kind))) return;
        gesture=new Gesture(UUID.randomUUID(),botId,conversation,kind,null,null,null);
        gestureTime=now;
    }

    public void contact(UUID botId,String zone,String type,String result,long now) {
        if(!connected || !"pair".equals(zone) || !"hug".equals(type)
                || !result.matches("declined|completed|cancelled")) return;
        gesture=new Gesture(UUID.randomUUID(),botId,conversation,"contact",zone,type,result);
        gestureTime=now;
    }

    Gesture recentGesture(UUID botId,long now) {
        return connected && gesture!=null && gesture.botId().equals(botId)
                && now-gestureTime<15_000_000_000L ? gesture:null;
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
        gesture=null;
        lines.clear();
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
        gesture=null;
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
