package dev.rinko;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Short-lived visual cues from delivered dialogue. No message content is retained. */
public final class AvatarSignals {
    private static final ConcurrentHashMap<UUID,Long> speaking=new ConcurrentHashMap<>();
    private AvatarSignals() {}
    public static String dialogue(String name,String message) { return "rin-to "+name+" "+message; }

    static void say(UUID bot,long until) { speaking.put(bot,until); }
    public record Traits(float energy,float shyness,float expressiveness,float confidence) {}
    public record Cue(String emotion,float intensity,int durationMs,String focus) {
        boolean valid() {
            return ("happy".equals(emotion) || "angry".equals(emotion) || "fear".equals(emotion) || "neutral".equals(emotion))
                    && intensity>0 && intensity<=1 && durationMs>=250 && durationMs<=8000
                    && ("player".equals(focus) || "away".equals(focus));
        }
    }

    // Only the integrated server writes. The render thread reads immutable snapshots.
    private record Link(UUID session,UUID conversation,UUID bot,String actor,Traits traits,
                        long lastSeen,Cue cue,long until) {}
    private static volatile Link active;
    private static final long TIMEOUT=20_000_000_000L;

    static void clear() { active=null; speaking.clear(); }
    static void start(UUID session,UUID conversation,UUID bot,String actor,Traits traits,long now) {
        clear();
        if (session!=null && actor!=null && !actor.isBlank() && bot!=null)
            active=new Link(session,conversation,bot,actor,traits,now,null,0);
    }
    static boolean matches(UUID session,UUID conversation,UUID bot,String actor) {
        var a=active;
        return a!=null && a.session.equals(session) && a.conversation.equals(conversation)
                && a.bot.equals(bot) && a.actor.equals(actor);
    }
    static void heartbeat(UUID session,long now) {
        var a=active;
        if (a!=null && a.session.equals(session))
            active=new Link(a.session,a.conversation,a.bot,a.actor,a.traits,now,a.cue,a.until);
    }
    static void react(Cue cue,long now) {
        var a=active;
        if (a==null) return;
        if (cue!=null && !cue.valid()) cue=null;
        active=new Link(a.session,a.conversation,a.bot,a.actor,a.traits,now,cue,
                now+(cue==null ? 0 : cue.durationMs*1_000_000L));
    }
    public static String actor(UUID bot) {
        var a=active;
        return a!=null && a.bot.equals(bot) && System.nanoTime()-a.lastSeen<TIMEOUT ? a.actor : null;
    }

    public static Traits traits(UUID bot,long now) {
        var a=active;
        return a!=null && a.bot.equals(bot) && now-a.lastSeen<TIMEOUT ? a.traits : null;
    }
    public static Cue cue(UUID bot,long now) {
        var a=active;
        return a!=null && a.bot.equals(bot) && now-a.until<0 ? a.cue : null;
    }

    public static String emotion(UUID bot,long tick) {
        var cue=cue(bot,System.nanoTime());
        if (cue!=null) return cue.emotion;
        Long until=speaking.get(bot);
        if (until==null) return "";
        if (tick<until) return "talk";
        speaking.remove(bot,until);
        return "";
    }
}
